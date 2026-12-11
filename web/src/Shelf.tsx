import { useEffect, useMemo, useRef, useState, type ReactNode } from 'react'
import { type Replica, type ReplicaSnapshot, type ShelfBook, type Progress } from './data'
import { ReadingLists, EditionComparison } from './ReadingLists'
import { Icon } from './icons'
import { foundCover, originLabel, withDetails } from './details'
export const authors = (book: ShelfBook) =>
  book.authors?.join(', ') || book.author || ''
export function findProgress(book: ShelfBook, rows: Progress[]) {
  return (
    rows.find((row) => row.document.content_hash === book.key) ??
    (!book.localOnly && book.metadata_id
      ? rows.find((row) => row.document.metadata_id === book.metadata_id)
      : undefined)
  )
}
/** Preserve first-match fallback for duplicate metadata identifiers. */
export function indexProgress(rows: Progress[]) {
  const byHash = new Map<string, Progress>()
  const byMetadata = new Map<string, Progress>()
  for (const row of rows) {
    const { content_hash: hash, metadata_id: id } = row.document
    if (hash && !byHash.has(hash)) byHash.set(hash, row)
    if (id && !byMetadata.has(id)) byMetadata.set(id, row)
  }
  return (book: ShelfBook) => byHash.get(book.key) ??
    (!book.localOnly && book.metadata_id ? byMetadata.get(book.metadata_id) : undefined)
}
// A book without artwork gets a steady colour of its own, so a shelf of them is not one block.
const tint = (title: string) =>
  `hsl(${[...title].reduce((sum, char) => sum + char.charCodeAt(0), 0) * 47 % 360} 24% 33%)`
/** Reads the found or drawn cover kept for a book. */
export type LoadCover = (key: string, shared?: string) => Promise<Blob | undefined>
export function Cover({ book, load }: { book: ShelfBook; load?: LoadCover }) {
  const [url, setUrl] = useState('')
  const found = load && foundCover(book)
  useEffect(() => {
    let source = '', live = true, loaded = false
    const show = (blob?: Blob) => {
      if (!live || !blob) return
      if (source) URL.revokeObjectURL(source)
      source = URL.createObjectURL(blob)
      setUrl(source)
    }
    setUrl('')
    const own = book.cover instanceof Blob ? book.cover : undefined
    // A cover the reader chose replaces the book's own; without its image the own one shows.
    const refresh = () => {
      if (!found || loaded) return
      load(book.key, book.sharedCover ?? undefined).then((blob) => {
        loaded = !!blob
        show(blob ?? own)
      }, () => show(own))
    }
    if (found) {
      refresh()
      window.addEventListener('online', refresh)
    } else show(own)
    return () => {
      live = false
      window.removeEventListener('online', refresh)
      if (source) URL.revokeObjectURL(source)
    }
  }, [book.cover, book.key, book.sharedCover, found, load])
  return (
    <span
      className={'cover' + (url ? ' with-image' : '')}
      style={url ? undefined : { background: tint(book.title) }}
    >
      {url ? <img src={url} alt="" /> : book.title}
    </span>
  )
}
/** A quiet sign that the shelf shows a drawn cover or a title that is not the book's own. */
function Marks({ book, t }: { book: ShelfBook; t: (s: string) => string }) {
  const label = [
    foundCover(book) && (book.sharedCover !== undefined ? book.sharedCover?.startsWith('/') : book.details?.answer?.cover.generated) && t('Generated cover'),
    originLabel(book, 'title', t),
  ].filter(Boolean).join(', ')
  return label && (
    <small className="origin">
      <span aria-hidden="true">✦</span>
      <span className="visually-hidden">{label}</span>
    </small>
  )
}
function Meter({ percent }: { percent: number }) {
  const label = Math.round(percent * 100) + '%'
  return (
    <span className="meter">
      <span>
        <i style={{ width: label }} />
      </span>
      <small>{label}</small>
    </span>
  )
}
export const shelfFilters = ['All books', 'Unread', 'In progress', 'Finished', 'Downloaded', 'Abandoned'] as const
export const shelfSortOrders = ['Recently read', 'Title', 'Author'] as const
type ShelfFilter = typeof shelfFilters[number]
type ShelfSortOrder = typeof shelfSortOrders[number]
type ShelfView = 'cover' | 'list'

