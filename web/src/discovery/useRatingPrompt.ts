import { useEffect, useState } from 'react'
import type { Replica } from '../data'

const preference = 'ask-for-rating'

/** Only a successful local finish can trigger a prompt. Imported and synced positions can't. */
export function useRatingPrompt(storage: Replica | null, report: (message: string) => void) {
  const [saved, setSaved] = useState<{storage: Replica; enabled: boolean}>()
  const [pending, setPending] = useState<{storage: Replica; key: string}>()
  const [saving, setSaving] = useState(false)
  useEffect(() => {
    if (!storage) return
    let live = true
    void storage.getPreference<boolean>(preference).then(value => {
      if (live) setSaved({storage, enabled: value !== false})
    }, () => { if (live) report('Storage is unavailable.') })
    return () => { live = false }
  }, [storage, report])

  const enabled = saved?.storage === storage ? saved.enabled : undefined
  async function change(value: boolean) {
    if (!storage) return
    setSaving(true)
    try {
      await storage.setPreference(preference, value)
      setSaved({storage, enabled: value})
      if (!value) setPending(undefined)
    } catch {
      report('Storage is unavailable.')
    } finally {
      setSaving(false)
    }
  }
  return {
    enabled, saving, change,
    pending: enabled && pending?.storage === storage ? pending?.key : undefined,
    finish: (key: string) => { if (storage && enabled !== false) setPending({storage, key}) },
    dismiss: () => setPending(undefined),
  }
}

export type RatingPrompt = ReturnType<typeof useRatingPrompt>
