import { useEffect, useRef, useState } from 'react'
import type { ReadingSession, Replica } from '../data'
import { discoveryFetch, discoveryJson, jsonBody, type DiscoveryRequest } from './api'

const path = '/library/v1/reading-activity'
const preference = 'sync-reading-activity'

type Activity = {
  id: string
  book_key: string
  title: string
  started_at: number
  utc_offset_seconds: number
  active_seconds: number
  words?: number | null
}
type Cutoff = {cleared_before: number}
type Page = Cutoff & {revision?: number; removed?: string[]; unchanged?: boolean; sessions: Activity[]; next: string | null}
type Snapshot = {enabled: boolean; cutoff: number; sessions: ReadingSession[]; failed?: boolean}
const empty: Snapshot = {enabled: false, cutoff: 0, sessions: []}

function fromActivity(row: Activity): ReadingSession {
  return {
    id: row.id, bookId: row.book_key, title: row.title, startedAt: row.started_at,
    utcOffsetMinutes: row.utc_offset_seconds / 60, seconds: row.active_seconds, words: row.words ?? undefined,
  }
}

function toActivity(row: ReadingSession): Activity {
  return {
    id: row.id, book_key: row.bookId, title: row.title.slice(0, 512), started_at: row.startedAt,
    utc_offset_seconds: Math.round(row.utcOffsetMinutes * 60), active_seconds: row.seconds,
    words: row.words === undefined ? undefined : Math.round(row.words),
  }
}

function newer(local: ReadingSession, remote?: ReadingSession) {
  return !remote || local.seconds > remote.seconds
    || (local.seconds === remote.seconds && Math.round(local.words ?? -1) > Math.round(remote.words ?? -1))
}

export function mergeReadingActivity(local: ReadingSession[], remote: ReadingSession[], cutoff: number): ReadingSession[] {
  const merged = new Map(remote.map(row => [row.id, row]))
  for (const row of local) {
    if (row.startedAt > cutoff && newer(row, merged.get(row.id))) merged.set(row.id, row)
  }
  return [...merged.values()]
}

type History = {
  revision?: number; remote: Map<string, ReadingSession>; cutoff: number; removed: string[]
}

export async function pullActivity(request: DiscoveryRequest, signal: AbortSignal, previous?: History): Promise<History> {
  let revision: number | undefined
  let removed: string[] = []
  const remote = new Map<string, ReadingSession>()
  let cursor: string | null = null
  let cutoff = 0
  do {
    const query = new URLSearchParams({ changes: 'true' })
    if (cursor) query.set('after', cursor)
    else if (previous?.revision !== undefined) query.set('known_revision', String(previous.revision))
    const page: Page = await discoveryJson(request, path + '?' + query, {signal})
    if (page.unchanged) {
      if (cursor || !previous || previous.revision === undefined || page.revision !== previous.revision ||
          page.cleared_before !== previous.cutoff) throw new Error('Missing reading history snapshot')
      return previous
    }
    if (cursor && (page.cleared_before !== cutoff || page.revision !== revision))
      throw new Error('Reading activity changed during sync')
    if (!cursor) removed = page.removed ?? []
    revision = page.revision
    cutoff = page.cleared_before
    for (const row of page.sessions) remote.set(row.id, fromActivity(row))
    cursor = page.next
  } while (cursor)
  return {remote, cutoff, revision, removed}
}

/** Sends one batch. When nobody else wrote since `history` was read, records it there instead of downloading all again. */
export async function pushActivity(request: DiscoveryRequest, signal: AbortSignal, history: History, rows: ReadingSession[]) {
  const sessions = rows.map(toActivity)
  const response = await discoveryFetch(request, path, jsonBody('PUT', {cleared_before: history.cutoff, sessions}, signal))
  const revision = Number(response.headers.get('X-Reading-Activity-Revision'))
  if (history.revision === undefined || revision !== history.revision + 1) return
  history.revision = revision
  for (const row of sessions) history.remote.set(row.id, fromActivity(row))
}

