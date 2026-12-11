import { useEffect, useRef, useState } from 'react'
import type { Replica } from '../data'

/** Upload consent belongs to this library; an unread or different library starts off. */
export function useHostingConsent(storage: Replica | null, report: (message: string) => void) {
  const [saved, setSaved] = useState<{storage: Replica; on: boolean}>()
  const revision = useRef(0)
  useEffect(() => {
    const attempt = ++revision.current
    if (!storage) return
    let live = true
    void storage.getPreference<boolean>('keep-on-server').then(on => {
      if (live && revision.current === attempt) setSaved({storage, on: on === true})
    }).catch(() => { if (live) report('Storage is unavailable.') })
    return () => { live = false }
  }, [storage, report])
  const on = saved?.storage === storage && saved.on
  async function change(on: boolean) {
    if (!storage) return
    const attempt = ++revision.current
    setSaved({storage, on})
    try {
      await storage.setPreference('keep-on-server', on)
    } catch {
      if (attempt === revision.current) setSaved({storage, on: false})
      report('Quinio could not save the upload setting. Automatic uploads are off.')
    }
  }
  // The account can be known before IndexedDB opens. Enabling the switch
  // then would discard an early click or show the wrong saved value.
  const ready = storage !== null && saved?.storage === storage
  return [Boolean(on), change, ready] as const
}
