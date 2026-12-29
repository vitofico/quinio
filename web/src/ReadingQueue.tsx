import { useRef, useEffect, useMemo, useState, type ReactNode } from 'react'
import { fold } from './locales'
import { Calendar, Picker, usePace, PlanDate, OfflineSize, isPaused } from './QueuePlanning'
import { shelfLabel as l } from './shelfLabels'
import { insert, move, PortableLists, useReadingPlan, type CatalogPick, type Lists } from './ReadingLists'
import { authors, Cover, indexProgress, type LoadCover } from './Shelf'
import { withDetails } from './details'
import type { Progress, ReadingSession, Replica, ShelfBook } from './data'
import { normalizeIsbn } from './discovery/books'
import { mergeReadingActivity } from './discovery/useReadingActivitySync'
import { tasteLabels } from './discovery/tasteLabels'
import { queueLabels } from './queueLabels'
import { useTransfers } from './books/transfers'
import { QueueStores } from './QueueStores'
import './readingQueue.css'

type Props = {
  cutoff?: number
  /** Reading done on the account's other devices. */
  remote?: ReadingSession[]
  replica: Replica
  books: ShelfBook[]
  progress: Progress[]
  isolatedEditions?: ReadonlySet<string>
  suggestions: readonly string[]
  hosted?: boolean
  onReopen?: (entry: CatalogPick) => void
  read: (key: string) => void
  details: (key: string) => void
  prepare?: (book: ShelfBook) => Promise<void>
  loadCover?: LoadCover
  choose?: (key?: string) => void
  /** The server turns PDFs into EPUBs, so the picker takes both. */
  pdf?: boolean
  canPrepare?: (book: ShelfBook) => boolean
  conversions?: ReactNode
  t: (key: string) => string
  lang: string
}

type Wish = { isbn: string; title: string; author?: string | null; bookId?: string }

// ISBN wishes stay separate from the exact editions used for queue exports.
function useWishes(replica: Replica) {
  const [state, setState] = useState<{ replica: Replica; items: Wish[]; failed?: boolean }>()
  useEffect(() => {
    let live = true
    const load = () =>
      void replica.getPreference<Wish[]>('want-to-read').then(
        (items) => {
          if (live) setState({ replica, items: Array.isArray(items) ? items : [] })
        },
        () => {
          if (live) setState({ replica, items: [], failed: true })
        },
      )
    load()
    window.addEventListener('focus', load)
    return () => {
      live = false
      window.removeEventListener('focus', load)
    }
  }, [replica])
  return state?.replica === replica ? state : undefined
}

function BookLine({
  book,
  details,
  loadCover,
  children,
}: Pick<Props, 'details' | 'loadCover'> & {
  book: ShelfBook
  children?: ReactNode
}) {
  return (
    <button className="queue-book" onClick={() => details(book.key)}>
      <span aria-hidden="true">
        <Cover book={book} load={loadCover} />
      </span>
      <span>
        <strong>{book.title}</strong>
        <small>{authors(book)}</small>
        {children}
      </span>
    </button>
  )
}

function QueueDownload({
  replica,
  book,
  prepare,
  checking,
  t,
}: {
  replica: Replica
  book: ShelfBook
  prepare: NonNullable<Props['prepare']>
  checking: boolean
  t: Props['t']
}) {
  const { items, run } = useTransfers(replica)
  const id = 'local:' + book.key
  const { busy, error: failed } = items[id] ?? {}
  const download = () =>
    run(id, book.title, async () => {
      await prepare(book)
      return book.key
    })
  return (
    <div>
      <button disabled={busy || checking} onClick={download}>
        {t(busy ? 'Downloading…' : 'Download EPUB')}
      </button>
      {failed && <p role="alert">{t(failed)} {t('shelf.check')}</p>}
    </div>
  )
}

const pageSize = 12
const queuePageSize = 30

