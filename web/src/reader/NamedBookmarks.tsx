import { useEffect, useRef, useState } from 'react'
import type { Replica } from '../data'
import type { Locator } from './anchors'
import { ask } from '../ask'

export interface NamedBookmark { id: string; name: string; locator: string }

type Edit = {add: NamedBookmark} | {remove: string} | {rename: string; name: string}

export function editBookmarks(rows: NamedBookmark[] = [], edit: Edit) {
  if ('add' in edit) return [...rows, edit.add]
  if ('remove' in edit) return rows.filter(row => row.id !== edit.remove)
  if (!rows.some(row => row.id === edit.rename)) throw new Error('Removed bookmark')
  return rows.map(row => row.id === edit.rename ? {...row, name: edit.name} : row)
}

export function targetName(label: string, text: string, index: number) {
  return label + ' ' + (index + 1) + ' · ' + text.trim().slice(0, 40).replace(/\s+/g, ' ')
}

interface Props {
  t: (key: string) => string
  storage: Replica
  bookId: string
  capture?: () => Promise<Locator | undefined>
  jump: (raw: string) => void
}

export function NamedBookmarks({t, storage, bookId, capture, jump}: Props) {
  const key = 'positions:' + bookId
  const [bookmarks, setBookmarks] = useState<NamedBookmark[]>([])
  const [name, setName] = useState('')
  const [drafts, setDrafts] = useState<Record<string, string>>({})
  const [busy, setBusy] = useState(false)
  const [failed, setFailed] = useState<'load' | 'save'>()
  const [attempt, setAttempt] = useState(0)
  const generation = useRef(0)
  useEffect(() => {
    const refresh = () => {
      const token = ++generation.current
      void storage.getBookmark<NamedBookmark[]>(key).then(rows => {
        if (generation.current !== token) return
        setBookmarks(rows ?? [])
        setFailed(problem => problem === 'load' ? undefined : problem)
      }).catch(() => { if (generation.current === token) setFailed('load') })
    }
    refresh()
    const unsubscribe = storage.subscribe(refresh)
    return () => { generation.current++; unsubscribe() }
  }, [storage, key, attempt])
  async function save(change?: Edit) {
    if (busy) return
    setBusy(true)
    setFailed(undefined)
    try {
      if (!change) {
        const locator = await capture?.()
        if (!locator || !name.trim()) return
        change = {add: {id: crypto.randomUUID(), name: name.trim(), locator: JSON.stringify(locator)}}
      }
      const edit = change
      const updated = await storage.updateBookmark<NamedBookmark[]>(key, rows => editBookmarks(rows, edit))
      setBookmarks(updated)
      if ('add' in edit) setName('')
      else {
        const id = 'rename' in edit ? edit.rename : edit.remove
        setDrafts(current => { const next = {...current}; delete next[id]; return next })
      }
    } catch { setFailed('save') }
    finally { setBusy(false) }
  }
  return <>
    <h3>{t('Named bookmarks')}</h3>
    {failed === 'save' && <p role="alert">{t('Could not save bookmark')}</p>}
    {failed === 'load' && <p role="alert">{t('Could not load bookmarks')} <button type="button" onClick={() => setAttempt(attempt + 1)}>{t('Retry')}</button></p>}
    <form className="qr-fields" onSubmit={event => { event.preventDefault(); void save() }}>
      <label>{t('Bookmark name')} <input value={name} readOnly={busy} maxLength={120} enterKeyHint="done" onChange={event => setName(event.target.value)} /></label>
      <button type="submit" disabled={busy || !capture || !name.trim()}>{t('Add bookmark')}</button>
    </form>
    {bookmarks.map((mark, i) => {
      const draft = drafts[mark.id] ?? mark.name
      const label = (action: string) => targetName(t(action), mark.name, i)
      return <form className="qr-fields" key={mark.id} role="group" aria-label={label('Bookmark name')}
        onSubmit={event => { event.preventDefault(); void save({rename: mark.id, name: draft.trim()}) }}>
        <label>{t('Bookmark name')} <input value={draft} aria-label={label('Bookmark name')} readOnly={busy} maxLength={120} enterKeyHint="done"
          onChange={event => setDrafts({...drafts, [mark.id]: event.target.value})} /></label>
        <div className="qr-actions">
          <button type="submit" aria-label={label('Save name')} disabled={busy || !draft.trim()}>{t('Save name')}</button>
          <button type="button" aria-label={label('Go to bookmark')} onClick={() => jump(mark.locator)}>{t('Go to bookmark')}</button>
          <button type="button" aria-label={label('Remove bookmark')} disabled={busy} onClick={async () => {
            if (await ask(t('Remove this bookmark?'), {confirm: t('Remove bookmark'), cancel: t('Cancel'), destructive: true})) void save({remove: mark.id})
          }}>{t('Remove bookmark')}</button>
        </div>
      </form>
    })}
  </>
}
