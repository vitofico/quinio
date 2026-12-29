import { useEffect, useMemo, useRef, useState } from 'react'
import type { ReadingSession, Replica, ReplicaSnapshot } from '../data'
import type { DiscoveryRequest } from './api'
import { admittedKeys, enableRatingSync, rateBook, readRatings, syncRatings } from './ratings'
import { estimateTaste, type TasteBook, type TasteEstimate } from './taste'
import { mergeReadingActivity } from './useReadingActivitySync'

export type Match = {source: string; author?: string; topic?: string; score: number}
const exclusions = 'taste-excluded-books'
const emptyExclusions = new Set<string>()
export type TasteState = {
  reasons?: ReadonlyMap<string, Match>
  excluded?: ReadonlySet<string>
  exclude?: (key: string, value: boolean) => Promise<void>
  ready: boolean; enabled: boolean; busy: boolean; failed: boolean
  setEnabled: (enabled: boolean) => Promise<void>
  rate: (bookKey: string, stars: number|null) => Promise<void>
  ratings: ReadonlyMap<string, number>
  estimates: ReadonlyMap<string, TasteEstimate>
  suggestions: string[]
}

type Inputs = TasteBook & {title: string; authors: string[]; downloaded: boolean}
const normalize = (s: string) => s.trim().toLowerCase()
function suggestions(books: Inputs[], estimates: Map<string, TasteEstimate>, ratings: ReadonlyMap<string, number>, read: Set<string>) {
  type Source = {key: string; title: string; strength: number}
  const authors = new Map<string, Source>(), topics = new Map<string, Source>()
  const tags = (book: Inputs) => [...new Set(book.subjects?.map(normalize).filter(Boolean))]
  for (const book of books) {
    const vote = ratings.get(book.bookKey)
    const estimate = estimates.get(book.bookKey)!
    const strength = vote != null ? (vote >= 4 ? vote * 25 : 0)
      : estimate.confidence >= 50 && (estimate.appreciation ?? 0) >= 75 ? estimate.appreciation! : 0
    if (!strength) continue
    const source = {key: book.bookKey, strength, title: normalize(book.title)}
    for (const author of book.authors) if ((authors.get(author)?.strength ?? 0) < strength) authors.set(author, source)
    for (const topic of tags(book)) if ((topics.get(topic)?.strength ?? 0) < strength) topics.set(topic, source)
  }
  const strongest = (sources: Map<string, Source>, keys: string[]) =>
    keys.flatMap(k => sources.get(k) ?? []).sort((a,b) => b.strength - a.strength)[0]
  const picks = books.flatMap(book => {
    const key = book.bookKey
    if (!book.downloaded || book.progress || book.finished || book.abandoned || read.has(key) || ratings.has(key)) return []
    const author = strongest(authors, book.authors)
    const matches = tags(book).filter(t => topics.has(t))
    const source = author ?? strongest(topics, matches)
    if (!source || source.title === normalize(book.title)) return []
    return [{key, source: source.key,
      author: book.authors.find(a => authors.get(a) === source),
      topic: matches.find(t => topics.get(t) === source),
      score: source.strength + (author ? 30 : 0) + Math.min(matches.length, 3) * 5}]
  }).sort((a,b) => b.score - a.score)
  return {suggestions: picks.map(p => p.key), reasons: new Map(picks.map(p => [p.key, p]))}
}

export function tasteProfile(snapshot: ReplicaSnapshot, sessions: ReadingSession[], ratings: ReadonlyMap<string, number>, excluded: ReadonlySet<string> = emptyExclusions) {
  const progress = new Map(snapshot.progress.map(p => [p.document.content_hash, p]))
  const difficulty = new Map<string, ReadingSession['difficulty']>()
  for (const row of sessions) if (row.difficulty) difficulty.set(row.bookId, row.difficulty)
  const notes = new Map<string, number>()
  for (const mark of snapshot.highlights) {
    if (mark.deleted_at != null) continue
    const key = mark.document.content_hash
    notes.set(key, (notes.get(key) ?? 0) + 1)
  }
  const books: Inputs[] = snapshot.books.filter(book => !excluded.has(book.key)).map(book => {
    const p = progress.get(book.key)
    const known = book.details?.original ? undefined : book.details?.answer?.book
    return {
      bookKey: book.key, title: book.title, downloaded: book.hasDownload,
      authors: (book.authors?.length ? book.authors : [book.author ?? '']).map(normalize).filter(Boolean),
      language: known?.language ?? book.language,
      subjects: [...new Set([...(known?.subjects ?? []), ...(book.subjects ?? []).slice(0, 32)])],
      notes: notes.get(book.key), progress: p?.percent, difficulty: difficulty.get(book.key),
      finished: p?.finished_at != null, abandoned: p?.abandoned_at != null,
    }
  })
  const estimates = estimateTaste(books, sessions.filter(row => !excluded.has(row.bookId)).map(s => ({
    bookKey: s.bookId, startedAt: s.startedAt, utcOffsetSeconds: Math.round(s.utcOffsetMinutes * 60),
    activeSeconds: s.seconds, progressionRead: s.progressionRead, wordsRead: s.words,
  })), ratings)
  return {estimates, ...suggestions(books, estimates, ratings, new Set(sessions.map(s => s.bookId)))}
}

type Stored = Awaited<ReturnType<typeof readRatings>>
const noSessions: ReadingSession[] = []

