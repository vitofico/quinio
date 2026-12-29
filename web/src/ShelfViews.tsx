import { useMemo, useState, type ReactNode } from 'react'
import type { ShelfBook, Progress, Highlight, Replica } from './data'
import { authors, Cover, type LoadCover, type shelfSortOrders } from './Shelf'
import { namedAuthors, type Facets } from './shelfSearch'
import { useTransfers } from './books/transfers'
import { usePlanStorage, membership } from './ReadingLists'
import { shelfLabel as l } from './shelfLabels'
import { collator } from './locales'
import { useModal } from './useModal'
import './shelfViews.css'

type T = (s: string) => string
type Row = { book: ShelfBook; own: ShelfBook; p: Progress | undefined }
export type Order = (typeof shelfSortOrders)[number]
export function orderName(s: Order, t: T) {
  return s === 'Imported' || s === 'Words' || s === 'Year' || s === 'Progress' || s === 'Rating' ? l(s) : t(s)
}
export function availability(b: ShelfBook, t: T) {
  return t(
    b.hasDownload ? 'Downloaded' : b.hosted_book_id ? 'shelf.server' : b.opds_href ? 'Catalog' : 'Needs file',
  )
}
export function year(book: ShelfBook) {
  return !book.details?.original ? book.details?.answer?.book.year : undefined
}

export function FacetPanel({
  rows,
  facets,
  change,
  grouped,
  t,
  group,
  clear,
  reverse,
  flip,
}: {
  rows: Row[]
  facets: Facets
  change: (f: Facets) => void
  grouped: boolean
  t: T
  group: (v: boolean) => void
  clear: () => void
  reverse: boolean
  flip: () => void
}) {
  const [opened, setOpen] = useState(false)
  const facet = (key: Exclude<keyof Facets, 'downloaded'>, label: string, options: string[]) => (
    <label>
      {label}
      <select
        value={facets[key] ?? ''}
        onChange={(e) => change({ ...facets, [key]: e.target.value || undefined })}
      >
        <option value="">{l('Any')}</option>
        {Array.from(new Set(options.concat(facets[key] ?? '').filter(Boolean)))
          .sort(collator().compare)
          .map((v) => (
            <option key={v}>{v}</option>
          ))}
      </select>
    </label>
  )
  return (
    <div className="facet-panel">
      <button className="chip" aria-expanded={opened} onClick={() => setOpen(!opened)}>
        {t('Filters')} {opened ? '−' : '+'}
      </button>
      {Object.values(facets).some(Boolean) && (
        <>
          <small>
            {[
              facets.author,
              facets.series,
              facets.language,
              facets.subject,
              facets.downloaded && t('Downloaded'),
            ]
              .filter(Boolean)
              .join(' · ')}
          </small>
          <button className="link" onClick={clear}>
            {l('Reset')}
          </button>
        </>
      )}
      {opened && (
        <div className="facet-options">
          {facet(
            'language',
            t('Language'),
            rows.map((r) => r.book.language ?? ''),
          )}
          {facet(
            'subject',
            l('Subject'),
            rows.flatMap((r) => r.book.subjects ?? []),
          )}
          {facet(
            'author',
            t('Author'),
            rows.flatMap((r) => namedAuthors(r.book)),
          )}
          {facet(
            'series',
            t('Series'),
            rows.map((r) => r.book.series_name ?? ''),
          )}
          <label>
            <input
              type="checkbox"
              checked={!!facets.downloaded}
              onChange={(e) => change({ ...facets, downloaded: e.target.checked || undefined })}
            />
            {t('Downloaded')}
          </label>
          <label>
            <input type="checkbox" checked={grouped} onChange={(e) => group(e.target.checked)} />
            {l('Group')}
          </label>
          <label>
            <input type="checkbox" checked={reverse} onChange={flip} />
            {l('Reverse')}
          </label>
        </div>
      )}
    </div>
  )
}

