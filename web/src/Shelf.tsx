import { lazy, Suspense, useEffect, useMemo, useRef, useState, type ReactNode } from 'react'
import { type Replica, type ReplicaSnapshot, type ShelfBook, type Progress } from './data'
import { shelfLabel as l } from './shelfLabels'
import { namedAuthors, shelfQuery, type Facets } from './shelfSearch'
import {
  AuthorPanel,
  BookTable,
  FacetPanel,
  groupShelf,
  SeriesStack,
  QuickBook,
  availability,
  year,
  orderName,
} from './ShelfViews'
import { isDeferred, isPaused } from './QueuePlanning'
import {
  ReadingLists,
  usePlanStorage,
  EditionComparison,
  type ShelfShortcut,
  type Search,
} from './ReadingLists'
import { Icon } from './icons'
import { foundCover, originLabel, withDetails } from './details'
import { collator } from './locales'
const Recap = lazy(() => import('./Recap').then((m) => ({ default: m.Recap })))
export const authors = (book: ShelfBook) => book.authors?.join(', ') || book.author || ''
export function findProgress(book: ShelfBook, rows: Progress[], isolated?: ReadonlySet<string>) {
  return (
    rows.find((row) => row.document.content_hash === book.key) ??
    (!book.localOnly && !book.editionConflict && book.metadata_id
      ? rows.find(
          (row) => row.document.metadata_id === book.metadata_id && !isolated?.has(row.document.content_hash),
        )
      : undefined)
  )
}
/** Preserve first-match fallback for duplicate metadata identifiers. */
export function indexProgress(rows: Progress[], isolated?: ReadonlySet<string>) {
  const byHash = new Map<string, Progress>()
  const byMetadata = new Map<string, Progress>()
  for (const row of rows) {
    const { content_hash: hash, metadata_id: id } = row.document
    if (hash && !byHash.has(hash)) byHash.set(hash, row)
    if (id && !isolated?.has(hash) && !byMetadata.has(id)) byMetadata.set(id, row)
  }
  return (book: ShelfBook) =>
    byHash.get(book.key) ??
    (!book.localOnly && !book.editionConflict && book.metadata_id
      ? byMetadata.get(book.metadata_id)
      : undefined)
}
// A book without artwork gets a steady colour of its own, so a shelf of them is not one block.
const tint = (title: string) =>
  `hsl(${([...title].reduce((sum, char) => sum + char.charCodeAt(0), 0) * 47) % 360} 24% 33%)`
