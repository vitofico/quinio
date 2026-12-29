import { useCallback, useEffect, useMemo, useRef, useState } from 'react'
import {
  openReplica,
  type Replica,
  type ReplicaSnapshot,
  type SyncTransport,
} from './data'
import { unanswered } from './account/useAccount'
/** A failed sync in words for the reader: English keys for `t`. */
function syncFailure(error: unknown) {
  return unanswered(error) ? new Error('Quinio could not reach the server to sync. Your changes are kept in this browser.') :
    error instanceof Error || error instanceof DOMException ? error : new Error(String(error))
}
export const empty: ReplicaSnapshot = {
  books: [],
  progress: [],
  highlights: [],
  pending: 0,
  readyToSync: false,
}
export function useReplica(
  namespace: string,
  request: SyncTransport | undefined,
  /** With `replaces`, only a notice that still says that is replaced. */
  report: (message: string, replaces?: string) => void,
  syncEnabled: boolean,
  showingCovers = true,
) {
  const [replica, setReplica] = useState<Replica | null>(null)
  const [snapshot, setSnapshot] = useState(empty)
  const [busy, setBusy] = useState(false)
  // The browser's storage did not open, so nothing that waits for it will come.
  const [unavailable, setUnavailable] = useState(false)
  const ready = useMemo<{attempt?: Promise<Replica>}>(() => ({}), [namespace, request, report, syncEnabled])
  const storage = () => ready.attempt ?? Promise.reject(new Error('Storage is unavailable.'))
  const [syncStatus, setSyncStatus] = useState<{last?:number; failed:boolean}>({failed:false})
  const failures = useRef(0)
  // What the reader was told about the failing sync, until one succeeds.
  const told = useRef('')
  const running = useRef<Promise<void> | null>(null)
  useEffect(() => {
    let closed = false
    let db: Replica | undefined,
      unsubscribe: (() => void) | undefined,
      serial = 0
    let succeed!: (value: Replica) => void, fail!: (error: Error) => void
    ready.attempt = new Promise<Replica>((resolve, reject) => { succeed = resolve; fail = reject })
    // A user might never attempt an import.
    void ready.attempt.catch(() => {})
    setReplica(null)
    setSnapshot(empty)
    setUnavailable(false)
    openReplica(namespace, request, { syncEnabled })
      .then(async (value) => {
        if (closed) {
          value.close()
          return
        }
        db = value
        const refresh = async () => {
          const revision = ++serial
          const result = await value.snapshot()
          if (!closed && serial === revision) setSnapshot(result)
        }
        unsubscribe = value.subscribe(() => {
          void refresh().catch((e) => {
            if (!closed) report(String(e))
          })
        })
        await refresh()
        if (!closed) { setReplica(value); succeed(value) }
      })
      .catch((e) => {
        if (closed) return
        unsubscribe?.()
        db?.close()
        fail(new Error('Storage is unavailable.'))
        setUnavailable(true)
        report(String(e))
      })
    return () => {
      closed = true
      ready.attempt = undefined
      fail(new DOMException('Storage closed', 'AbortError'))
      unsubscribe?.()
      db?.close()
    }
  }, [namespace, request, report, syncEnabled, ready])
  /** `fresh`: a sync already running may have missed a change just made, so one more follows it. */
  const sync = useCallback(async (fresh = false) => {
    if (fresh) await running.current?.catch(() => undefined)
    if (!replica || !request || !navigator.onLine) return
    if (!running.current) {
      setBusy(true)
      running.current = replica
        .sync()
        .then(
          () => {
            failures.current = 0
            if (told.current) report('', told.current)
            told.current = ''
            setSyncStatus({last:Date.now(),failed:false})
          },
          (cause) => {
            const error = syncFailure(cause)
            failures.current++
            setSyncStatus(last => ({...last,failed:true}))
            // A retry that fails for the same reason is no news.
            if (error.name !== 'AbortError' && error.message !== told.current) {
              told.current = error.message
              report(error.message)
            }
            throw error
          },
        )
        .finally(() => {
          running.current = null
          setBusy(false)
        })
    }
    return running.current
  }, [replica, request, report])
  useEffect(() => {
    if (!replica || !request) return
    const run = () => {
      void sync().catch(() => undefined)
    }
    run()
    const visible = () => {
      if (document.visibilityState === 'visible') run()
    }
    window.addEventListener('online', run)
    document.addEventListener('visibilitychange', visible)
    return () => {
      window.removeEventListener('online', run)
      document.removeEventListener('visibilitychange', visible)
    }
  }, [sync, request, replica])
  const previous = useRef(showingCovers)
  useEffect(() => {
    const returning = showingCovers && !previous.current
    previous.current = showingCovers
    if (!replica || !request || !showingCovers) return
    const refresh = () => {
      if (document.visibilityState === 'visible' && navigator.onLine) {
        void replica.syncCovers().catch(() => undefined)
      }
    }
    if (returning) refresh()
    const timer = window.setInterval(refresh, 60_000)
    return () => window.clearInterval(timer)
  }, [replica, request, showingCovers])
  useEffect(() => {
    if (!snapshot.readyToSync || !request || busy || !navigator.onLine) return
    const id = setTimeout(
      () => {
        void sync().catch(() => undefined)
      },
      Math.min(60000, 1100 * 2 ** Math.min(6, failures.current)),
    )
    return () => clearTimeout(id)
  }, [busy, snapshot.readyToSync, sync, request])
  return { replica, storage, snapshot, sync, busy, syncStatus, unavailable }
}
