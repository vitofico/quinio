import { useMemo, useSyncExternalStore } from 'react'
import type { Replica } from '../data'
import { ImportCancelled } from './import'

type Transfer = {title: string; key?: string; busy?: boolean; error?: string}

/** Session-only activity belongs to the open library. Keep no credential, URL or retry callback. */
function createTransfers() {
  let items: Record<string, Transfer> = {}
  const listeners = new Set<() => void>()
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
    async run(id: string, title: string, start: () => Promise<string | void>) {
      if (items[id]?.busy) return
      update(id, {title, busy: true})
      try {
        const key = await start()
        update(id, {title, key: key || undefined})
      } catch (error) {
        if (error instanceof ImportCancelled || (error instanceof Error && error.name === 'AbortError')) update(id)
        else update(id, {title, error: error instanceof Error ? error.message : String(error)})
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
  return {items, run: transfers.run, dismiss: transfers.dismiss}
}