/** Reads the found or drawn cover kept for a book. */
export type LoadCover = (key: string, shared?: string) => Promise<Blob | undefined>
export function Cover({ book, load }: { book: ShelfBook; load?: LoadCover }) {
  const [url, setUrl] = useState('')
  const found = load && foundCover(book)
  useEffect(() => {
    let source = '',
      live = true,
      loaded = false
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
      load(book.key, book.sharedCover ?? undefined).then(
        (blob) => {
          loaded = !!blob
          show(blob ?? own)
        },
        () => show(own),
      )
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
      {url ? (
        <img src={url} alt="" />
      ) : (
        <span className="shelf-fallback" aria-hidden="true">
          {book.subjects?.[0] && <small>{book.subjects[0]}</small>}
          <span>{book.title}</span>
          {authors(book) && <small>{authors(book)}</small>}
        </span>
      )}
    </span>
  )
}
/** A quiet sign that the shelf shows a drawn cover or a title that is not the book's own. */
function Marks({ book, t }: { book: ShelfBook; t: (s: string) => string }) {
  const label = [
    foundCover(book) &&
      (book.sharedCover !== undefined
        ? book.sharedCover?.startsWith('/')
        : book.details?.answer?.cover.generated) &&
      t('Generated cover'),
    originLabel(book, 'title', t),
  ]
    .filter(Boolean)
    .join(', ')
  return (
    label && (
      <small className="origin">
        <span aria-hidden="true">✦</span>
        <span className="visually-hidden">{label}</span>
      </small>
    )
  )
}
function Meter({ percent, format }: { percent: number; format: Intl.NumberFormat }) {
  const label = format.format(percent)
  return (
    <span className="meter">
      <span>
        <i style={{ width: Math.round(percent * 100) + '%' }} />
      </span>
      <small>{label}</small>
    </span>
  )
}
export const shelfFilters = [
  'All books',
  'Unread',
  'In progress',
  'Finished',
  'Downloaded',
  'Abandoned',
] as const
export const shelfSortOrders = ['Recently read', 'Title', 'Author', 'Year', 'Rating', 'Progress', 'Imported', 'Words'] as const
type ShelfFilter = (typeof shelfFilters)[number]
type ShelfSortOrder = (typeof shelfSortOrders)[number]
type ShelfView = 'cover' | 'list' | 'table'
type Collection = { name: string; keys: string[] }
const remembered = new WeakMap<
  Replica,
  { search: string; facets: Facets; collection?: Collection; grouped: boolean; reverse: boolean }
>()

type Props = {
  returnBook?: string
  shortcut?: ShelfShortcut
  clearShortcut?: () => void
  ratings?: ReadonlyMap<string, number>
  markFinished?: (book: ShelfBook) => void
  canPrepare?: (book: ShelfBook) => boolean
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
  shortcut,
  clearShortcut,
  ratings,
  markFinished,
  canPrepare,
  ready,
  local,
  data,
  returnBook,
  replica,
  prepare,
  filter,
  onFilterChange,
  sort,
  onSortChange,
  view,
  onViewChange,
  loadCover,
  t,
  choose,
  details,
  read,
  pdf,
  conversions,
}: Props) {
  const importLabel = t(pdf ? 'Import EPUB or PDF' : 'Import EPUB')
  const saved = replica ? remembered.get(replica) : undefined
  const [search, setSearch] = useState(saved?.search ?? '')
  const [facets, setFacets] = useState<Facets>(saved?.facets ?? {})
  const [grouped, setGrouped] = useState(saved?.grouped ?? false)
  const [reverse, setReverse] = useState(saved?.reverse ?? false)
  const [quick, setQuick] = useState<string>()
  const [density, setDensity] = useState<number | undefined>(() => {
    try {
      const size = Number(localStorage.getItem('quinio-shelf-width'))
      return size >= 6 && size <= 16 ? size : undefined
    } catch {
      return
    }
  })
  const [recapId, setRecap] = useState<string>()
  const compact = view === 'list'
  const grid = useRef<HTMLDivElement>(null)
  const [windowStart, setWindowStart] = useState<{ key?: string; all?: boolean }>({ key: returnBook })
  const focusFirst = useRef(false)
  useEffect(() => {
    if (!focusFirst.current) return
    focusFirst.current = false
    grid.current?.querySelector<HTMLElement>('.book-entry,.shelf-series summary')?.focus()
  }, [windowStart])
  const rows = useMemo(() => {
    const lookup = indexProgress(data.progress, data.isolatedEditions)
    return data.books.map((book) => ({
      book: withDetails(book),
      // Labels compare the shown values with the book's own.
      own: book,
      p: lookup(book),
    }))
  }, [data.books, data.progress, data.isolatedEditions])
  const language = document.documentElement.lang || 'en'
  const percentFormat = useMemo(() => new Intl.NumberFormat(language, { style: 'percent' }), [language])
  const { stored } = usePlanStorage(replica ?? undefined)
  const dates = stored && stored.owner === replica ? stored.value.dates : undefined
  const continuation = nextVolume(rows).filter((book) => !isDeferred(dates?.[book.key]))
  const recent = rows
    .filter(
      ({ book, p }) =>
        !isPaused(dates?.[book.key]) && p && !p.finished_at && !p.abandoned_at && p.percent > 0,
    )
    .sort((a, b) => b.p!.client_updated_at.localeCompare(a.p!.client_updated_at))
    .slice(0, 3)
  const [collection, setCollection] = useState<Collection | undefined>(saved?.collection)
  useEffect(() => {
    if (replica) remembered.set(replica, { search, facets, collection, grouped, reverse })
  }, [replica, search, facets, collection, grouped, reverse])
  function restore(value: Search) {
    setWindowStart({})
    setSearch(value.search)
    setFacets(value.facets ?? {})
    setReverse(!!value.reverse)
    onFilterChange(value.filter)
    onSortChange(value.sort)
  }
  useEffect(() => {
    if (!shortcut || shortcut.owner !== replica) return
    if ('keys' in shortcut.value) {
      setCollection(shortcut.value)
      restore({ search: '', filter: 'All books', sort })
    } else {
      setCollection(undefined)
      restore(shortcut.value)
    }
    clearShortcut?.()
  }, [shortcut, replica])
  const active = quick ? rows.find((row) => row.book.key === quick) : undefined
  const members = useMemo(() => collection && new Set(collection.keys), [collection])
  const conflicts = data.books.filter((book) => book.editionConflict)
  const matches = useMemo(() => {
    const query = shelfQuery(search)
    const byName = collator(language).compare
    return rows
      .filter(({ book, p }) => {
        if (
          (facets.downloaded && !book.hasDownload) ||
          (facets.language && book.language !== facets.language) ||
          (facets.subject && !book.subjects?.includes(facets.subject)) ||
          (facets.series && book.series_name !== facets.series) ||
          (facets.author && !namedAuthors(book).includes(facets.author))
        )
          return false
        if (members && !members.has(book.key)) return false
        if (
          (filter === 'Unread' && (p?.finished_at || p?.abandoned_at || p?.percent)) ||
          (filter === 'Downloaded' && !book.hasDownload) ||
          (filter === 'Finished' && !p?.finished_at) ||
          (filter === 'Abandoned' && !p?.abandoned_at) ||
          (filter === 'In progress' && (!p || p.finished_at || p.abandoned_at || !p.percent))
        )
          return false
        return query(book)
      })
      .sort((a, b) => {
        let difference = 0
        switch (sort) {
          case 'Author':
            difference = byName(authors(a.book), authors(b.book))
            break
          case 'Recently read':
            difference = (b.p?.client_updated_at ?? '').localeCompare(a.p?.client_updated_at ?? '')
            break
          case 'Imported':
          case 'Words': {
            const field = sort === 'Imported' ? 'importedAt' : 'wordCount'
            const left = a.book[field], right = b.book[field]
            if ((left == null) !== (right == null)) return left == null ? 1 : -1
            difference = (right ?? 0) - (left ?? 0)
            break
          }
          case 'Rating':
            difference = (ratings?.get(b.book.key) ?? 0) - (ratings?.get(a.book.key) ?? 0)
            break
          case 'Year':
            difference = (year(b.book) ?? 0) - (year(a.book) ?? 0)
            break
          case 'Progress':
            difference =
              (b.p?.finished_at ? 1 : (b.p?.percent ?? 0)) - (a.p?.finished_at ? 1 : (a.p?.percent ?? 0))
            break
        }
        return (reverse ? -1 : 1) * (difference || byName(a.book.title, b.book.title))
      })
  }, [rows, search, facets, members, filter, sort, reverse, ratings, language])
  const filtered =
    !!search.trim() || filter !== 'All books' || !!collection || Object.values(facets).some(Boolean)
  // Keep the entire match set available to search and bulk actions. For
  // large collections, mount covers and their listeners only for this page.
  const inSeries = grouped && view !== 'table'
  const { leaders, members: series } = useMemo(() => groupShelf(matches, inSeries), [matches, inSeries])
  const paged = leaders.length > 1500 && !windowStart.all
  const pageSize = 250
  const anchor =
    paged && windowStart.key
      ? leaders.findIndex(
          (row) =>
            row.book.key === windowStart.key ||
            (row.book.series_name &&
              series.get(row.book.series_name)?.some((item) => item.book.key === windowStart.key)),
        )
      : 0
  const start = Math.floor(Math.max(0, anchor) / pageSize) * pageSize
  const visible = paged ? leaders.slice(start, start + pageSize) : leaders
  function goTo(offset: number) {
    focusFirst.current = true
    setWindowStart({ key: leaders[offset].book.key })
  }
  const actions = (book: ShelfBook) =>
    replica && (
      <button
        className="shelf-action"
        aria-label={t('More actions') + ' · ' + book.title}
        title={book.title}
        onClick={() => setQuick(book.key)}
      >
        •••
      </button>
    )
  const entry = ({ book, own, p }: (typeof rows)[number]) => (
    <div className="shelf-item" key={book.key}>
      <button className="book-entry" data-book-key={book.key} onClick={() => details(book.key)}>
        <Cover book={book} load={loadCover} />
        <span className="who">
          <strong>
            {grouped && book.series_index != null ? book.series_index + ' · ' : ''}
            {book.title}
          </strong>
          <small>{authors(book)}</small>
          <Marks book={own} t={t} />
          <small>
            {availability(book, t)}
            {isPaused(dates?.[book.key]) && ' · ' + l('Hold')}
          </small>
        </span>
        {p?.finished_at ? (
          <small>{t('Finished')}</small>
        ) : p?.abandoned_at ? (
          <small>{t('Abandoned')}</small>
        ) : (
          !!p?.percent && <Meter format={percentFormat} percent={p.percent} />
        )}
      </button>
      {actions(book)}
    </div>
  )
  const pager = paged && (
    <nav className="actions" aria-label={t('shelf.pages')}>
      <button disabled={!start} onClick={() => goTo(start - pageSize)}>
        {t('Previous page')}
      </button>
      <select
        aria-label={t('shelf.pages')}
        value={start}
        onChange={(event) => setWindowStart({ key: leaders[Number(event.target.value)].book.key })}
      >
        {Array.from({ length: Math.ceil(leaders.length / pageSize) }, (_, index) => {
          const offset = index * pageSize
          return (
            <option key={offset} value={offset}>
              {offset + 1}–{Math.min(offset + pageSize, leaders.length)} / {leaders.length}
            </option>
          )
        })}
      </select>
      <button disabled={start + pageSize >= leaders.length} onClick={() => goTo(start + pageSize)}>
        {t('Next page')}
      </button>
      <button
        onClick={() => {
          focusFirst.current = true
          setWindowStart({ all: true })
        }}
      >
        {t('Show all')}
      </button>
    </nav>
  )
  return (
    <>
      <div className="heading library-heading">
        <div>
          <h1>{t('Your library')}</h1>
          <a className="notebook-link" href="#/highlights">
            <Icon name="highlights" />
            {t('Notebook')}
          </a>
          {rows.length > 0 && (
            <p className="muted" aria-live="polite">
              {t(filtered ? 'shelf.shown' : rows.length === 1 ? '{count} book' : '{count} books')
                .replace('{shown}', String(matches.length))
                .replace('{count}', String(rows.length))}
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
        <ReadingLists
          {...{ replica, prepare, canPrepare, t, details, read, matches, rows, filter, search, sort }}
          selected={collection}
          select={(items) => {
            setWindowStart({})
            setCollection(items)
          }}
          restore={restore}
          facets={facets}
          reverse={reverse}
        />
      )}
      {active && replica && (
        <QuickBook
          book={active.book}
          {...{ replica, read, details, t }}
          close={() => setQuick(undefined)}
          chooseAuthor={(author) => {
            setCollection(undefined)
            restore({ filter: 'All books', search: '', sort, facets: { author } })
          }}
          finish={
            !active.p?.finished_at && !active.p?.abandoned_at && markFinished
              ? () => markFinished(active.own)
              : undefined
          }
          download={prepare && canPrepare?.(active.own) ? () => prepare(active.own) : undefined}
        />
      )}
      {conflicts.length > 0 && (
        <section className="notice" aria-label={t('Resolve edition conflicts')}>
          <strong>{t('Resolve edition conflicts')}</strong>
          <ul>
            {conflicts.map((book) => (
              <li key={book.key}>
                <EditionComparison {...{ book, data, t }} />
              </li>
            ))}
          </ul>
        </section>
      )}
      {continuation.length > 0 && (
        <section>
          <h2 className="eyebrow">{t('Next in series')}</h2>
          {continuation.map((book) => (
            <button key={book.key} onClick={() => details(book.key)}>
              {book.series_name} · {book.series_index} · {book.title} ·{' '}
              {book.language || book.key.slice(0, 6)}
            </button>
          ))}
        </section>
      )}
      {recent.length > 0 && (
        <section aria-label={t('Continue reading')}>
          <h2 className="eyebrow">{t('Continue reading')}</h2>
          <div className="keep">
            {recent.map(({ book, p }) => (
              <div key={book.key}>
                <button
                  className="keep-card"
                  onClick={() => (book.hasDownload ? read(book.key) : details(book.key))}
                >
                  <Cover book={book} load={loadCover} />
                  <span>
                    <strong>{book.title}</strong>
                    <small>{authors(book)}</small>
                    <Meter format={percentFormat} percent={p!.percent} />
                    {!book.hasDownload && (
                      <small>
                        {t('Needs file')} · {t('Open your copy')}
                      </small>
                    )}
                  </span>
                </button>
                {replica && book.hasDownload && p?.document.content_hash === book.key && (
                  <>
                    <button
                      className="link"
                      aria-expanded={recapId === book.key}
                      onClick={() => setRecap(recapId === book.key ? undefined : book.key)}
                    >
                      {t('Where I left off')} · {book.title}
                    </button>
                    {recapId === book.key && (
                      <Suspense fallback={null}>
                        <Recap
                          storage={replica}
                          locator={p.locator}
                          bookId={book.key}
                          highlights={data.highlights}
                          t={t}
                        />
                      </Suspense>
                    )}
                  </>
                )}
              </div>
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
          <p>
            {t(pdf ? 'Drop an EPUB or PDF here or choose a file.' : 'Drop an EPUB here or choose a file.')}
          </p>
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
                onChange={(e) => {
                  setWindowStart({})
                  setSearch(e.target.value)
                }}
              />
            </label>
            <select
              className="quiet"
              aria-label={t('Sort by')}
              value={sort}
              onChange={(e) => {
                setWindowStart({})
                setReverse(false)
                onSortChange(e.target.value as ShelfSortOrder)
              }}
            >
              {shelfSortOrders.map((s) => (
                <option key={s} value={s}>
                  {orderName(s, t)}
                </option>
              ))}
            </select>
            <div className="segmented" role="group" aria-label={t('View')}>
              <button
                aria-pressed={view === 'cover'}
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
              <button
                aria-pressed={view === 'table'}
                aria-label={l('Table')}
                title={l('Table')}
                onClick={() => {
                  setGrouped(false)
                  onViewChange('table')
                }}
              >
                ▦
              </button>
            </div>
            {view === 'cover' && (
              <label className="shelf-density">
                {l('Size')}
                <input
                  type="range"
                  min="6"
                  max="16"
                  step=".25"
                  value={density ?? 9}
                  onChange={(event) => {
                    setDensity(+event.target.value)
                    try {
                      localStorage.setItem('quinio-shelf-width', event.target.value)
                    } catch {
                      /* Keep the in-memory choice. */
                    }
                  }}
                />
              </label>
            )}
          </div>
          <div className="chips" role="group" aria-label={t('Show')}>
            {search.trim() && (filter !== 'All books' || collection) && (
              <button
                onClick={() => {
                  setWindowStart({})
                  setCollection(undefined)
                  setFacets({})
                  onFilterChange('All books')
                }}
              >
                {t('shelf.all')}
              </button>
            )}
            {shelfFilters.map((s) => (
              <button
                key={s}
                className="chip"
                aria-pressed={filter === s}
                onClick={() => {
                  setWindowStart({})
                  onFilterChange(s)
                }}
              >
                {t(s === 'Unread' ? 'shelf.unread' : s)}
              </button>
            ))}
          </div>
          <FacetPanel
            {...{ rows, facets, grouped, reverse, t }}
            group={(v) => {
              setGrouped(v)
              if (v && view === 'table') onViewChange('cover')
            }}
            change={(v) => {
              setWindowStart({})
              setFacets(v)
            }}
            clear={() => {
              setWindowStart({})
              setFacets({})
              onFilterChange('All books')
            }}
            flip={() => {
              setReverse(!reverse)
              setWindowStart({})
            }}
          />
          {facets.author && (
            <AuthorPanel
              name={facets.author}
              rows={rows}
              highlights={data.highlights}
              t={t}
              details={details}
            />
          )}
          {pager}
          <div
            ref={grid}
            data-density={view === 'cover' ? density : undefined}
            style={density ? ({ '--book-width': density + 'rem' } as React.CSSProperties) : undefined}
            className={'library-grid' + (compact ? ' compact' : '')}
          >
            {view === 'table' ? (
              <BookTable
                {...{ rows: visible, ratings, t, sort, reverse, details, actions }}
                order={(v) => {
                  setWindowStart({})
                  setReverse(v === sort ? !reverse : false)
                  onSortChange(v)
                }}
              />
            ) : (
              visible.map((row) => {
                const name = row.book.series_name
                const volumes = name && series.get(name)
                return name && volumes && volumes.length > 1 ? (
                  <SeriesStack
                    key={'series:' + name}
                    name={name}
                    members={volumes}
                    entry={entry}
                    load={loadCover}
                    t={t}
                    returnBook={returnBook}
                  />
                ) : (
                  entry(row)
                )
              })
            )}
          </div>
          {pager}
          {!matches.length && (
            <>
              <p className="muted">{t('No matching books')}</p>
              {filtered && (
                <button
                  onClick={() => {
                    // This button goes away with the filters: carry on from the first book.
                    focusFirst.current = true
                    setCollection(undefined)
                    restore({ search: '', filter: 'All books', sort, reverse })
                  }}
                >
                  {t('shelf.clearFilters')}
                </button>
              )}
            </>
          )}
        </>
      )}
    </>
  )
}

export function nextVolume(rows: { book: ShelfBook; p?: Progress }[]) {
  const last = rows.reduce<(typeof rows)[number] | undefined>(
    (latest, row) =>
      row.p?.finished_at &&
      row.book.series_name?.trim() &&
      row.book.series_index != null &&
      row.p.finished_at > (latest?.p?.finished_at ?? '')
        ? row
        : latest,
    undefined,
  )
  if (!last) return []
  let index = Infinity
  const result: ShelfBook[] = []
  for (const { book, p } of rows) {
    const n = book.series_index
    if (
      book.series_name !== last.book.series_name ||
      n == null ||
      n <= last.book.series_index! ||
      n > index ||
      p?.finished_at ||
      p?.abandoned_at
    )
      continue
    if (n < index) result.length = 0
    index = n
    result.push(book)
  }
  return result
}
