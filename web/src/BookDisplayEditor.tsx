import { useState, useRef } from 'react'
import { authors } from './Shelf'
import { withDetails } from './details'
import type { Replica, ShelfBook } from './data'
import { bookDetailLabels } from './bookDetailLabels'

const lines = (book: ShelfBook) => book.authors?.join('\n') || book.author || ''

export function BookDisplayEditor({ own, storage, lang, t }: {
  own: ShelfBook; storage: Replica; lang: string; t: (key:string) => string
}) {
  const label = bookDetailLabels(lang)
  const opener = useRef<HTMLButtonElement>(null)
  const [draft, setDraft] = useState<{title:string; authors:string}>()
  const [saving, setSaving] = useState(false)
  const [failed, setFailed] = useState(false)
  const shown = withDetails(own)
  const base = withDetails({...own, displayEdits: undefined})
  const names = draft?.authors.split('\n').map(name => name.trim()).filter(Boolean) ?? []
  function close() {
    setDraft(undefined)
    setFailed(false)
    opener.current?.focus()
  }
  async function save(reset: boolean) {
    if (!draft || saving) return
    const changes: ShelfBook['displayEdits'] = {}
    if (!reset) {
      if (draft.title.trim() !== base.title) changes.title = draft.title.trim()
      if (names.length && names.join('\n') !== lines(base)) changes.authors = names
    }
    setSaving(true)
    try {
      await storage.setDisplayEdits(own.key, changes)
      close()
    } catch { setFailed(true) }
    finally { setSaving(false) }
  }
  return <div className="book-editor">
    <button className="link" ref={opener} type="button" aria-expanded={!!draft} onClick={() => {
      if (draft) close()
      else setDraft({title: shown.title, authors: lines(shown)})
    }}>{label('edit')}</button>
    {draft && <form onSubmit={event => {event.preventDefault(); void save(false)}}>
      <p className="hint">{label('scope')}</p>
      <label>{t('Title')}
        <input required autoFocus maxLength={512} value={draft.title}
          onChange={event => setDraft({...draft, title: event.target.value})} />
      </label>
      <small>{label('original')} · {own.title}</small>
      <label>{label('authors')}
        <textarea rows={3} value={draft.authors} onChange={event => setDraft({...draft, authors: event.target.value})} />
      </label>
      {authors(own) && <small>{label('original')} · {authors(own)}</small>}
      {failed && <p role="alert">{label('failed')}</p>}
      <div className="actions">
        <button type="submit" className="primary" disabled={saving || !draft.title.trim() || (!!lines(base) && !names.length)}>{t('Apply')}</button>
        <button type="button" disabled={saving} onClick={close}>{t('Cancel')}</button>
        {own.displayEdits && <button type="button" disabled={saving} onClick={() => void save(true)}>{label('reset')}</button>}
      </div>
    </form>}
  </div>
}