export function ReadingQueue({
  cutoff,
  remote,
  replica,
  books,
  progress,
  isolatedEditions,
  suggestions,
  read,
  details,
  t,
  lang,
  prepare,
  canPrepare,
  loadCover,
  choose,
  pdf,
  conversions,
  hosted,
  onReopen,
}: Props) {
  const label = queueLabels(lang)
  const { sessions: local, estimate } = usePace(replica, cutoff)
  const sessions = useMemo(() => mergeReadingActivity(local, remote ?? [], cutoff ?? 0), [local, remote, cutoff])
  // The last book taken off the queue, where it stood and how to put it back.
  const [removed, setRemoved] = useState<{ id: string; title: string; at: number; restore: (lists: Lists) => Lists }>()
  const [planner, setPlanner] = useState<'pick' | 'calendar' | 'lists'>()
  const dragged = useRef<string | undefined>(undefined)
  const [query, setQuery] = useState('')
  const [requestedPage, setPage] = useState(0)
  const [limit, setLimit] = useState(pageSize)
  const [browsing, setBrowsing] = useState(false)
  const rows = useMemo(() => {
    const lookup = indexProgress(progress, isolatedEditions)
    return books.map((book) => ({ book: withDetails(book), p: lookup(book) }))
  }, [books, progress, isolatedEditions])
  const { stored, byKey, save, failed, checking, checkOffline, status, remaining, stop } = useReadingPlan(
    replica,
    rows,
    t,
    prepare,
    canPrepare,
  )
  const wishes = useWishes(replica)
  const editions = useMemo(() => {
    const index = new Map<string, ShelfBook>()
    if (wishes?.items.length)
      for (const { book } of rows) {
        const isbn = normalizeIsbn(book.isbn)
        if (isbn && !index.has(isbn)) index.set(isbn, book)
      }
    return index
  }, [wishes, rows])
  if (stored?.owner !== replica)
    return (
      <>
        {conversions}
        {failed && <p role="alert">{t('shelf.unavailable')}</p>}
      </>
    )
  const { queue, collections, catalog = [], dates } = stored.value
  const total = queue.length + catalog.length
  const pages = Math.ceil(total / queuePageSize)
  const page = Math.max(0, Math.min(requestedPage, pages - 1))
  const start = page * queuePageSize
  const end = start + queuePageSize
  const localStart = Math.max(0, start - catalog.length)
  const queued = new Set(queue)
  const add = (key: string) =>
    save((old) => (old.queue.includes(key) ? old : { ...old, queue: [...old.queue, key] }))
  const suggested = suggestions.filter((key) => !queued.has(key) && byKey.has(key)).slice(0, 5)
  const terms = fold(query).trim().split(/\s+/)
  const matches = browsing
    ? rows.filter(({ book }) => {
        if (queued.has(book.key)) return false
        if (!terms[0]) return true
        const text = fold(book.title + ' ' + authors(book))
        return terms.every((term) => text.includes(term))
      })
    : []
  const removePick = async (pick: CatalogPick, at: number) => {
    let restore: ((lists: Lists) => Lists) | undefined
    await save((old) => {
      const index = old.catalog?.findIndex((item) => item.id === pick.id) ?? -1
      if (index < 0) return old
      restore = (now) =>
        now.catalog?.some((item) => item.id === pick.id)
          ? now
          : { ...now, catalog: insert(now.catalog ?? [], index, pick) }
      return { ...old, catalog: old.catalog?.filter((item) => item.id !== pick.id) }
    })
    if (restore) setRemoved({ id: 'catalog:' + pick.id, title: pick.title, at, restore })
  }
  const removeEdition = async (key: string, title: string, at: number) => {
    let restore: ((lists: Lists) => Lists) | undefined
    await save((old) => {
      const index = old.queue.indexOf(key)
      if (index < 0) return old
      const { [key]: date, ...dates } = old.dates ?? {}
      restore = (now) =>
        now.queue.includes(key)
          ? now
          : {
              ...now,
              queue: insert(now.queue, index, key),
              ...(date ? { dates: { ...now.dates, [key]: date } } : {}),
            }
      return { ...old, queue: old.queue.filter((k) => k !== key), ...(old.dates ? { dates } : {}) }
    })
    if (restore) setRemoved({ id: key, title, at, restore })
  }
  const candidate = (book: ShelfBook) => (
    <li key={book.key}>
      <BookLine {...{ book, details, loadCover }} />
      <button aria-label={t('shelf.enqueue') + ' · ' + book.title} onClick={() => add(book.key)}>
        {t('Add')}
      </button>
    </li>
  )
  const entries = [
    ...catalog.slice(start, end).map((pick, offsetInPage) => (
      <li key={'catalog:' + pick.id}>
        <div className="queue-row">
          <span>
            <strong>{pick.title}</strong>
            <small>{pick.author}</small>
          </span>
          {onReopen && (
            <button className="primary" onClick={() => onReopen(pick)}>
              {label('reopen')}
            </button>
          )}
        </div>
        <details>
          <summary aria-label={t('More actions') + ' · ' + pick.title}>{t('More actions')}</summary>
          <button onClick={() => removePick(pick, start + offsetInPage)}>{t('Remove')}</button>
          <QueueStores lang={lang} initial={pick.title + ' ' + pick.author} />
        </details>
      </li>
    )),
    ...queue.slice(localStart, Math.max(0, end - catalog.length)).map((key, offsetInPage) => {
      const index = localStart + offsetInPage
      const row = byKey.get(key)
      const downloadable =
        row &&
        prepare &&
        (canPrepare ? canPrepare(row.book) : row.book.opds_href || (hosted && row.book.hosted_book_id))
      const title = row?.book.title ?? t('shelf.missing') + ' · ' + key.slice(0, 8)
      const date = dates?.[key]
      const minutes =
        row && !row.p?.finished_at && !row.p?.abandoned_at ? estimate(key, row.p, row.book.wordCount) : undefined
      return (
        <li
          key={key}
          onDragOver={(e) => {
            if (dragged.current) e.preventDefault()
          }}
          onDrop={(e) => {
            const from = dragged.current
            if (!from || from === key) return
            e.preventDefault()
            dragged.current = undefined
            void save((old) => ({
              ...old,
              queue: move(old.queue, from, old.queue.indexOf(key) - old.queue.indexOf(from)),
            }))
          }}
        >
          <div className="queue-row">
            {queue.length > 1 && (
              <span
                className="queue-drag"
                draggable
                title={l('Drag')}
                aria-hidden="true"
                onDragStart={(e) => {
                  dragged.current = key
                  e.dataTransfer.setData('text/plain', '')
                  e.dataTransfer.effectAllowed = 'move'
                }}
                onDragEnd={() => {
                  dragged.current = undefined
                }}
              >
                ⠿
              </span>
            )}
            {row ? (
              <BookLine book={row.book} details={details} loadCover={loadCover}>
                <small className="queue-status">
                  {row.p?.finished_at
                    ? t('Finished')
                    : row.p?.abandoned_at
                      ? t('Abandoned')
                      : row.book.hasDownload
                        ? label('ready')
                        : t('Needs file')}
                </small>
                {minutes && (
                  <small>
                    {l('Estimate')} · ≈ {minutes} min
                  </small>
                )}
                {date && (
                  <small>
                    {date.paused ? l(isPaused(date) ? 'Pause' : 'Due') : l('Schedule')} ·{' '}
                    {new Date(date.day + 'T12:00:00').toLocaleDateString(lang)}
                  </small>
                )}
              </BookLine>
            ) : (
              <strong>{title}</strong>
            )}
            {row?.book.hasDownload ? (
              <button className="primary" onClick={() => read(key)}>
                {t('Read')}
              </button>
            ) : downloadable && row && prepare ? (
              <QueueDownload
                replica={replica}
                book={row.book}
                prepare={prepare}
                checking={checking}
                t={t}
              />
            ) : row ? (
              <div className="actions">
                <button onClick={() => details(key)}>{t('Open in library')}</button>
                {choose && <button onClick={() => choose(key)}>{t('Open your copy')}</button>}
              </div>
            ) : (
              choose && <button onClick={() => choose()}>{t(pdf ? 'Import EPUB or PDF' : 'Import EPUB')}</button>
            )}
          </div>
          <details>
            <summary aria-label={t('More actions') + ' · ' + title}>{t('More actions')}</summary>
            <div className="actions">
              {downloadable && choose && !row?.book.hasDownload && (
                <button onClick={() => choose(key)}>{t('Open your copy')}</button>
              )}
              {index > 0 && (
                <button
                  onClick={() => {
                    setPage(Math.floor(catalog.length / queuePageSize))
                    void save((old) => ({ ...old, queue: move(old.queue, key, -old.queue.indexOf(key)) }))
                  }}
                >
                  {label('first')}
                </button>
              )}
              {[-1, 1].map((offset) => (
                <button
                  key={offset}
                  disabled={!queue[index + offset]}
                  onClick={() => save((old) => ({ ...old, queue: move(old.queue, key, offset) }))}
                >
                  {t(offset < 0 ? 'shelf.moveUp' : 'shelf.moveDown')}
                </button>
              ))}
              <button onClick={() => removeEdition(key, title, catalog.length + index)}>{t('Remove')}</button>
            </div>
            {row && (
              <PlanDate key={JSON.stringify(date)} initial={date} bookKey={key} save={save} t={t} />
            )}
            {row && !row.book.hasDownload && (
              <QueueStores
                lang={lang}
                initial={title + ' ' + authors(row.book)}
                bookLanguage={row.book.language}
              />
            )}
          </details>
        </li>
      )
    }),
  ]
  if (removed && !failed && removed.restore(stored.value) !== stored.value)
    entries.splice(
      Math.max(0, removed.at - start),
      0,
      <li key={'removed:' + removed.id}>
        <button
          // The button that removed the book is gone: carry on from here.
          autoFocus
          onClick={() => void save(removed.restore).then(() => setRemoved(undefined))}
        >
          {t('home.undo')} · {removed.title}
        </button>
      </li>,
    )
  return (
    <section className="reading-queue" aria-label={label('title')}>
      <div className="queue-heading">
        <h1>
          {label('title')} <small>({total})</small>
        </h1>
        <details className="queue-options" onToggle={(event) => setBrowsing(event.currentTarget.open)}>
          <summary>{label('options')}</summary>
          <div className="queue-controls">
            <label>
              {label('search')}
              <input
                type="search"
                value={query}
                onChange={(event) => {
                  setQuery(event.target.value)
                  setLimit(pageSize)
                }}
              />
            </label>
            {browsing &&
              (matches.length ? (
                <>
                  <ul className="queue-results">
                    {matches.slice(0, limit).map(({ book }) => candidate(book))}
                  </ul>
                  {matches.length > limit && (
                    <button onClick={() => setLimit(limit + pageSize)}>{label('more')}</button>
                  )}
                </>
              ) : (
                <p className="hint">{label('none')}</p>
              ))}
            <div className="actions">
              {choose && <button onClick={() => choose()}>{t(pdf ? 'Import EPUB or PDF' : 'Import EPUB')}</button>}
              <a href="#/catalog">{label('catalog')}</a>
              {!!queue.length && (
                <button disabled={checking} onClick={() => checkOffline(queue)}>
                  {t('shelf.prepare')}
                </button>
              )}
            </div>
            {browsing && !!queue.length && <OfflineSize rows={byKey} keys={queue} lang={lang} />}
            {!!collections.length && (
              <details>
                <summary>{label('collections')}</summary>
                {collections.map((list) => (
                  <details key={list.name}>
                    <summary>
                      {list.name} ({list.keys.length})
                    </summary>
                    <ul>
                      {list.keys.map((key) => (
                        <li key={key}>
                          <button disabled={!byKey.has(key)} onClick={() => details(key)}>
                            {byKey.get(key)?.book.title ?? t('shelf.missing')}
                          </button>
                        </li>
                      ))}
                    </ul>
                  </details>
                ))}
              </details>
            )}
            {!!catalog.length && <p className="hint">{label('export')}</p>}
            <PortableLists value={stored.value} keys={byKey} t={t} save={save} />
            <QueueStores lang={lang} initial="" />
          </div>
        </details>
      </div>
      {!!rows.length && (
        <div className="queue-planner">
          <div className="actions">
            {(['pick', 'calendar', 'lists'] as const).map((key) => (
              <button
                key={key}
                className="chip"
                aria-expanded={planner === key}
                onClick={() => setPlanner(planner === key ? undefined : key)}
              >
                {key === 'pick' ? l('Pick') : key === 'calendar' ? l('Calendar') : label('collections')}
              </button>
            ))}
          </div>
          {planner === 'pick' && (
            <Picker {...{ rows, t, estimate, suggestions, read, details }} plan={stored.value} />
          )}
          {planner === 'calendar' && <Calendar {...{ rows, t, dates, sessions, details, lang }} />}
          {planner === 'lists' && (
            <div>
              <a href="#/library">{t('shelf.lists')}</a>
              {collections.map((list) => (
                <details key={list.name}>
                  <summary>
                    {list.name} ({list.keys.length})
                  </summary>
                  <ol>
                    {list.keys.map((key, i) => {
                      const row = byKey.get(key)
                      const title = row?.book.title ?? t('shelf.missing')
                      return (
                        <li key={key}>
                          <div className="actions">
                            {row ? (
                              <button
                                className="link"
                                onClick={() => (row.book.hasDownload ? read : details)(key)}
                              >
                                {title}
                              </button>
                            ) : (
                              title
                            )}
                            {[-1, 1].map((offset) => (
                              <button
                                key={offset}
                                aria-label={t(offset < 0 ? 'shelf.moveUp' : 'shelf.moveDown') + ' · ' + title}
                                disabled={!list.keys[i + offset]}
                                onClick={() =>
                                  save((old) => ({
                                    ...old,
                                    collections: old.collections.map((c) =>
                                      c.name === list.name ? { ...c, keys: move(c.keys, key, offset) } : c,
                                    ),
                                  }))
                                }
                              >
                                {t(offset < 0 ? 'shelf.moveUp' : 'shelf.moveDown')}
                              </button>
                            ))}
                            {row && !queued.has(key) && (
                              <button aria-label={t('shelf.enqueue') + ' · ' + title} onClick={() => add(key)}>
                                {t('shelf.enqueue')}
                              </button>
                            )}
                          </div>
                        </li>
                      )
                    })}
                  </ol>
                </details>
              ))}
            </div>
          )}
        </div>
      )}
      {failed && <p role="alert">{t('shelf.unavailable')}</p>}
      {checking && (
        <progress
          aria-label={t('shelf.prepare')}
          value={Math.max(0, queue.length - remaining.length)}
          max={Math.max(1, queue.length)}
        />
      )}
      {checking ? (
        <button
          onClick={() => {
            stop.current = true
          }}
        >
          {t('Stop after this book')}
        </button>
      ) : (
        remaining.length > 0 && (
          <button onClick={() => checkOffline(remaining, true)}>
            {t('Resume offline preparation')} ({remaining.length})
          </button>
        )
      )}
      <div role="status">
        {status.map((line, i) => (
          <p key={i}>{line}</p>
        ))}
      </div>
      {conversions}
      {!total && <p className="hint">{label('hint')}</p>}
      {pages > 1 && (
        <div className="actions">
          <button disabled={!page} onClick={() => setPage(page - 1)}>
            {t('Previous page')}
          </button>
          <span aria-live="polite">
            {page + 1} / {pages}
          </span>
          <button disabled={page + 1 >= pages} onClick={() => setPage(page + 1)}>
            {t('Next page')}
          </button>
        </div>
      )}
      <ol className="queue-books" start={start + 1}>
        {entries}
      </ol>
      {!!suggested.length && (
        <>
          <h3>{tasteLabels(lang)('suggestions')}</h3>
          <ul className="queue-results">{suggested.map((key) => candidate(byKey.get(key)!.book))}</ul>
        </>
      )}
      {wishes?.failed && <p role="alert">{t('Storage is unavailable.')}</p>}
      {!!wishes?.items.length && (
        <>
          <h3>{t('Want to read')}</h3>
          <ul className="queue-wishes">
            {wishes.items.map((item) => {
              const isbn = normalizeIsbn(item.isbn)
              const book = (item.bookId && byKey.get(item.bookId)?.book) || (isbn && editions.get(isbn))
              return (
                <li key={item.isbn}>
                  <div className="queue-row">
                    <span>
                      <strong>{item.title}</strong>
                      <small>{item.author}</small>
                      <small>
                        {book ? l('InLibrary') : l('NotOwned')}
                        {book && ' · ' + t(book.hasDownload ? 'Downloaded' : 'Needs file')}
                      </small>
                    </span>
                    {book &&
                      (queued.has(book.key) ? (
                        <button onClick={() => details(book.key)}>{t('Book details')}</button>
                      ) : (
                        <button onClick={() => add(book.key)}>{t('shelf.enqueue')}</button>
                      ))}
                  </div>
                  {!book && (
                    <QueueStores lang={lang} initial={[item.title, item.author].filter(Boolean).join(' ')} />
                  )}
                </li>
              )
            })}
          </ul>
        </>
      )}
    </section>
  )
}
