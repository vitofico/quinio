import { useState } from 'react'
import type { ReadingSession } from '../data'
import type { Translate } from './translation'
import { ask } from '../ask'

export function filterReadingHistory(sessions: ReadingSession[], book: string, from: string, to: string) {
  return sessions.filter(session => {
    const day = recordedDate(session).toISOString().slice(0, 10)
    return (!book || session.bookId === book) && (!from || day >= from) && (!to || day <= to)
  })
}

function recordedDate(session: ReadingSession) {
  return new Date(session.startedAt + session.utcOffsetMinutes * 60_000)
}

export function ReadingHistoryRemoval({sessions, account, remove, t, disabled}: {
  sessions: ReadingSession[]; account: boolean; disabled?: boolean; remove: (ids: string[]) => Promise<void>; t: Translate;
}) {
  const [book, setBook] = useState('')
  const [from, setFrom] = useState(''), [to, setTo] = useState('')
  const [selected, setSelected] = useState<Set<string>>(new Set())
  const [busy, setBusy] = useState(false), [failed, setFailed] = useState(false)
  const blocked = busy || disabled
  const filtered = filterReadingHistory(sessions, book, from, to)
  const [page, setPage] = useState(0)
  const pages = Math.ceil(filtered.length / 100)
  const current = Math.min(page, Math.max(0, pages - 1))
  const ids = filtered.filter(session => selected.has(session.id)).map(session => session.id)
  async function erase() {
    if (!ids.length || !(await ask(ids.length + ' ' + t('sessions selected') + '. ' + t(account
      ? 'Delete the selected reading sessions from this browser, your account and synced devices? Other sessions stay.'
      : 'Delete the selected reading sessions from this browser only? Other sessions stay.'),
    {confirm: t('Delete selected sessions'), cancel: t('Cancel'), destructive: true}))) return
    setBusy(true); setFailed(false)
    try { await remove(ids); setPage(0); setSelected(new Set()) }
    catch { setFailed(true) }
    finally { setBusy(false) }
  }
  return <details>
    <summary>{t('Delete selected reading history')}</summary>
    <p>{t(account ? 'Deletion applies to your account and synced devices.' : 'Deletion applies only to this browser. Account copies are kept.')}</p>
    <label>{t('Book')}<select value={book} disabled={blocked} onChange={event => {setBook(event.target.value); setPage(0); setSelected(new Set())}}>
      <option value="">{t('All books')}</option>{[...new Map(sessions.map(session => [session.bookId, session.title])).entries()]
        .map(([id, title]) => <option key={id} value={id}>{title}</option>)}</select></label>
    <label>{t('From date')}<input type="date" value={from} disabled={blocked} onChange={event => {setFrom(event.target.value); setPage(0); setSelected(new Set())}} /></label>
    <label>{t('Through date')}<input type="date" value={to} min={from} disabled={blocked} onChange={event => {setTo(event.target.value); setPage(0); setSelected(new Set())}} /></label>
    <button disabled={blocked} onClick={() => setSelected(new Set(filtered.map(session => session.id)))}>{t('Select matching sessions')}</button>
    <p>{ids.length} / {filtered.length} {t('sessions selected')}</p>
    <ul>{filtered.slice(current * 100, current * 100 + 100).map(session => <li key={session.id}><label><input type="checkbox" disabled={blocked}
      checked={selected.has(session.id)} onChange={event => setSelected(current => {
        const next = new Set(current); if (event.target.checked) next.add(session.id); else next.delete(session.id); return next
      })} />{session.title} · {recordedDate(session).toLocaleString(document.documentElement.lang || 'en', {timeZone:'UTC'})} · {Math.round(session.seconds)} s</label></li>)}</ul>
    {pages > 1 && <div>
      <button disabled={blocked || !current} onClick={() => setPage(current - 1)}>{t('Previous')}</button>
      {current + 1} / {pages}
      <button disabled={blocked || current + 1 >= pages} onClick={() => setPage(current + 1)}>{t('Next')}</button>
    </div>}
    <button disabled={blocked || !ids.length} onClick={() => void erase()}>{t('Delete selected sessions')}</button>
    {failed && <p role="alert">{t('Could not delete the selected sessions. Try again.')}</p>}
  </details>
}
