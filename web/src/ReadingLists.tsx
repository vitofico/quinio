import { useEffect, useMemo, useRef, useState } from 'react'
import { parseChapter } from './reader/parseChapter'
import { spineNavigation } from './reader/spine'
import { openEpub, resolveEpubHref, type Epub } from './books/epub'
import type { Replica, ReplicaSnapshot, ShelfBook, Progress } from './data'
import { OfflineSize, isDeferred } from './QueuePlanning'
import type { Facets } from './shelfSearch'
import { orderName } from './ShelfViews'
import { shelfLabel as l } from './shelfLabels'
import { authors, shelfFilters, shelfSortOrders } from './Shelf'
import { fileSize } from './locales'
import { sharesIdentifier } from './discovery/books'

export type Search = {
  facets?: Facets
  reverse?: boolean
  search: string
  filter: (typeof shelfFilters)[number]
  sort: (typeof shelfSortOrders)[number]
}
export type ShelfShortcut = { owner: Replica; value: List | Search }
type List = { name: string; keys: string[] }
/** Pending results have no edition hash. Keep them private to this browser. */
export type CatalogPick = { id: string; catalogId: string; title: string; author: string }
export type Schedule = { day: string; note: string; paused: boolean }
export type Lists = {
  dates?: Record<string, Schedule>
  queue: string[]
  collections: List[]
  searches: Search[]
  catalog?: CatalogPick[]
}
type Row = { book: ShelfBook; p?: Progress }
type Translate = (key: string) => string
export function searchName(s: Search, t: Translate) {
  const f = s.facets
  return [
    s.search,
    t(s.filter === 'Unread' ? 'shelf.unread' : s.filter),
    orderName(s.sort, t),
    s.reverse && l('Reverse'),
    f?.author,
    f?.series,
    f?.subject,
    f?.language,
    f?.downloaded && t('Downloaded'),
  ]
    .filter(Boolean)
    .join(' · ')
}
const empty: Lists = { queue: [], collections: [], searches: [] }
const preference = 'reading-lists-v1'
export function move(keys: string[], key: string, offset: number) {
  const index = keys.indexOf(key)
  const target = index + offset
  if (index < 0 || target < 0 || target >= keys.length) return keys
  const next = keys.slice()
  next.splice(index, 1)
  next.splice(target, 0, key)
  return next
}
export function insert<T>(items: readonly T[], index: number, item: T): T[] {
  return [...items.slice(0, index), item, ...items.slice(index)]
}
export function membership(lists: List[], name: string, keys: string[], add: boolean): List[] {
  const old = lists.find((list) => list.name === name)
  const next = add
    ? Array.from(new Set([...(old?.keys ?? []), ...keys]))
    : (old?.keys ?? []).filter((key) => !keys.includes(key))
  const rest = lists.filter((list) => list.name !== name)
  return next.length ? [...rest, { name, keys: next }] : rest
}

async function offlineShell() {
  const worker = navigator.serviceWorker?.controller
  if (!worker) return false
  const channel = new MessageChannel()
  try {
    return await new Promise<boolean>((resolve) => {
      const timeout = setTimeout(() => resolve(false), 3500)
      channel.port1.onmessage = (event) => {
        clearTimeout(timeout)
        resolve(event.data === true)
      }
      worker.postMessage({ type: 'check-offline' }, [channel.port2])
    })
  } finally {
    channel.port1.close()
  }
}

export async function verifyFile(
  replica: Replica,
  book: ShelfBook,
  prepare?: (book: ShelfBook) => Promise<void>,
  position?: Progress,
  issue?: (key: string) => void,
) {
  let blob = await replica.getEpub(book.key)
  if (!blob && prepare && (book.opds_href || book.hosted_book_id)) {
    await prepare(book)
    blob = await replica.getEpub(book.key)
  }
  if (!blob) {
    issue?.('Needs file')
    return false
  }
  const epub = await openEpub(blob)
  if (epub.identity.content_hash !== book.key || !epub.spine.length) return false
  const warning = checkChapter(epub, position)
  if (warning) issue?.(warning)
  return !warning
}

