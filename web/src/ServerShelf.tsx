import { useState } from 'react'
import type { ShelfBook } from './data'
import { authors, Cover, type LoadCover } from './Shelf'
import { Icon } from './icons'

type Props = {
  books: ShelfBook[]
  t: (key: string) => string
  load: LoadCover
  read: (key: string) => void
  details: (key: string) => void
  download: (book: ShelfBook) => Promise<unknown>
  sync: () => Promise<unknown>
  busy: boolean
}

export default function ServerShelf({books, t, load, read, details, download, sync, busy}: Props) {
  const [limit, setLimit] = useState(48)
  const [query, setQuery] = useState('')
  const term = query.trim().toLocaleLowerCase()
  const matches = books.filter(b => [b.title, authors(b)].join(' ').toLocaleLowerCase().includes(term))
  return <>
    <div className="heading">
      <h1>{t('Books on your server')}</h1>
      <button disabled={busy} onClick={() => void sync()}>{t('Sync now')}</button>
    </div>
    {books.length > 0 ? <label className="search">
      <Icon name="search" />
      <input type="search" aria-label={t('Search books')} placeholder={t('Search books')}
        value={query} onChange={event => { setQuery(event.target.value); setLimit(48) }} />
    </label> : <p>{t('No books on your server yet.')}</p>}
    {term && !matches.length && <p role="status">{t('No matches')}</p>}
    <ul className="server-shelf">
      {matches.slice(0, limit).map(book => <li key={book.key}>
        <button className="server-book" onClick={() => details(book.key)}>
          <Cover book={book} load={load} />
          <span><strong>{book.title}</strong><small>{authors(book)}</small>
            {book.hasDownload && <small>{t('Available offline')}</small>}
          </span>
        </button>
        {book.hasDownload
          ? <button onClick={() => read(book.key)}>{t('Read')}</button>
          : <button disabled={busy} onClick={() => void download(book)}>{t('Download from your library')}</button>}
      </li>)}
    </ul>
    {matches.length > limit && <button onClick={() => setLimit(limit + 48)}>{t('Show more')}</button>}
  </>
}