export function useReadingActivitySync(storage: Replica | null | undefined, request?: DiscoveryRequest) {
  const [result, setResult] = useState<{storage: Replica; request: DiscoveryRequest; value: Snapshot}>()
  const [busy, setBusy] = useState(false)
  const [revision, setRevision] = useState(0)
  const operation = useRef<AbortController | undefined>(undefined)
  const refresh = () => setRevision(value => value + 1)
  const snapshot = result && result.storage === storage && result.request === request ? result.value : undefined

  useEffect(() => {
    if (!storage || !request) return
    const replica: Replica = storage
    const transport: DiscoveryRequest = request
    const controller = new AbortController()
    const {signal} = controller
    let running = false
    let history: History | undefined
    const update = (get: (current: Snapshot) => Snapshot) => {
      if (!signal.aborted) setResult(previous => ({
        storage: replica, request: transport,
        value: get(previous?.storage === replica && previous.request === transport ? previous.value : empty),
      }))
    }

    async function sync() {
      if (running || signal.aborted || operation.current || document.hidden) return
      running = true
      try {
        const enabled = await replica.getPreference<boolean>(preference) === true
        if (!enabled) {
          update(() => empty)
          return
        }
        update(previous => ({...previous, enabled}))
        const current = await pullActivity(transport, signal, history)
        signal.throwIfAborted()
        const {remote, cutoff, removed} = current
        if (history !== current) {
          if (removed.length) await replica.removeReadingSessions(removed)
          await replica.applyReadingActivityReset(cutoff)
          history = current
          update(() => ({enabled, cutoff, sessions: [...remote.values()]}))
        } else {
          update(old => old.failed ? {...old, failed: false} : old)
        }
        const [, local] = await replica.readingStatistics()
        const pending = local.filter(row => row.startedAt > cutoff && newer(row, remote.get(row.id)))
        for (let index = 0; index < pending.length; index += 100) {
          if (await replica.getPreference<boolean>(preference) !== true) return
          await pushActivity(transport, signal, current, pending.slice(index, index + 100))
        }
      } catch {
        update(previous => ({...previous, failed: true}))
      } finally {
        running = false
      }
    }

    void sync()
    const timer = window.setInterval(sync, 60_000)
    window.addEventListener('online', sync)
    window.addEventListener('hashchange', sync)
    document.addEventListener('visibilitychange', sync)
    return () => {
      controller.abort()
      window.clearInterval(timer)
      window.removeEventListener('online', sync)
      window.removeEventListener('hashchange', sync)
      document.removeEventListener('visibilitychange', sync)
    }
  }, [storage, request, revision, busy])

  useEffect(() => () => { operation.current?.abort() }, [storage, request])

  async function change(action: (storage: Replica, request: DiscoveryRequest, signal: AbortSignal) => Promise<void>) {
    if (!storage || !request || operation.current) return
    const controller = new AbortController()
    operation.current = controller
    setBusy(true)
    try {
      await action(storage, request, controller.signal)
    } finally {
      operation.current = undefined
      setBusy(false)
    }
  }

  return {
    available: Boolean(storage && request), snapshot, busy, refresh,
    setEnabled: (enabled: boolean) => change(async (storage, request, signal) => {
      if (enabled) {
        // Verify this server can sync before storing consent on this device.
        await discoveryJson<Page>(request, path, {signal})
      }
      signal.throwIfAborted()
      await storage.setPreference(preference, enabled)
      setResult(({storage, request, value: {...empty, enabled}}))
    }),
    remove: (ids: string[]) => change(async (replica, transport, signal) => {
      if (!snapshot?.enabled) throw new Error('Activity sync disabled')
      for (let i = 0; i < ids.length; i += 500) {
        const batch = ids.slice(i, i + 500)
        await discoveryJson<void>(transport, path + '/remove', jsonBody('POST', {ids: batch}, signal))
        signal.throwIfAborted()
        await replica.removeReadingSessions(batch)
        const removed = new Set(batch)
        setResult(old => old?.storage === replica && old.request === transport ? {
          ...old, value: {...old.value, sessions: old.value.sessions.filter(row => !removed.has(row.id))},
        } : old)
      }
    }),
    clear: () => change(async (storage, request, signal) => {
      const {cleared_before: cutoff} = await discoveryJson<Cutoff>(request, path, {method: 'DELETE', signal})
      signal.throwIfAborted()
      await storage.applyReadingActivityReset(cutoff)
      setResult({storage, request, value: {enabled: true, cutoff, sessions: []}})
    }),
  }
}

export type ReadingActivitySync = ReturnType<typeof useReadingActivitySync>