export function useTaste(store: Replica|null, snapshot: ReplicaSnapshot, request?: DiscoveryRequest,
  shared: ReadingSession[] = noSessions, reading = false): TasteState {
  const current = useRef(store)
  const admitted = useMemo(() => JSON.stringify(admittedKeys(snapshot)), [snapshot.books])
  const [ignored, setIgnored] = useState<{store: Replica; keys: Set<string>}>()
  const excluded = ignored?.store === store ? ignored?.keys : undefined
  useEffect(() => {
    if (!store) return
    let live = true
    void store.getPreference<string[]>(exclusions).then(keys => {
      if (live) setIgnored({store, keys: new Set(keys)})
    }).catch(() => { if (live) setStatus({store, busy: false, failed: true}) })
    return () => { live = false }
  }, [store])
  const [history, setHistory] = useState<{store: Replica; rows: ReadingSession[]}>()
  const [local, setLocal] = useState<{store: Replica; value: Stored}>()
  const [revision, refresh] = useState(0)
  const [status, setStatus] = useState<{store: Replica; busy: boolean; failed: boolean}>()

  useEffect(() => {
    current.current = store
    if (!store) return
    const replica = store
    let generation = 0
    function load() {
      const current = ++generation
      void replica.readingStatistics().then(([, rows]) => {
        if (generation === current) setHistory({store: replica, rows})
      }).catch(() => { /* Manual ratings still work without reading history. */ })
    }
    load()
    const stop = store.subscribeReading(load)
    return () => { ++generation; current.current = null; stop() }
  }, [store])

  useEffect(() => {
    if (!store) return
    const replica = store
    const controller = new AbortController()
    const {signal} = controller
    let running = false
    let timer: number | undefined
    // The same answer keeps its object, so that nothing is estimated or drawn again for it.
    const keep = (value: Stored) => setLocal(old =>
      old?.store === replica && JSON.stringify(old.value) === JSON.stringify(value) ? old : {store: replica, value})
    const show = (busy: boolean, failed: boolean) => setStatus(old =>
      old?.store === replica && old.busy === busy && old.failed === failed ? old : {store: replica, busy, failed})
    const run = async () => {
      if (running || signal.aborted) return
      running = true
      try {
        const value = await readRatings(replica)
        if (signal.aborted) return
        keep(value)
        if (request && value.enabled) timer ??= window.setInterval(visible, 60_000)
        if (request && value.enabled && !document.hidden) {
          if (value.pending.length) show(true, false)
          const merged = await syncRatings(replica, request, signal)
          if (signal.aborted) return
          keep(merged)
        }
        show(false, false)
      } catch {
        if (!signal.aborted) show(false, true)
      } finally { running = false }
    }
    const visible = () => { if (!document.hidden) void run() }
    void run()
    window.addEventListener('online', visible)
    document.addEventListener('visibilitychange', visible)
    return () => {
      controller.abort()
      window.clearInterval(timer)
      window.removeEventListener('online', visible)
      document.removeEventListener('visibilitychange', visible)
    }
  }, [store, request, revision, admitted])

  const value = local?.store === store ? local?.value : undefined
  const ratings = useMemo(() => new Map(value?.rows.flatMap(row =>
    row.stars === null ? [] : [[row.book_key, row.stars] as const])), [value])
  // No estimate shows while a book is open, and every page turn is a new snapshot.
  // Hold the last inputs until the reader closes.
  const settled = useRef({snapshot, history, shared})
  if (!reading) settled.current = {snapshot, history, shared}
  const inputs = settled.current
  const profile = useMemo(() => {
    const {snapshot, history, shared} = inputs
    const rows = history?.store === store ? history?.rows ?? noSessions : noSessions
    if (!excluded || (!rows.length && !shared.length && !ratings.size)) {
      return {estimates: new Map<string, TasteEstimate>(), suggestions: []}
    }
    const combined = mergeReadingActivity(rows, shared, 0)
    // The activity protocol carries seconds and words, but not forward page turns.
    const recorded = new Map(rows.map(row => [row.id, row]))
    return tasteProfile(snapshot, combined.map(row => {
      const session = recorded.get(row.id)
      return session ? {...row, progressionRead: session.progressionRead, difficulty: session.difficulty} : row
    }), ratings, excluded)
  }, [inputs.snapshot, store, inputs.history, inputs.shared, ratings, excluded])

  async function edit(action: (store: Replica) => Promise<Stored>) {
    if (!store) throw new Error('Storage unavailable')
    if (current.current !== store) return
    const updated = await action(store)
    if (current.current !== store) return
    setLocal({store, value: updated})
    refresh(n => n + 1)
  }
  return {
    ...profile, ratings, excluded,
    exclude: excluded && store ? async (key, value) => {
      if (current.current !== store) return
      const updated = await store.updatePreference<string[]>(exclusions, previous => {
        const keys = new Set(previous)
        if (value) keys.add(key)
        else keys.delete(key)
        return [...keys]
      })
      if (current.current === store) setIgnored({store, keys: new Set(updated)})
    } : undefined,
    ready: !!value, enabled: value?.enabled === true,
    busy: status?.store === store && status.busy, failed: status?.store === store && status.failed,
    setEnabled: enabled => edit(s => enableRatingSync(s, enabled)),
    rate: (key, stars) => edit(s => rateBook(s, key, stars)),
  }
}