export function AuthorPanel({
  name,
  rows,
  highlights,
  t,
  details,
}: {
  name: string
  rows: Row[]
  highlights: Highlight[]
  t: T
  details: (key: string) => void
}) {
  const own = rows.filter((r) => namedAuthors(r.book).includes(name))
  const hashes = new Set(own.map((r) => r.book.key))
  const quotes = highlights.filter((h) => !h.deleted_at && hashes.has(h.document.content_hash))
  return (
    <section className="shelf-author">
      <h2>{name}</h2>
      <p>
        {t('All books')} · {own.length}　{t('Finished')} · {own.filter((r) => r.p?.finished_at).length}
      </p>
      {!!quotes.length && (
        <details>
          <summary>
            {t('Highlights')} · {quotes.length}
          </summary>
          {quotes
            .slice()
            .sort((a, b) => b.created_at - a.created_at)
            .slice(0, 5)
            .map((h) => (
              <blockquote key={h.id}>
                {h.text}
                <footer>
                  <button className="link" onClick={() => details(h.document.content_hash)}>
                    {h.book_title}
                  </button>
                </footer>
              </blockquote>
            ))}
        </details>
      )}
    </section>
  )
}

// Page by group, so even long series remain in order across page boundaries.
export function groupShelf(rows: Row[], grouped: boolean) {
  const members = new Map<string, Row[]>()
  const leaders = grouped
    ? rows.filter((row) => {
        const name = row.book.series_name
        if (!name) return true
        const list = members.get(name) ?? []
        list.push(row)
        members.set(name, list)
        return list.length === 1
      })
    : rows
  return { leaders, members }
}

export function SeriesStack({
  name,
  members,
  entry,
  load,
  t,
  returnBook,
}: {
  name: string
  members: Row[]
  entry: (r: Row) => ReactNode
  load?: LoadCover
  t: T
  returnBook?: string
}) {
  const [open, setOpen] = useState(!!returnBook && members.some((r) => r.book.key === returnBook))
  const sorted = members
    .slice()
    .sort((a, b) => (a.book.series_index ?? Infinity) - (b.book.series_index ?? Infinity))
  return (
    <details className="shelf-series" open={open} onToggle={(event) => setOpen(event.currentTarget.open)}>
      <summary>
        <span className="series-covers" aria-hidden="true">
          {sorted
            .slice(0, 3)
            .reverse()
            .map((r) => (
              <Cover key={r.book.key} book={r.book} load={load} />
            ))}
        </span>
        {name}
        <small>{t('{count} books').replace('{count}', String(members.length))}</small>
      </summary>
      {open && <div className="library-grid">{sorted.map(entry)}</div>}
    </details>
  )
}

export function BookTable({
  rows,
  ratings,
  t,
  sort,
  reverse,
  order,
  details,
  actions,
}: {
  rows: Row[]
  ratings?: ReadonlyMap<string, number>
  t: T
  sort: Order
  reverse: boolean
  order: (s: Order) => void
  details: (id: string) => void
  actions: (b: ShelfBook) => ReactNode
}) {
  const columns = ['Author', 'Year', 'Rating', 'Progress', 'Availability', 'Language', 'Imported', 'Words'] as const
  type Column = (typeof columns)[number] | 'Title'
  const [hidden, setHidden] = useState<Column[]>(() => {
    try {
      const saved: unknown = JSON.parse(localStorage.getItem('quinio-shelf-hidden-columns')!)
      if (Array.isArray(saved)) return columns.filter((k) => saved.includes(k))
    } catch {
      /* Start with the usual columns. */
    }
    return ['Language', 'Imported', 'Words']
  })
  function hide(next: Column[]) {
    setHidden(next)
    try {
      localStorage.setItem('quinio-shelf-hidden-columns', JSON.stringify(next))
    } catch {
      /* Keep the in-memory choice. */
    }
  }
  const language = document.documentElement.lang || 'en'
  const percent = useMemo(() => new Intl.NumberFormat(language, { style: 'percent' }), [language])
  const name = (key: Column) =>
    key === 'Language' ? t(key) : key === 'Availability' ? l(key) : orderName(key, t)
  function head(key: Column) {
    if (key === 'Availability' || key === 'Language') return <th key={key}>{name(key)}</th>
    return (
      <th
        key={key}
        aria-sort={
          sort !== key
            ? undefined
            : reverse !== ['Title', 'Author'].includes(key)
              ? 'ascending'
              : 'descending'
        }
      >
        <button className="link" onClick={() => order(key)}>
          {name(key)} {sort === key ? (reverse !== ['Title', 'Author'].includes(key) ? '↑' : '↓') : ''}
        </button>
      </th>
    )
  }
  const visible = columns.filter((k) => !hidden.includes(k))
  return (
    <div className="shelf-table">
      <details>
        <summary>{l('Columns')}</summary>
        {columns.map((k) => (
          <label key={k}>
            <input
              type="checkbox"
              checked={!hidden.includes(k)}
              onChange={(e) => hide(e.target.checked ? hidden.filter((x) => x !== k) : [...hidden, k])}
            />
            {name(k)}
          </label>
        ))}
      </details>
      <div tabIndex={0} role="region" aria-label={l('Table')}>
        <table>
          <thead>
            <tr>
              {head('Title')}
              {visible.map(head)}
              <th>{t('More actions')}</th>
            </tr>
          </thead>
          <tbody>
            {rows.map(({ book, p }) => {
              const values = {
                Author: authors(book),
                Year: year(book),
                Imported: book.importedAt && new Date(book.importedAt).toLocaleDateString(language),
                Words: book.wordCount?.toLocaleString(language),
                Rating: ratings?.get(book.key),
                Progress: p?.finished_at
                  ? t('Finished')
                  : p?.abandoned_at
                    ? t('Abandoned')
                    : p?.percent
                      ? percent.format(p.percent)
                      : <>
                          <span aria-hidden="true">—</span>
                          <span className="visually-hidden">{t('shelf.unread')}</span>
                        </>,
                Availability: availability(book, t),
                Language: book.language,
              }
              return (
                <tr key={book.key}>
                  <td>
                    <button className="book-entry" data-book-key={book.key} onClick={() => details(book.key)}>
                      {book.title}
                    </button>
                  </td>
                  {visible.map((k) => (
                    <td key={k}>{values[k] || '—'}</td>
                  ))}
                  <td>{actions(book)}</td>
                </tr>
              )
            })}
          </tbody>
        </table>
      </div>
    </div>
  )
}

