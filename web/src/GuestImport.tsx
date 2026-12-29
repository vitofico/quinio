import { useEffect, useRef, useState } from 'react'
import { openReplica, type Replica, type ShelfBook } from './data'
import { importFailure } from './books/import'
import { interpolate } from './discovery/translation'

type Item = {book: ShelfBook; existing: boolean; conflict: boolean}
type Outcome = {id: string; title: string; message: string; failed?: boolean}

/** Originals stay in the guest library. Existing account reading data is never replaced. */
export function GuestImport({destination, t, initialOpen}: {initialOpen?: boolean; destination: Replica; t: (s: string) => string}) {
  const [books, setBooks] = useState<Item[]>([])
  const [selected, setSelected] = useState<Set<string>>(new Set())
  const [reading, setReading] = useState(false)
  const [keepConflicts, setKeepConflicts] = useState(false)
  const [outcomes, setOutcomes] = useState<Outcome[]>([])
  const [message, setMessage] = useState('')
  const [busy, setBusy] = useState(false)
  const stop = useRef(false)
  const open = () => openReplica(JSON.stringify([location.origin, 'local', '']))
  async function load() {
    if (busy) return
    const guest = await open()
    try {
      const [local, account] = await Promise.all([guest.snapshot(), destination.snapshot()])
      const items = local.books.filter(b => b.hasDownload).map(book => ({
        book, existing: account.books.some(b => b.key === book.key),
        conflict: Boolean(book.metadata_id && account.books.some(b => b.metadata_id === book.metadata_id && b.key !== book.key)),
      }))
      setBooks(items)
      setSelected(new Set(items.map(item => item.book.key)))
      setOutcomes([])
      setMessage(items.length ? '' : 'No local downloads')
    } finally { guest.close() }
  }
  async function copy() {
    if (busy) return
    stop.current = false
    setBusy(true)
    setMessage('')
    const completed: Outcome[] = []
    let guest: Replica | undefined
    try {
      guest = await open()
      const [local, account] = await Promise.all([guest.snapshot(), destination.snapshot()])
      const kept = [...account.books]
      for (const item of books.filter(item => selected.has(item.book.key))) {
        if (stop.current) break
        const book = item.book
        try {
          const existing = kept.find(b => b.key === book.key)
          const conflict = book.metadata_id && kept.some(b => b.metadata_id === book.metadata_id && b.key !== book.key)
          if (conflict && !keepConflicts) {
            completed.push({id: book.key, title: book.title, message: 'Different edition skipped', failed: true})
            continue
          }
          if (existing?.hasDownload) {
            completed.push({id: book.key, title: book.title, message: 'Already in library'})
            continue
          }
          const blob = await guest.getEpub(book.key)
          if (!blob) throw new Error('No local downloads')
          // Existing editions get their file only; their progress and notes remain authoritative.
          const passages = local.highlights.filter(h => h.document.content_hash === book.key)
          const progress = local.progress.find(p => p.document.content_hash === book.key)
          await destination.putBook(existing ?? book, blob, {
            matchKey: book.key, localOnly: conflict ? true : undefined,
            reading: reading && !existing && !conflict ? {progress, highlights: passages} : undefined,
          })
          kept.push(book)
          if (reading && !existing && conflict) {
            if (progress) await destination.putProgress(progress)
            for (const passage of passages) await destination.putHighlight(passage)
          }
          completed.push({id: book.key, title: book.title, message: 'Copied to your account'})
        } catch (error) {
          completed.push({id: book.key, title: book.title, message: importFailure(error), failed: true})
          if (error instanceof DOMException && error.name === 'QuotaExceededError') break
        }
        setOutcomes([...completed])
      }
      const done = new Set(completed.filter(item => !item.failed).map(item => item.id))
      setSelected(current => new Set([...current].filter(id => !done.has(id))))
      setMessage(stop.current ? 'Copy stopped. Unfinished books stay selected.' : 'Original local books are kept. Unfinished books stay selected.')
    } catch (error) { setMessage(importFailure(error)) }
    finally { guest?.close(); setOutcomes(completed); setBusy(false) }
  }
  return <details open={initialOpen} onToggle={event => {
    if (event.currentTarget.open) void load().catch(error => setMessage(String(error)))
  }}>
    <summary>{t('Copy local books to this account')}</summary>
    <p>{t('Preview the copies below. Existing account progress and passages stay unchanged. Original local books are kept.')}</p>
    {books.length > 0 && <>
      <button disabled={busy} onClick={() => setSelected(new Set(books.map(item => item.book.key)))}>{t('Select all')}</button>
      <ul>{books.map(({book, existing, conflict}) => <li key={book.key}>
        <label><input type="checkbox" checked={selected.has(book.key)} disabled={busy} onChange={event => setSelected(current => {
          const next = new Set(current)
          if (event.target.checked) next.add(book.key); else next.delete(book.key)
          return next
        })} />{book.title}</label>
        {existing && <span> · {t('Already in account: copy missing file only')}</span>}
        {conflict && !existing && <span> · {t('Different edition in account')}</span>}
      </li>)}</ul>
      <label><input type="checkbox" checked={reading} disabled={busy} onChange={event => setReading(event.target.checked)} />
        {t('Include progress and passages for new books')}</label>
      {books.some(item => item.conflict) && <label><input type="checkbox" checked={keepConflicts} disabled={busy}
        onChange={event => setKeepConflicts(event.target.checked)} />{t('Keep conflicting editions only in this browser')}</label>}
      <div className="actions">
        <button disabled={busy || !selected.size} onClick={() => void copy()}>{t('Copy selected books')}</button>
        {busy && <button onClick={() => { stop.current = true }}>{t('Stop after this book')}</button>}
      </div>
    </>}
    {outcomes.length > 0 && <ul aria-label={t('Copy results')}>{outcomes.map(item => <li key={item.id}>{item.title}: {t(item.message)}</li>)}</ul>}
    {message && <p role="status">{t(message)}</p>}
  </details>
}

export function GuestPrompt({destination, t}: {destination: Replica; t: (s: string) => string}) {
  const [count, setCount] = useState(0)
  const [preview, setPreview] = useState(false)
  useEffect(() => {
    let cancelled = false
    async function inspect() {
      if (await destination.getPreference('guest-prompt-seen') || cancelled) return
      const local = await openReplica(JSON.stringify([location.origin, 'local', '']))
      try {
        const [guest, account] = await Promise.all([local.snapshot(), destination.snapshot()])
        const downloaded = new Set(account.books.filter(b => b.hasDownload).map(b => b.key))
        if (!cancelled) setCount(guest.books.filter(b => b.hasDownload && !downloaded.has(b.key)).length)
      } finally { local.close() }
    }
    void inspect().catch(() => {})
    return () => { cancelled = true }
  }, [destination])
  if (!count) return null
  return <aside className="notice">
    {preview ? <GuestImport destination={destination} t={t} initialOpen /> : <>
      <p>{count === 1 ? t('1 book on this device can be copied to your account.')
        : interpolate(t, '{count} books on this device can be copied to your account.', { count })}</p>
      <button onClick={() => setPreview(true)}>{t('Copy local books to this account')}</button>
    </>}
    <button onClick={() => {
      setCount(0)
      void destination.updatePreference('guest-prompt-seen', () => true).catch(() => {})
    }}>{t('Dismiss')}</button>
  </aside>
}
