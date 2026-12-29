import { useEffect, useRef, useState } from 'react'
import type { ReadingSession, Replica } from '../data'
import { formatRecorded } from '../duration'
import type { DiscoveryBook } from './books'
import { tasteLabels } from './tasteLabels'
import { profileLabels } from './profileLabels'
import './reflection.css'

type Props = { storage: Replica; lang: string }
type Entries = Map<string, string>
const key = 'journal-entries'
const listeners = new Set<(store: Replica, id: string) => void>()
// Text not saved yet, with the saved text it started from. It waits here while the reader is on another page.
const drafts = new WeakMap<Replica, Map<string, {text: string; from: string}>>()
function keepDraft(store: Replica, id: string, text: string, from: string) {
  const kept = drafts.get(store) ?? new Map()
  drafts.set(store, kept)
  if (text === from) kept.delete(id)
  else kept.set(id, {text, from})
}
function notify(store: Replica, id: string) {
  for (const listener of listeners) listener(store, id)
}

// Keep user-written reflections independently editable after a book or its history goes away.
// Only the opaque key and the reader's own text are stored.
export function JournalArchive({books, storage, shared = [], lang}: Props & {
  books: readonly DiscoveryBook[]
  /** Sessions from the account, beside those this browser recorded. */
  shared?: readonly ReadingSession[]
}) {
  const [entries, setEntries] = useState<{store: Replica; rows: Entries; sessions: ReadingSession[]}>()
  const [error, setError] = useState(false)
  const copy = profileLabels(lang)
  useEffect(() => {
    let revision = 0
    function load(store: Replica) {
      if (store !== storage) return
      const number = ++revision
      void Promise.all([store.getPreference<Entries>(key), store.readingStatistics()]).then(([rows, [, sessions]]) => {
        if (number === revision) setEntries({store, rows: rows ?? new Map(), sessions})
      }).catch(() => { if (number === revision) setError(true) })
    }
    load(storage)
    listeners.add(load)
    return () => { revision++; listeners.delete(load) }
  }, [storage])
  const rows = entries?.store === storage ? entries.rows : undefined
  const titles = new Map(books.map(b => ['book:' + b.id, b.title]))
  const sessions = new Map([...shared, ...entries?.sessions ?? []].map(session => ['session:' + session.id, session]))
  function title(id: string) {
    const session = sessions.get(id)
    if (session) return session.title + ' · ' + formatRecorded(session, lang, 'medium')
    // Deleted, or recorded on another device whose sessions this browser does not have now.
    return titles.get(id) ?? (id.startsWith('session:') ? copy('missingSession') : '')
  }
  return <>
    <p className="hint">{copy('local')} {copy('keep')}</p>
    {error && <p role="alert">{tasteLabels(lang)('storageError')}</p>}
    {!!rows?.size && <details>
      <summary>{copy('all')} · {rows.size}</summary>
      {[...rows].map(([id, text]) => <Reflection key={id} id={id} title={title(id) + ' “' + text.slice(0,48) + (text.length > 48 ? '…' : '') + '”'}
        storage={storage} lang={lang} />)}
    </details>}
  </>
}

export function Reflection({id, title, storage, lang}: Props & {id: string; title: string}) {
  const [expanded, setExpanded] = useState(() => !!drafts.get(storage)?.has(id))
  const [saved, setSaved] = useState<{store: Replica; text: string}>()
  const [draft, setDraft] = useState('')
  const [failed, setFailed] = useState(false)
  // What another tab saved meanwhile, until the reader chooses between the two.
  const [conflict, setConflict] = useState<{store: Replica; text: string}>()
  const input = useRef<HTMLTextAreaElement>(null)
  const settling = useRef(false)
  const [busy, setBusy] = useState(false)
  const [done, setDone] = useState(false)
  const copy = profileLabels(lang)

  const loaded = saved?.store === storage ? saved.text : undefined
  const theirs = conflict?.store === storage ? conflict.text : undefined
  // The button that settled it is gone, so the keyboard goes back to the text.
  useEffect(() => {
    if (busy || !settling.current) return
    settling.current = false
    if (theirs === undefined) input.current?.focus()
  }, [busy, theirs])
  useEffect(() => {
    if (loaded === undefined || busy || draft !== loaded) return
    function reload(store: Replica, changed: string) {
      if (store === storage && changed === id) {
        setDone(false)
        setSaved(undefined)
      }
    }
    listeners.add(reload)
    return () => { listeners.delete(reload) }
  }, [storage, id, loaded, draft, busy])
  useEffect(() => {
    if (!expanded || loaded !== undefined) return
    let live = true
    void storage.getPreference<Entries>(key).then(entries => {
      if (!live) return
      const value = entries?.get(id) ?? '', kept = drafts.get(storage)?.get(id)
      // From the text the draft started with, saving notices a change made meanwhile in another tab.
      setSaved({store: storage, text: kept?.from ?? value})
      setDraft(kept?.text ?? value)
    }).catch(() => { if (live) setFailed(true) })
    return () => { live = false }
  }, [expanded, storage, id, loaded])
  async function save(from = loaded) {
    if (from === undefined) return
    setBusy(true)
    setFailed(false)
    const changed = new Error()
    try {
      const text = draft.trim()
      await storage.updatePreference<Entries>(key, previous => {
        const entries = previous ?? new Map()
        const current = entries.get(id) ?? ''
        if (current !== from) {
          changed.message = current
          throw changed
        }
        if (text) entries.set(id, text)
        else entries.delete(id)
        return entries
      })
      keepDraft(storage, id, text, text)
      notify(storage, id)
      setSaved({store: storage, text})
      setDraft(text)
      setDone(true)
      setConflict(undefined)
    } catch (reason) {
      if (reason === changed) setConflict({store: storage, text: changed.message})
      else setFailed(true)
    }
    finally { setBusy(false) }
  }
  function keepMine() {
    settling.current = true
    void save(theirs)
  }
  function useTheirs(text: string) {
    settling.current = true
    keepDraft(storage, id, text, text)
    setSaved({store: storage, text})
    setDraft(text)
    setConflict(undefined)
  }
  return <details className="journal-entry" open={expanded} onToggle={event => setExpanded(event.currentTarget.open)}>
    <summary>{copy('journal')} · {title}</summary>
    {loaded !== undefined && <>
      <textarea ref={input} rows={4} value={draft} aria-label={title} disabled={busy}
        onChange={e => { setDraft(e.target.value); keepDraft(storage, id, e.target.value, loaded); setDone(false) }} />
      <button className="primary" disabled={busy || theirs !== undefined || draft.trim() === loaded} onClick={() => void save()}>{copy('save')}</button>
      {done && <span role="status">{copy('saved')}</span>}
      {theirs !== undefined && <>
        <p role="alert">{copy('conflict')}</p>
        <blockquote className="journal-other">{theirs || copy('erased')}</blockquote>
        <div className="discovery-actions">
          <button disabled={busy} onClick={keepMine}>{copy('mine')}</button>
          <button disabled={busy} onClick={() => useTheirs(theirs)}>{copy('theirs')}</button>
        </div>
      </>}
    </>}
    {failed && <p role="alert">{tasteLabels(lang)('storageError')}</p>}
  </details>
}