/** A dry run of the saved resource. Never instantiate a live reader or change its position. */
export function checkChapter(epub: Epub, position?: Progress) {
  const spine = spineNavigation(epub)
  let href = epub.spine[spine.first]?.href
  if (position?.locator) {
    let saved
    try {
      saved = JSON.parse(position.locator)
    } catch {
      return 'Check saved position'
    }
    if (typeof saved?.href !== 'string') return 'Check saved position'
    const item = epub.spine[spine.resource(saved.href)]
    if (
      !item ||
      (position.document.content_hash && position.document.content_hash !== epub.identity.content_hash)
    )
      return 'Check saved position'
    href = item.href
  }
  if (!href || !epub.bytes(href)?.length) return 'Unreadable chapter'
  if (epub.mediaType(href)?.startsWith('image/')) return
  let chapter: Document
  try { chapter = parseChapter(epub.text(href)) } catch { return 'Unreadable chapter' }
  const body = chapter.querySelector('body')
  if (!body || (!body.children.length && !body.textContent?.trim())) return 'Unreadable chapter'
  for (const asset of chapter.querySelectorAll('img[src], image, link[rel="stylesheet"]')) {
    const src = asset.getAttribute('src') ?? asset.getAttribute('href') ?? asset.getAttribute('xlink:href')
    if (!src || src.startsWith('data:')) continue
    const target = resolveEpubHref(href, src)?.split('#')[0]
    if (!target || !epub.bytes(target)?.length) return 'Chapter available with missing resources'
    if (asset.localName === 'link') {
      for (const [, ref] of epub
        .text(target)
        .replace(/\/\*[\s\S]*?\*\//g, '')
        .matchAll(/url\(\s*['"]?([^'")]+?\.(?:ttf|otf|woff2?))(?:[?#][^'")]*)?['"]?\s*\)/gi)) {
        const font = resolveEpubHref(target, ref)
        if (!font || !epub.bytes(font)?.length) return 'Chapter available with missing resources'
      }
    }
  }
}

export function parseLists(raw: string): Lists {
  const value = JSON.parse(raw)
  function hashes(items: unknown): string[] {
    if (
      !Array.isArray(items) ||
      !items.every((key) => typeof key === 'string' && /^[a-f0-9]{32}$/i.test(key))
    )
      throw Error()
    return Array.from(new Set(items.map((item) => item.toLowerCase())))
  }
  if (
    value?.format !== 'quinio-reading-lists' ||
    value.version !== 1 ||
    !Array.isArray(value.collections) ||
    !Array.isArray(value.searches)
  )
    throw Error()
  const collections = value.collections.map(({ name, keys }: List) => {
    if (typeof name !== 'string' || name.length > 100 || !name.trim()) throw Error()
    return { name, keys: hashes(keys) }
  })
  const searches = value.searches.map(({ search, filter, sort, facets, reverse }: Search) => {
    if (typeof search !== 'string' || !shelfFilters.includes(filter) || !shelfSortOrders.includes(sort))
      throw Error()
    if (
      facets != null &&
      (typeof facets !== 'object' ||
        Array.isArray(facets) ||
        Object.entries(facets).some(([key, val]) =>
          key === 'downloaded'
            ? typeof val !== 'boolean'
            : !['series', 'author', 'subject', 'language'].includes(key) || typeof val !== 'string',
        ))
    )
      throw Error()
    if (reverse != null && typeof reverse !== 'boolean') throw Error()
    return { search, filter, sort, ...(facets ? { facets } : {}), ...(reverse ? { reverse } : {}) }
  })
  return { queue: hashes(value.queue), collections, searches }
}

function searchKey({ search, filter, sort, facets, reverse }: Search) {
  return JSON.stringify([search, filter, sort, !!reverse, Object.entries(facets ?? {}).sort(([a], [b]) => a.localeCompare(b))])
}

export function mergeLists(before: Lists, after: Lists): Lists {
  const collections = after.collections.reduce(
    (all, list) => membership(all, list.name, list.keys, true),
    before.collections,
  )
  const queries = new Map([...before.searches, ...after.searches].map((item) => [searchKey(item), item]))
  return {
    ...before,
    queue: Array.from(new Set([...before.queue, ...after.queue])),
    collections,
    searches: [...queries.values()],
  }
}

export function portablePlan({ queue, collections, searches }: Lists, includeSearches: boolean) {
  return JSON.stringify({
    format: 'quinio-reading-lists',
    version: 1,
    queue,
    collections,
    searches: includeSearches ? searches : [],
  })
}

export function PortableLists({
  value,
  t,
  save,
  keys,
}: {
  value: Lists
  t: Translate
  save: (apply: (old: Lists) => Lists) => Promise<void>
  keys: Map<string, Row>
}) {
  const [preview, setPreview] = useState<Lists>()
  const [failed, setFailed] = useState(false)
  const [includeSearches, setSearches] = useState(false)
  function download() {
    const body = portablePlan(value, includeSearches)
    const link = document.createElement('a')
    link.href = URL.createObjectURL(new Blob([body], { type: 'application/json' }))
    link.download = 'quinio-lists.json'
    link.click()
    setTimeout(() => URL.revokeObjectURL(link.href), 1000)
  }
  return (
    <details>
      <summary>{t('Transfer lists')}</summary>
      <label>
        <input type="checkbox" checked={includeSearches} onChange={(e) => setSearches(e.target.checked)} />
        {t('Include web searches')}
      </label>
      <button onClick={download}>{t('Export JSON')}</button>
      <label>
        {t('Import lists')}
        <input
          type="file"
          accept=".json,application/json"
          onChange={async (event) => {
            const file = event.target.files?.[0]
            event.target.value = ''
            setFailed(false)
            setPreview(undefined)
            if (!file) return
            try {
              if (file.size > 8 * 1024 * 1024) throw Error()
              setPreview(parseLists(await file.text()))
            } catch {
              setFailed(true)
            }
          }}
        />
      </label>
      {failed && <p role="alert">{t('Invalid list file')}</p>}
      {preview && (
        <>
          <p>
            {t('Include web searches')} · {preview.searches.length}
          </p>
          {preview.collections.map((c, i) => (
            <p key={i}>
              {c.name} ({c.keys.length})
            </p>
          ))}
          <ol>
            {Array.from(new Set([...preview.queue, ...preview.collections.flatMap((c) => c.keys)])).map(
              (hash) => (
                <li key={hash}>
                  {keys.get(hash)?.book.title ?? t('shelf.missing') + ' · ' + hash.slice(0, 8)}
                </li>
              ),
            )}
          </ol>
          <button
            onClick={() => {
              void save((old) => mergeLists(old, preview))
              setPreview(undefined)
            }}
          >
            {t('Merge lists')}
          </button>
          <button onClick={() => setPreview(undefined)}>{t('Cancel')}</button>
        </>
      )}
    </details>
  )
}

/** The Catalog queue and Library collections edit the same account-local plan. */
const listeners = new WeakMap<Replica, Set<(v: Lists) => void>>()
export function usePlanStorage(replica?: Replica) {
  const [stored, setStored] = useState<{ owner: Replica; value: Lists }>()
  const [failed, setFailed] = useState(false)
  const generation = useRef(0)
  useEffect(() => {
    const current = ++generation.current
    setFailed(false)
    if (!replica) return
    let edited = false
    const peers = listeners.get(replica) ?? new Set<(v: Lists) => void>()
    listeners.set(replica, peers)
    const update = (value: Lists) => {
      edited = true
      setStored({ owner: replica, value })
    }
    peers.add(update)
    replica.getPreference<Lists>(preference).then(
      (value) => {
        if (!edited && current === generation.current) setStored({ owner: replica, value: value ?? empty })
      },
      () => {
        if (current === generation.current) setFailed(true)
      },
    )
    return () => {
      peers.delete(update)
      generation.current++
    }
  }, [replica])
  const save = async (change: (value: Lists) => Lists) => {
    if (!replica) return
    const current = generation.current
    try {
      const value = await replica.updatePreference<Lists>(preference, (old) => change(old ?? empty))
      listeners.get(replica)?.forEach((update) => update(value))
      if (current === generation.current) {
        setFailed(false)
      }
    } catch {
      if (current === generation.current) setFailed(true)
    }
  }
  return { stored, failed, save }
}

export function useReadingPlan(
  replica: Replica,
  rows: Row[],
  t: Translate,
  prepare?: (book: ShelfBook) => Promise<void>,
  canPrepare?: (book: ShelfBook) => boolean,
) {
  const byKey = useMemo(() => new Map(rows.map((row) => [row.book.key, row])), [rows])
  const { stored, failed, save } = usePlanStorage(replica)
  const [checking, setChecking] = useState(false)
  const [status, setStatus] = useState<string[]>([])
  const generation = useRef(0)
  const stop = useRef(false)
  const [remaining, setRemaining] = useState<string[]>([])
  useEffect(() => {
    setRemaining([])
    setStatus([])
    setChecking(false)
    return () => {
      generation.current++
    }
  }, [replica])
  const checkOffline = async (keys: string[], resume = false) => {
    const current = generation.current
    stop.current = false
    setChecking(true)
    setRemaining(keys)
    if (!resume) {
      setStatus([])
      const shell = await offlineShell().catch(() => false)
      if (current !== generation.current) return
      setStatus([t(shell ? 'shelf.ready' : 'shelf.notReady')])
    }
    for (const [index, key] of keys.entries()) {
      if (current !== generation.current) return
      if (stop.current) break
      const book = byKey.get(key)?.book
      let reason = 'shelf.check'
      const valid =
        book &&
        (await verifyFile(
          replica,
          book,
          !canPrepare || canPrepare(book) ? prepare : undefined,
          byKey.get(key)?.p,
          (key) => {
            reason = key
          },
        ).catch(() => false))
      if (current !== generation.current) return
      setStatus((old) => [
        ...old,
        (book?.title ?? t('shelf.missing')) + ' · ' + t(valid ? 'shelf.verified' : reason),
      ])
      setRemaining(keys.slice(index + 1))
    }
    setChecking(false)
  }
  return { stored, byKey, save, failed, checking, checkOffline, status, remaining, stop }
}

const choicesPerPage = 100

export function ReadingLists(
  props: Search & {
    replica: Replica
    rows: Row[]
    matches: Row[]
    prepare?: (book: ShelfBook) => Promise<void>
    canPrepare?: (book: ShelfBook) => boolean
    t: Translate
    details: (key: string) => void
    read: (key: string) => void
    selected?: List
    select: (collection?: List) => void
    restore: (search: Search) => void
  },
) {
  const {
    replica,
    rows,
    matches,
    prepare,
    t,
    details,
    read,
    selected,
    select,
    restore,
    search,
    filter,
    sort,
  } = props
  const [removed, remember] = useState<{ owner: Replica; list: List; keys: string[] }>()
  const [name, setName] = useState('')
  const [checked, setChecked] = useState<string[]>([])
  const chosen = useMemo(() => new Set(checked), [checked])
  const [shown, setShown] = useState(choicesPerPage)
  const [expanded, setExpanded] = useState(false)
  const { stored, byKey, save, failed, checking, checkOffline, status, remaining, stop } = useReadingPlan(
    replica,
    rows,
    t,
    prepare,
    props.canPrepare,
  )
  useEffect(() => {
    setChecked([])
    setName('')
  }, [replica])
  useEffect(() => {
    if (!selected || stored?.owner !== replica) return
    const latest = stored.value.collections.find((c) => c.name === selected.name)
    if (latest !== selected) select(latest)
  }, [selected, select, replica, stored])
  if (stored?.owner !== replica) return failed ? <p role="alert">{t('shelf.unavailable')}</p> : null
  const { queue, collections, searches } = stored.value
  const next = queue
    .filter((k) => !isDeferred(stored.value.dates?.[k]))
    .map((key) => byKey.get(key))
    .find((row) => row && !row.p?.finished_at && !row.p?.abandoned_at)
  const facets = props.facets && Object.values(props.facets).some(Boolean) ? props.facets : undefined
  const pending = {
    search,
    filter,
    sort,
    ...(facets ? { facets } : {}),
    ...(props.reverse ? { reverse: true } : {}),
  }
  const pendingKey = searchKey(pending)
  const same = (s: Search) => searchKey(s) === pendingKey
  const listName = name.trim()
  const now = new Date()
  const quarter = Math.floor(now.getMonth() / 3) * 3
  const formatter = new Intl.DateTimeFormat(document.documentElement.lang || 'en', { month: 'short' })
  const stack =
    l('Stack') +
    ' · ' +
    formatter.format(new Date(now.getFullYear(), quarter)) +
    '–' +
    formatter.format(new Date(now.getFullYear(), quarter + 2)) +
    ' ' +
    now.getFullYear()
  const assign = async (add: boolean) => {
    let last: typeof removed
    await save((value) => {
      const list = value.collections.find((c) => c.name === listName)
      const keys = list?.keys.filter((key) => chosen.has(key))
      if (!add && list && keys?.length) last = { owner: replica, list, keys }
      return { ...value, collections: membership(value.collections, listName, checked, add) }
    })
    remember(last)
  }
  return (
    <section className="reading-lists">
      {next && (
        <button onClick={() => (next.book.hasDownload ? read : details)(next.book.key)}>
          {t('shelf.next')} · {next.book.title}
        </button>
      )}
      {selected && <button onClick={() => select()}>{t('shelf.show')}</button>}
      <details onToggle={(event) => setExpanded(event.currentTarget.open)}>
        <summary>{t('shelf.lists')}</summary>
        {expanded && (
          <>
            <p>{t('shelf.saved')}</p>
            <PortableLists value={stored.value} t={t} save={save} keys={byKey} />
            {failed && <p role="alert">{t('shelf.unavailable')}</p>}
            <a href="#/catalog/queue">
              {t('Reading queue')} ({queue.length + (stored.value.catalog?.length ?? 0)})
            </a>
            <div>
              {collections.map((list) => (
                <button
                  key={list.name}
                  aria-pressed={selected?.name === list.name}
                  onClick={() => {
                    setName(list.name)
                    select(list)
                  }}
                >
                  {list.name} ({list.keys.length})
                </button>
              ))}
            </div>
            <button
              disabled={searches.some(same) || (!search && filter === 'All books' && !facets)}
              onClick={() =>
                save((old) => ({ ...old, searches: [...old.searches.filter((s) => !same(s)), pending] }))
              }
            >
              {t('shelf.saveSearch')}
            </button>
            {searches.map((s) => (
              <span key={JSON.stringify(s)}>
                <button
                  onClick={() => {
                    select()
                    restore(s)
                  }}
                >
                  {searchName(s, t)}
                </button>
                <button
                  aria-label={
                    t('Remove') + ' ' + s.search + ' ' + t(s.filter === 'Unread' ? 'shelf.unread' : s.filter)
                  }
                  onClick={() =>
                    save((old) => ({
                      ...old,
                      searches: old.searches.filter((v) => JSON.stringify(v) !== JSON.stringify(s)),
                    }))
                  }
                >
                  ×
                </button>
              </span>
            ))}
            <fieldset disabled={checking}>
              <legend>
                {t('shelf.select')} ({checked.length})
              </legend>
              <button onClick={() => setChecked(matches.map(({ book }) => book.key))}>
                {t('shelf.allResults')}
              </button>
              <button onClick={() => setChecked([])}>{t('shelf.clear')}</button>
              <div className="list-choices">
                {matches.slice(0, shown).map(({ book }) => (
                  <label key={book.key}>
                    <input
                      type="checkbox"
                      checked={chosen.has(book.key)}
                      onChange={(event) =>
                        setChecked(
                          event.target.checked
                            ? [...checked, book.key]
                            : checked.filter((key) => key !== book.key),
                        )
                      }
                    />
                    {[book.title, authors(book)].filter(Boolean).join(' · ')}
                  </label>
                ))}
                {matches.length > shown && (
                  <button onClick={() => setShown(shown + choicesPerPage)}>{t('Show more')}</button>
                )}
              </div>
              <button
                disabled={!checked.length}
                onClick={() =>
                  save((old) => ({
                    ...old,
                    queue: Array.from(new Set([...old.queue, ...checked])),
                  }))
                }
              >
                {t('shelf.enqueue')}
              </button>
              <button
                disabled={!checked.length}
                onClick={() =>
                  save((old) => ({ ...old, collections: membership(old.collections, stack, checked, true) }))
                }
              >
                {stack}
              </button>
              <label>
                {t('shelf.collection')}{' '}
                <input maxLength={100} value={name} onChange={(e) => setName(e.target.value)} />
              </label>
              <button disabled={!checked.length || !listName} onClick={() => assign(true)}>
                {t('shelf.add')}
              </button>
              <button
                disabled={!checked.length || !collections.some((c) => c.name === listName)}
                onClick={() => assign(false)}
              >
                {t('shelf.drop')}
              </button>
              {removed?.owner === replica && !failed && (
                <button
                  onClick={() =>
                    void save((old) => {
                      const { list, keys } = removed
                      const current = old.collections.find((c) => c.name === list.name)?.keys ?? []
                      const restored = current.slice()
                      for (const key of keys)
                        if (!restored.includes(key)) restored.splice(list.keys.indexOf(key), 0, key)
                      return {
                        ...old,
                        collections: [
                          ...old.collections.filter((c) => c.name !== list.name),
                          { name: list.name, keys: restored },
                        ],
                      }
                    }).then(() => remember(undefined))
                  }
                >
                  {t('home.undo')} · {removed.list.name} ({removed.keys.length})
                </button>
              )}
              <button disabled={!checked.length} onClick={() => checkOffline(checked)}>
                {t('shelf.prepare')}
              </button>
            </fieldset>
            {checked.length > 0 && (
              <OfflineSize rows={byKey} keys={checked} lang={document.documentElement.lang || 'en'} />
            )}
            {checking && (
              <progress
                aria-label={t('shelf.prepare')}
                value={Math.max(0, checked.length - remaining.length)}
                max={Math.max(1, checked.length)}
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
          </>
        )}
      </details>
    </section>
  )
}

export function EditionComparison({
  book,
  data,
  t,
}: {
  book: ShelfBook
  data: ReplicaSnapshot
  t: Translate
}) {
  const related = data.books.filter(
    (other) => other.key === book.key || sharesIdentifier(book, other),
  )
  return (
    <>
      <a href={'#/book/' + encodeURIComponent(book.key)}>{book.title}</a>
      <details>
        <summary>{t('shelf.compare')}</summary>
        <div className="edition-comparison">
          {related.map((b) => (
            <article key={b.key}>
              {b.key === book.key ? (
                <strong>{b.title}</strong>
              ) : (
                <a href={'#/book/' + encodeURIComponent(b.key)}>{b.title}</a>
              )}
              <p>
                {[authors(b), b.publisher, b.language, b.isbn, b.sizeBytes && fileSize(b.sizeBytes)]
                  .filter(Boolean)
                  .join(' · ')}
              </p>
              <p>
                {t(b.hosted_book_id ? 'shelf.server' : b.opds_href ? 'Catalog' : 'shelf.localFile')} ·{' '}
                {b.key.slice(0, 12)}
              </p>
              <p>
                {t('Highlights')} ·{' '}
                {data.highlights.filter((h) => !h.deleted_at && h.document.content_hash === b.key).length}
              </p>
            </article>
          ))}
        </div>
      </details>
    </>
  )
}
