import { useEffect, useState } from 'react'
import type { Replica } from '../data'
import { interpolate, type Translate } from './translation'

/** A local active-time target. No reminders, streak penalty or account upload. */
export function ReadingGoals({storage, seconds: today, weekSeconds = 0, recording, t}: {weekSeconds?: number; storage: Replica; seconds: number; recording: boolean; t: Translate}) {
  const [weekly, setWeekly] = useState(false)
  const key = weekly ? 'weekly-reading-minutes' : 'reading-goal-minutes'
  const seconds = weekly ? weekSeconds : today
  useEffect(() => {
    let live = true
    void storage.getPreference<boolean>('weekly-reading').then(value => {
      if (live) setWeekly(value === true)
    }).catch(() => { if (live) setFailed(true) })
    return () => { live = false }
  }, [storage])
  const [goal, setGoal] = useState<{storage: Replica; minutes: number}>()
  const [revision, setRevision] = useState(0)
  const [failed, setFailed] = useState(false)
  const [busy, setBusy] = useState(false)
  const minutes = goal?.storage === storage ? goal.minutes : 0
  useEffect(() => {
    let live = true
    setGoal(undefined)
    void storage.getPreference<number>(key).then(value => {
      if (live) setGoal({storage, minutes: typeof value === 'number' && value >= 1 && value <= 1440 ? value : 0})
    }).catch(() => { if (live) setFailed(true) })
    return () => { live = false }
  }, [storage, key])
  async function save(minutes: number) {
    if (!Number.isInteger(minutes) || minutes < 0 || minutes > 1440) return
    setBusy(true); setFailed(false)
    try { await storage.setPreference(key, minutes); setGoal({storage, minutes}) }
    catch { setFailed(true); setRevision(value => value + 1) }
    finally { setBusy(false) }
  }
  async function choose(next: boolean) {
    if (busy || next === weekly) return
    setBusy(true); setFailed(false)
    try { await storage.setPreference('weekly-reading', next); setWeekly(next) }
    catch { setFailed(true) }
    finally { setBusy(false) }
  }
  return <details>
    <summary>{t('Reading goal')}</summary>
    <div className="segmented" role="group" aria-label={t('Reading goal')}>
      <button type="button" aria-pressed={!weekly} onClick={() => void choose(false)}>{t('Daily')}</button>
      <button type="button" aria-pressed={weekly} onClick={() => void choose(true)}>{t('Weekly')}</button>
    </div>
    <label><input type="checkbox" checked={minutes > 0} disabled={busy || goal?.storage !== storage}
      onChange={event => void save(event.target.checked ? weekly ? 105 : 15 : 0)} />{t('Use a local minutes target')}</label>
    {minutes > 0 && <>
      <label>{t(weekly ? 'Minutes per week' : 'Minutes per day')}<input type="number" min="1" max="1440" key={key + minutes + ":" + revision} defaultValue={minutes}
        disabled={busy} onBlur={event => {
          const value = Number(event.target.value)
          if (Number.isInteger(value) && value >= 1 && value <= 1440) void save(value)
          else event.target.value = String(minutes)
        }} /></label>
      {recording ? <><progress value={Math.min(seconds, minutes * 60)} max={minutes * 60} aria-label={t(weekly ? 'Last 7 days' : 'Today’s reading goal')} />
        <p>{interpolate(t, '{done} of {goal} minutes', {done: Math.floor(seconds / 60), goal: minutes})}</p></> : <p>{t('Recording is paused. Your goal waits without marking a missed day.')}</p>}
      <p>{t(weekly ? 'Rolling seven days including today. Local only, no reminders.' : 'Uses active reading time today. No reminders or penalties; the target stays in this browser.')}</p>
    </>}
    {failed && <p role="alert">{t('Could not save the reading goal. Try again.')}</p>}
  </details>
}
