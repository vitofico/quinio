import { useEffect, useState } from 'react'
import { changedDetails } from './data/detailsHistory'
import type { DetailsHistoryEntry, Replica, ShelfBook } from './data'

export function DetailsHistory({storage, books, t}: {storage: Replica; books: ShelfBook[]; t: (key: string) => string}) {
  const [history, setHistory] = useState<DetailsHistoryEntry[]>([])
  const [selected, setSelected] = useState<Set<string>>(new Set())
  const [busy, setBusy] = useState(false)
  const [failed, setFailed] = useState(false)
  const labels = {title: 'Title', authors: 'Authors', series_name: 'Series', series_index: 'Series position', description: 'Description', subjects: 'Subjects', language: 'Language', isbn: 'ISBN', year: 'Year', publisher: 'Publisher'}
  const load = () => storage.detailsHistory().then(setHistory)
  useEffect(() => { void load().catch(() => setFailed(true)) }, [storage])
  async function undo() {
    setBusy(true); setFailed(false)
    try {
      for (const entry of history.filter(entry => selected.has(entry.id))) await storage.rollbackDetails(entry.id)
      await load(); setSelected(new Set())
    } catch { setFailed(true) }
    finally { setBusy(false) }
  }
  return <details onToggle={event => { if (event.currentTarget.open) void load().catch(() => setFailed(true)) }}>
    <summary>{t('Book details history')}</summary>
    <p>{t('Recent metadata changes stay in this browser. Undo preserves fields and covers changed afterward. Older history may be trimmed to save space.')}</p>
    {history.length ? <>
      <ul>{history.map(entry => {
        const changed = changedDetails(entry.before, entry.after)
        return <li key={entry.id}>
          <label><input type="checkbox" checked={selected.has(entry.id)} disabled={busy} onChange={event => setSelected(current => {
            const next = new Set(current); if (event.target.checked) next.add(entry.id); else next.delete(entry.id); return next
          })} />{books.find(book => book.key === entry.key)?.title ?? entry.after.answer?.book.title ?? t('Book')}</label>
          {' · '}{new Date(entry.at).toLocaleString(document.documentElement.lang)}
          <dl>{changed.map(field => <div key={field}><dt>{t(labels[field])}</dt><dd>
            {String(entry.before?.answer?.book[field] ?? entry.after.basis?.[field] ?? '')} → {String(entry.after.answer?.book[field] ?? '')}
          </dd></div>)}</dl>
          {!changed.length && <p>{t('Cover or display selection changed')}</p>}
        </li>
      })}</ul>
      <button disabled={busy || !selected.size} onClick={() => void undo()}>{t('Undo selected changes')}</button>
    </> : <p>{t('No recent metadata changes')}</p>}
    {failed && <p role="alert">{t('Could not update details history. Try again.')}</p>}
  </details>
}