type Props = {
  returnBook?: string
  replica?: Replica | null
  prepare?: (book: ShelfBook) => Promise<void>
  ready: boolean
  /** Books live only in this browser. */
  local?: boolean
  data: ReplicaSnapshot
  filter: ShelfFilter
  onFilterChange: (filter: ShelfFilter) => void
  sort: ShelfSortOrder
  onSortChange: (sort: ShelfSortOrder) => void
  view: ShelfView
  onViewChange: (view: ShelfView) => void
  loadCover?: LoadCover
  t: (s: string) => string
  choose: () => void
  details: (id: string) => void
  read: (id: string) => void
  /** The server converts PDFs: the add control takes them too. */
  pdf?: boolean
  /** PDF conversions under way, shown by the add control. */
  conversions?: ReactNode
}
export function Shelf({
  ready, local, data, returnBook, replica, prepare, filter, onFilterChange, sort, onSortChange, view, onViewChange,
  loadCover, t, choose, details, read, pdf, conversions,
}: Props) {
  const importLabel = t(pdf ? 'Import EPUB or PDF' : 'Import EPUB')
  const [search, setSearch] = useState('')
  const compact = view === 'list'
  const grid = useRef<HTMLDivElement>(null)
  const [windowStart, setWindowStart] = useState<{key?: string; all?: boolean}>({key: returnBook})
  const focusFirst = useRef(false)
  useEffect(() => {
    if (!focusFirst.current) return
    focusFirst.current = false
    grid.current?.querySelector<HTMLButtonElement>('.book-entry')?.focus()
  }, [windowStart])
  const rows = useMemo(
    () => {
      const lookup = indexProgress(data.progress)
      return data.books.map((book) => ({
        book: withDetails(book),
        // Labels compare the shown values with the book's own.
        own: book,
        p: lookup(book),
      }))
    },
    [data.books, data.progress],
  )
  const recent = rows
    .filter(({ p }) => p && !p.finished_at && !p.abandoned_at && p.percent > 0)
    .sort((a, b) =>
      b.p!.client_updated_at.localeCompare(a.p!.client_updated_at),
    )
    .slice(0, 3)
  const [collection, setCollection] = useState<string[]>()
  useEffect(() => setCollection(undefined), [replica])
  const members = useMemo(() => collection && new Set(collection), [collection])
  const conflicts = data.books.filter(book => book.editionConflict)
  const matches = rows
    .filter(({ book, p }) => {
      if (members && !members.has(book.key)) return false
      if (
        (filter === 'Unread' && (p?.finished_at || p?.abandoned_at || p?.percent)) ||
        (filter === 'Downloaded' && !book.hasDownload) ||
        (filter === 'Finished' && !p?.finished_at) ||
        (filter === 'Abandoned' && !p?.abandoned_at) ||
        (filter === 'In progress' &&
          (!p || p.finished_at || p.abandoned_at || !p.percent))
      )
        return false
      return [book.title, authors(book), book.series_name, book.isbn, book.language, ...(book.subjects ?? [])]
        .join(' ')
        .toLocaleLowerCase()
        .includes(search.toLocaleLowerCase())
    })
    .sort(
      (a, b) =>
        (sort === 'Author'
          ? authors(a.book).localeCompare(authors(b.book))
          : sort === 'Recently read'
            ? (b.p?.client_updated_at ?? '').localeCompare(
                a.p?.client_updated_at ?? '',
              )
            : 0) || a.book.title.localeCompare(b.book.title),
    )
  // Keep the entire match set available to search and bulk actions. For
  // large collections, mount covers and their listeners only for this page.
  const paged = matches.length > 1500 && !windowStart.all
  const pageSize = 250
  const anchor = paged && windowStart.key ? matches.findIndex(row => row.book.key === windowStart.key) : 0
  const start = Math.floor(Math.max(0, anchor) / pageSize) * pageSize
  const visible = paged ? matches.slice(start, start + pageSize) : matches
  function goTo(offset: number) {
    focusFirst.current = true
    setWindowStart({key: matches[offset].book.key})
  }
  const pager = paged && (
    <nav className="actions" aria-label={t('shelf.pages')}>
      <button disabled={!start} onClick={() => goTo(start - pageSize)}>{t('Previous page')}</button>
      <select aria-label={t('shelf.pages')} value={start} onChange={event => setWindowStart({key: matches[Number(event.target.value)].book.key})}>
        {Array.from({length: Math.ceil(matches.length / pageSize)}, (_, index) => {
          const offset = index * pageSize
          return <option key={offset} value={offset}>{offset + 1}–{Math.min(offset + pageSize, matches.length)} / {matches.length}</option>
        })}
      </select>
      <button disabled={start + pageSize >= matches.length} onClick={() => goTo(start + pageSize)}>{t('Next page')}</button>
      <button onClick={() => { focusFirst.current = true; setWindowStart({all: true}) }}>{t('Show all')}</button>
    </nav>
  )
  return (
    <>
      <div className="heading library-heading">
        <div>
          <h1>{t('Your library')}</h1>
          {rows.length > 0 && (
            <p className="muted">
              {t(rows.length === 1 ? '{count} book' : '{count} books').replace(
                '{count}',
                String(rows.length),
              )}
            </p>
          )}
        </div>
        {rows.length > 0 && (
          <button className="primary" disabled={!ready} onClick={choose}>
            <Icon name="upload" />
            {importLabel}
          </button>
        )}
      </div>
      {conversions}
      {replica && ready && rows.length > 0 && (
        <ReadingLists {...{ replica, prepare, t, details, read, matches, rows, filter, search, sort }}
          selected={collection} select={(items) => { setWindowStart({}); setCollection(items) }}
          restore={(value) => {
            setWindowStart({})
            setSearch(value.search)
            onFilterChange(value.filter)
            onSortChange(value.sort)
          }} />
      )}
      {conflicts.length > 0 && (
        <section className="notice" aria-label={t('Resolve edition conflicts')}>
          <strong>{t('Resolve edition conflicts')}</strong>
          <ul>
            {conflicts.map(book => (
              <li key={book.key}><EditionComparison {...{ book, data, t }} /></li>
            ))}
          </ul>
        </section>
      )}
      {recent.length > 0 && (
        <section aria-label={t('Continue reading')}>
          <h2 className="eyebrow">{t('Continue reading')}</h2>
          <div className="keep">
            {recent.map(({ book, p }) => (
              <button
                className="keep-card"
                key={book.key}
                onClick={() =>
                  book.hasDownload ? read(book.key) : details(book.key)
                }
              >
                <Cover book={book} load={loadCover} />
                <span>
                  <strong>{book.title}</strong>
                  <small>{authors(book)}</small>
                  <Meter percent={p!.percent} />
                </span>
              </button>
            ))}
          </div>
        </section>
      )}
      {!ready ? (
        <p aria-live="polite">{t('Opening library…')}</p>
      ) : !rows.length ? (
        <section className="empty">
          <span className="empty-icon">
            <Icon name="library" />
          </span>
          <h2>{t('Add your first book')}</h2>
          <p>{t(pdf ? 'Drop an EPUB or PDF here or choose a file.' : 'Drop an EPUB here or choose a file.')}</p>
          <button className="primary" onClick={choose}>
            <Icon name="upload" />
            {importLabel}
          </button>
          {local && <p className="hint">{t('Books you add stay in this browser.')}</p>}
        </section>
      ) : (
        <>
          <div className="tools shelf-tools">
            <label className="search">
              <Icon name="search" />
              <input
                type="search"
                aria-label={t('Search books')}
                placeholder={t('Search books')}
                value={search}
                onChange={(e) => { setWindowStart({}); setSearch(e.target.value) }}
              />
            </label>
            <select
              className="quiet"
              aria-label={t('Sort by')}
              value={sort}
              onChange={(e) => { setWindowStart({}); onSortChange(e.target.value as ShelfSortOrder) }}
            >
              {shelfSortOrders.map((s) => (
                <option key={s} value={s}>
                  {t(s)}
                </option>
              ))}
            </select>
            <div className="segmented" role="group" aria-label={t('View')}>
              <button
                aria-pressed={!compact}
                aria-label={t('Cover view')}
                title={t('Cover view')}
                onClick={() => onViewChange('cover')}
              >
                <Icon name="grid" />
              </button>
              <button
                aria-pressed={compact}
                aria-label={t('Compact list')}
                title={t('Compact list')}
                onClick={() => onViewChange('list')}
              >
                <Icon name="list" />
              </button>
            </div>
          </div>
          <div className="chips" role="group" aria-label={t('Show')}>
            {search.trim() && (filter !== 'All books' || collection) && (
              <button onClick={() => { setWindowStart({}); setCollection(undefined); onFilterChange('All books') }}>{t('shelf.all')}</button>
            )}
            {shelfFilters.map((s) => (
              <button key={s} className="chip" aria-pressed={filter === s} onClick={() => { setWindowStart({}); onFilterChange(s) }}>
                {t(s === 'Unread' ? 'shelf.unread' : s)}
              </button>
            ))}
          </div>
          {pager}
          <div ref={grid} className={'library-grid' + (compact ? ' compact' : '')}>
            {visible.map(({ book, own, p }) => (
              <button
                className="book-entry"
                data-book-key={book.key}
                key={book.key}
                onClick={() => details(book.key)}
              >
                <Cover book={book} load={loadCover} />
                <span className="who">
                  <strong>{book.title}</strong>
                  <small>{authors(book)}</small>
                  <Marks book={own} t={t} />
                </span>
                {p?.finished_at ? (
                  <small>{t('Finished')}</small>
                ) : (
                  !!p?.percent && <Meter percent={p.percent} />
                )}
              </button>
            ))}
          </div>
          {pager}
          {!matches.length && <p className="muted">{t('No matching books')}</p>}
        </>
      )}
    </>
  )
}
