import { useMemo, useSyncExternalStore } from 'react'
import type { Replica } from '../data'
import { ImportCancelled } from './import'

type Transfer = {title: string; key?: string; busy?: boolean; error?: string; progress?: {received: number; total?: number}}
export type TransferTask = {
  signal: AbortSignal
  /** Reported while the transfer can still be cancelled; call it empty once it cannot. */
  progress: (received?: number, total?: number) => void
}

/** What to show of a running transfer: a percentage, or megabytes when the size is unknown. */
export function progressText({progress}: Transfer, locale: string) {
  if (!progress?.received) return ''
  const {received, total} = progress
  // A compressed answer states a size smaller than what arrives.
  return ' ' + (total && received <= total
    ? new Intl.NumberFormat(locale, {style: 'percent'}).format(Math.floor(received * 100 / total) / 100)
    : new Intl.NumberFormat(locale, {style: 'unit', unit: 'megabyte', maximumFractionDigits: 1}).format(received / 1e6))
}

/** Session-only activity belongs to the open library. Keep no credential, URL or retry callback. */
function createTransfers() {
  let items: Record<string, Transfer> = {}
  const listeners = new Set<() => void>()
  const running = new Map<string, AbortController>()
  function update(id: string, value?: Transfer) {
    const next = {...items}
    if (!value) delete next[id]
    else next[id] = value
    const completed = Object.keys(next).filter(key => !next[key].busy)
    while (completed.length > 20) delete next[completed.shift()!]
    items = next
    listeners.forEach(fn => fn())
  }
  return {
    snapshot: () => items,
    subscribe(fn: () => void) {
      listeners.add(fn)
      return () => { listeners.delete(fn) }
    },
    dismiss(id: string) { if (!items[id]?.busy) update(id) },
    cancel(id: string) { if (items[id]?.progress) running.get(id)?.abort() },
    async run(id: string, title: string, start: (task: TransferTask) => Promise<string | void>) {
      if (items[id]?.busy) return
      const controller = new AbortController()
      running.set(id, controller)
      update(id, {title, busy: true})
      let shown = -1
      const progress = (received?: number, total?: number) => {
        // One update per visible step: a percent, or a tenth of a megabyte.
        const step = received === undefined ? -1 : Math.floor(total ? received * 100 / total : received / 1e5)
        if (step === shown || !items[id]?.busy) return
        shown = step
        update(id, {title, busy: true, progress: received === undefined ? undefined : {received, total}})
      }
      try {
        const key = await start({signal: controller.signal, progress})
        update(id, {title, key: key || undefined})
      } catch (error) {
        if (controller.signal.aborted || error instanceof ImportCancelled || (error instanceof Error && error.name === 'AbortError')) update(id)
        else update(id, {title, error: error instanceof Error ? error.message : String(error)})
      } finally {
        running.delete(id)
      }
    },
  }
}
const byReplica = new WeakMap<Replica, ReturnType<typeof createTransfers>>()

export function useTransfers(replica?: Replica) {
  const transfers = useMemo(() => {
    if (!replica) return createTransfers()
    const active = byReplica.get(replica) ?? createTransfers()
    byReplica.set(replica, active)
    return active
  }, [replica])
  const items = useSyncExternalStore(transfers.subscribe, transfers.snapshot)
  return {items, run: transfers.run, dismiss: transfers.dismiss, cancel: transfers.cancel}
}