export function QuickBook({
  book,
  replica,
  read,
  details,
  close,
  chooseAuthor,
  t,
  finish,
  download,
}: {
  book: ShelfBook
  replica: Replica
  read: (id: string) => void
  details: (id: string) => void
  close: () => void
  chooseAuthor: (name: string) => void
  t: T
  finish?: () => void
  download?: () => Promise<void>
}) {
  const dialog = useModal()
  const { stored, save, failed } = usePlanStorage(replica)
  const { items, run } = useTransfers(replica)
  const id = 'local:' + book.key
  const { busy, error } = items[id] ?? {}
  const plan = stored?.owner === replica ? stored.value : undefined
  const queued = plan?.queue.includes(book.key)
  return (
    <dialog className="shelf-quick" ref={dialog} onCancel={close} aria-labelledby="book-quick-title">
      <h2 id="book-quick-title">{book.title}</h2>
      {namedAuthors(book).map((a) => (
        <button
          key={a}
          className="link"
          onClick={() => {
            chooseAuthor(a)
            close()
          }}
        >
          {a}
        </button>
      ))}
      <div className="actions">
        {book.hasDownload ? (
          <button className="primary" onClick={() => read(book.key)}>
            {t('Read')}
          </button>
        ) : (
          download && (
            <button
              disabled={busy}
              onClick={() =>
                run(id, book.title, async () => {
                  await download()
                  return book.key
                })
              }
            >
              {t(busy ? 'Downloading…' : 'Download EPUB')}
            </button>
          )
        )}
        <button onClick={() => details(book.key)}>{t('Book details')}</button>
        {finish && (
          <button
            onClick={() => {
              finish()
              close()
            }}
          >
            {t('Mark finished')}
          </button>
        )}
        <button
          disabled={!plan || queued}
          onClick={() => save((old) => ({ ...old, queue: Array.from(new Set([...old.queue, book.key])) }))}
        >
          {queued ? l('InQueue') : t('shelf.enqueue')}
        </button>
      </div>
      {plan && plan.collections.length > 0 && (
        <fieldset>
          <legend>{t('shelf.collection')}</legend>
          {plan.collections.map((c) => (
            <button
              key={c.name}
              disabled={c.keys.includes(book.key)}
              onClick={() =>
                save((old) => ({
                  ...old,
                  collections: membership(old.collections, c.name, [book.key], true),
                }))
              }
            >
              {c.keys.includes(book.key) ? '✓' : '+'} {c.name}
            </button>
          ))}
        </fieldset>
      )}
      {failed && <p role="alert">{t('shelf.unavailable')}</p>}
      {error && <p role="alert">{t(error)} {t('shelf.check')}</p>}
      <button onClick={close}>{t('Close')}</button>
    </dialog>
  )
}
