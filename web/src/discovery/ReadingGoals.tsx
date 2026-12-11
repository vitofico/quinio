import { useEffect, useState } from 'react'
import type { Replica } from '../data'
import type { Translate } from './translation'

/** A local active-time target. No reminders, streak penalty or account upload. */
export function ReadingGoals({storage, seconds, recording, t}: {storage: Replica; seconds: number; recording: boolean; t: Translate}) {
  const [goal, setGoal] = useState<{storage: Replica; minutes: number}>()
  const [failed, setFailed] = useState(false)
  const [busy, setBusy] = useState(false)
  const minutes = goal?.storage === storage ? goal.minutes : 0
  useEffect(() => {
    let live = true
    void storage.getPreference<number>('reading-goal-minutes').then(value => {
      if (live) setGoal({storage, minutes: typeof value === 'number' && value >= 1 && value <= 1440 ? value : 0})
    }).catch(() => { if (live) setFailed(true) })
    return () => { live = false }
  }, [storage])
  async function save(minutes: number) {
    if (!Number.isInteger(minutes) || minutes < 0 || minutes > 1440) return
    setBusy(true); setFailed(false)
    try { await storage.setPreference('reading-goal-minutes', minutes); setGoal({storage, minutes}) }
    catch { setFailed(true) }
    finally { setBusy(false) }
  }
  return <details>
    <summary>{t('Optional daily reading goal')}</summary>
    <label><input type="checkbox" checked={minutes > 0} disabled={busy || goal?.storage !== storage}
      onChange={event => void save(event.target.checked ? 15 : 0)} />{t('Use a local minutes target')}</label>
    {minutes > 0 && <>
      <label>{t('Minutes per day')}<input type="number" min="1" max="1440" key={minutes} defaultValue={minutes}
        disabled={busy} onBlur={event => {
          const value = Number(event.target.value)
          if (Number.isInteger(value) && value >= 1 && value <= 1440) void save(value)
          else event.target.value = String(minutes)
        }} /></label>
      {recording ? <><progress value={Math.min(seconds, minutes * 60)} max={minutes * 60} aria-label={t('Today’s reading goal')} />
        <p>{Math.floor(seconds / 60)} / {minutes} {t('minutes today')}</p></> : <p>{t('Recording is paused. Your goal waits without marking a missed day.')}</p>}
      <p>{t('Uses active reading time today. No reminders or penalties; the target stays in this browser.')}</p>
    </>}
    {failed && <p role="alert">{t('Could not save the reading goal. Try again.')}</p>}
  </details>
}
