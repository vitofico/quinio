import { useEffect, useState } from 'react'
import type { Replica } from '../data'
import type { InsightMetadata } from './api'
import { normalizeIsbn, type DiscoveryBook } from './books'
import type { Translate } from './translation'
import { insert } from '../ReadingLists'

type Wish = {isbn: string; title: string; author?: string | null; source: string; savedAt: string; bookId?: string}
const preference = 'want-to-read'

/** A private local list, separate from owned books, reading progress and profile inputs. */
export function WantToRead({storage, metadata, books, onOpenBook, t}: {
  storage: Replica; metadata?: InsightMetadata; books: readonly DiscoveryBook[];
  onOpenBook?: (key: string) => void; t: Translate;
}) {
  const [state, setState] = useState<{storage: Replica; items: Wish[]}>()
  const [error, setError] = useState('')
  const [busy, setBusy] = useState(false)
  // The last wish taken off the list and where it stood.
  const [removed, setRemoved] = useState<{storage: Replica; item: Wish; index: number}>()
  const items = state?.storage === storage ? state.items : []
  useEffect(() => {
    let live = true
    const load = () => void storage.getPreference<Wish[]>(preference).then(items => {
      if (live) setState({storage, items: Array.isArray(items) ? items : []})
    }).catch(() => { if (live) setError('Storage is unavailable.') })
    load()
    window.addEventListener('focus', load)
    return () => { live = false; window.removeEventListener('focus', load) }
  }, [storage])
  async function save(edit: (items: Wish[]) => Wish[]) {
    setBusy(true); setError('')
    try {
      const updated = await storage.updatePreference<Wish[]>(preference, list => edit(Array.isArray(list) ? list : []))
      setState({storage, items: updated})
    }
    catch { setError('Quinio could not save the reading list. Try again.') }
    finally { setBusy(false) }
  }
  async function remove(item: Wish) {
    let index = -1
    await save(items => {
      index = items.findIndex(wish => normalizeIsbn(wish.isbn) === normalizeIsbn(item.isbn))
      return items.filter(wish => normalizeIsbn(wish.isbn) !== normalizeIsbn(item.isbn))
    })
    if (index >= 0) setRemoved({storage, item, index})
  }
  const isbn = normalizeIsbn(metadata?.isbn)
  const rows = items.map(item => {
    const match = books.find(book => normalizeIsbn(book.isbn) === item.isbn)
    return <li key={item.isbn}><a href={item.source} rel="noreferrer" target="_blank">{item.title}</a> · {item.author} · {item.isbn}
      {item.bookId && books.some(book => book.id === item.bookId) ? <button onClick={() => onOpenBook?.(item.bookId!)}>{t('Open book')}</button> :
        match && <button disabled={busy} onClick={() => void save(items => items.map(wish => normalizeIsbn(wish.isbn) === normalizeIsbn(item.isbn) ? {...wish, bookId: match.id} : wish))}>
          {t('Link imported edition')}</button>}
      <button disabled={busy} onClick={() => void remove(item)}>{t('Remove')}</button>
    </li>
  })
  if (removed?.storage === storage && !items.some(item => normalizeIsbn(item.isbn) === normalizeIsbn(removed.item.isbn))) {
    const {item, index} = removed
    // The button that removed the wish is gone: carry on from here.
    rows.splice(index, 0, <li key={'removed:' + item.isbn}><button autoFocus disabled={busy} onClick={() => void save(items =>
      items.some(wish => normalizeIsbn(wish.isbn) === normalizeIsbn(item.isbn)) ? items : insert(items, index, item))}>
      {t('home.undo')} · {item.title}</button></li>)
  }
  return <section>
    <h4>{t('Want to read')}</h4>
    <p>{t('Saved only in this library on this browser. These books do not count as owned or enter reader profiles.')}</p>
    {metadata && isbn && <button disabled={busy || state?.storage !== storage || items.some(item => item.isbn === isbn)} onClick={() => void save(items => items.some(item => normalizeIsbn(item.isbn) === isbn) ? items : [
      ...items, {isbn, title: metadata.title, author: metadata.author, source: `https://openlibrary.org/isbn/${isbn}`, savedAt: new Date().toISOString()},
    ])}>{t(items.some(item => item.isbn === isbn) ? 'Saved for later' : 'Save for later')}</button>}
    <ul>{rows}</ul>
    {error && <p role="alert">{t(error)}</p>}
  </section>
}
