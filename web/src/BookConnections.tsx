import { useMemo, useRef, useEffect } from 'react'
import { Cover, type LoadCover } from './Shelf'
import { withDetails } from './details'
import type { ShelfBook } from './data'
import { bookDetailLabels } from './bookDetailLabels'

const normalize = (value?: string | null) => value?.normalize('NFKC').trim().toLowerCase() || ''
const names = (book: ShelfBook) =>
  (book.authors?.length ? book.authors : [book.author]).map(normalize).filter(Boolean)

export function bookConnections(own: ShelfBook, books: ShelfBook[]) {
  const book = withDetails(own)
  const series = [book], editions = [book]
  const related: { book: ShelfBook; score: number; reason: string }[] = []
  const authors = new Set(names(book))
  const subjects = new Set(book.subjects?.map(normalize).filter(Boolean))
  const family = normalize(book.series_name)
  for (const other of books) {
    if (other.key === book.key) continue
    const candidate = withDetails(other)
    const author = names(candidate).find(name => authors.has(name))
    const sameIdentifier = (own.metadata_id && own.metadata_id === other.metadata_id) ||
      (own.isbn && own.isbn === other.isbn)
    if (sameIdentifier || (author && normalize(candidate.title) === normalize(book.title))) {
      editions.push(candidate)
    } else if (family && normalize(candidate.series_name) === family) {
      series.push(candidate)
    } else {
      const topics = candidate.subjects?.filter(topic => subjects.has(normalize(topic))) ?? []
      if (author || topics.length) related.push({
        book: candidate, score: (author ? 5 : 0) + topics.length,
        reason: author ? candidate.authors?.find(name => normalize(name) === author) ?? candidate.author ?? '' : topics[0],
      })
    }
  }
  series.sort((a,b) => (a.series_index ?? Infinity) - (b.series_index ?? Infinity))
  return {series, editions, related: related.sort((a,b) => b.score - a.score).slice(0, 6)}
}

export function BookConnections({ own, books, lang, open, load }: {
  own: ShelfBook; books: ShelfBook[]; lang: string; open: (key: string) => void; load?: LoadCover
}) {
  const label = bookDetailLabels(lang)
  const {series, editions, related} = useMemo(() => bookConnections(own, books), [own, books])
  const active = useRef<HTMLDivElement>(null)
  useEffect(() => {
    const current = active.current, strip = current?.parentElement
    if (strip && current) strip.scrollLeft = current.offsetLeft - (strip.clientWidth - current.offsetWidth) / 2
  }, [own.key, series.length])
  function card(book: ShelfBook, group: 'series' | 'editions' | 'related', reason?: string) {
    const current = book.key === own.key
    const info = <>
      <Cover book={book} load={load} />
      {group === 'series' && book.series_index != null && <small>№ {book.series_index.toLocaleString(lang)}</small>}
      <strong>{book.title}</strong>
      {reason && <small>{reason}</small>}
      {group === 'editions' && <>
        <small>{[book.language?.toUpperCase(), book.publisher].filter(Boolean).join(' · ')}</small>
        {book.isbn && <small>ISBN {book.isbn}</small>}
        <small>{label(book.hasDownload ? 'offline' : book.hosted_book_id ? 'server' : 'missing')}</small>
      </>}
    </>
    return current ? <div key={book.key} aria-current="true" ref={group === 'series' ? active : undefined}>{info}</div>
      : <button type="button" key={book.key} onClick={() => open(book.key)}>{info}</button>
  }
  return <>
    {editions.length > 1 && <section className="book-links">
      <h2>{label('editions')}</h2>
      <div className="book-strip">{editions.map(book => card(book, 'editions'))}</div>
    </section>}
    {series.length > 1 && <section className="book-links">
      <h2>{label('series')} · {withDetails(own).series_name}</h2>
      <div className="book-strip">{series.map(book => card(book, 'series'))}</div>
    </section>}
    {related.length > 0 && <section className="book-links">
      <h2>{label('related')}</h2>
      <div className="book-strip">{related.map(row => card(row.book, 'related', row.reason))}</div>
    </section>}
  </>
}
