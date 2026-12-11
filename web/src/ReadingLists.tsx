import { useEffect, useRef, useState } from 'react'
import { openEpub } from './books/epub'
import type { Replica, ReplicaSnapshot, ShelfBook, Progress } from './data'
import type { shelfFilters, shelfSortOrders } from './Shelf'

type Search = { search: string; filter: typeof shelfFilters[number]; sort: typeof shelfSortOrders[number] }
type List = { name: string; keys: string[] }
type Lists = { queue: string[]; collections: List[]; searches: Search[] }
type Row = { book: ShelfBook; p?: Progress }
type Translate = (key: string) => string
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
export function membership(lists: List[], name: string, keys: string[], add: boolean): List[] {
  const old = lists.find(list => list.name === name)
  const next = add ? Array.from(new Set([...(old?.keys ?? []), ...keys]))
    : (old?.keys ?? []).filter(key => !keys.includes(key))
  const rest = lists.filter(list => list.name !== name)
  return next.length ? [...rest, { name, keys: next }] : rest
}

async function offlineShell() {
  const worker = navigator.serviceWorker?.controller
  if (!worker) return false
  const channel = new MessageChannel()
  try {
    return await new Promise<boolean>(resolve => {
      const timeout = setTimeout(() => resolve(false), 3500)
      channel.port1.onmessage = event => {
        clearTimeout(timeout)
        resolve(event.data === true)
      }
      worker.postMessage({ type: 'check-offline' }, [channel.port2])
    })
  } finally { channel.port1.close() }
}

export async function verifyFile(replica: Replica, book: ShelfBook, prepare?: (book: ShelfBook) => Promise<void>) {
  let blob = await replica.getEpub(book.key)
  if (!blob && prepare && (book.opds_href || book.hosted_book_id)) {
    await prepare(book)
    blob = await replica.getEpub(book.key)
  }
  if (!blob) return false
  const epub = await openEpub(blob)
  return epub.identity.content_hash === book.key && epub.spine.length > 0
}

export function ReadingLists(props: Search & {
  replica: Replica; rows: Row[]; matches: Row[]
  prepare?: (book: ShelfBook) => Promise<void>
  t: Translate; details: (key: string) => void; read: (key: string) => void
  selected?: string[]; select: (keys?: string[]) => void; restore: (search: Search) => void
}) {
  const { replica, rows, matches, prepare, t, details, read, selected, select, restore, search, filter, sort } = props
  const [stored, setStored] = useState<{ owner: Replica; value: Lists }>()
  const [name, setName] = useState('')
  const [checked, setChecked] = useState<string[]>([])
  const [expanded, setExpanded] = useState(false)
  const [failed, setFailed] = useState(false)
  const [checking, setChecking] = useState(false)
  const [status, setStatus] = useState<string[]>([])
  const generation = useRef(0)
  useEffect(() => {
    const current = ++generation.current
    setChecked([]); setName(''); setStatus([]); setChecking(false); setFailed(false)
    replica.getPreference<Lists>(preference).then(value => {
      if (current === generation.current) setStored({ owner: replica, value: value ?? empty })
    }, () => { if (current === generation.current) setFailed(true) })
    return () => { generation.current++ }
  }, [replica])
  const save = async (change: (value: Lists) => Lists) => {
    const current = generation.current
    try {
      const value = await replica.updatePreference<Lists>(preference, old => change(old ?? empty))
      if (current === generation.current) {
        setStored({ owner: replica, value })
        setFailed(false)
      }
    } catch { if (current === generation.current) setFailed(true) }
  }
  const checkOffline = async () => {
    const current = generation.current
    setChecking(true)
    setStatus([])
    const shell = await offlineShell().catch(() => false)
    if (current !== generation.current) return
    setStatus([t(shell ? 'shelf.ready' : 'shelf.notReady')])
    for (const key of checked) {
      if (current !== generation.current) return
      const book = byKey.get(key)?.book
      if (!book) continue
      const valid = await verifyFile(replica, book, prepare).catch(() => false)
      if (current !== generation.current) return
      setStatus(old => [...old, book.title + ' · ' + t(valid ? 'shelf.verified' : 'shelf.check')])
    }
    setChecking(false)
  }
  if (stored?.owner !== replica) return failed ? <p role="alert">{t('shelf.unavailable')}</p> : null
  const { queue, collections, searches } = stored.value
  const byKey = new Map(rows.map(row => [row.book.key, row]))
  const next = queue.map(key => byKey.get(key)).find(row => row && !row.p?.finished_at && !row.p?.abandoned_at)
  const pending = { search, filter, sort }
  const same = (s: Search) => s.search === search && s.filter === filter && s.sort === sort
  const listName = name.trim()
  const assign = (add: boolean) => {
    void save(value => ({ ...value, collections: membership(value.collections, listName, checked, add) }))
    select()
  }
  return <section className="reading-lists">
    {next && <button onClick={() => (next.book.hasDownload ? read : details)(next.book.key)}>
      {t('shelf.next')} · {next.book.title}
    </button>}
    {selected && <button onClick={() => select()}>{t('shelf.show')}</button>}
    <details onToggle={event => setExpanded(event.currentTarget.open)}>
      <summary>{t('shelf.lists')}</summary>
      {expanded && <>
        <p>{t('shelf.saved')}</p>
        {failed && <p role="alert">{t('shelf.unavailable')}</p>}
        <ol>{queue.map((key, index) => {
          const row = byKey.get(key)
          const title = row?.book.title ?? t('shelf.missing')
          return <li key={key}>
            <button disabled={!row} onClick={() => details(key)}>{title}</button>
            {([-1, 1] as const).map(offset => <button key={offset}
              disabled={!queue[index + offset]} aria-label={t(offset < 0 ? 'shelf.moveUp' : 'shelf.moveDown') + ' ' + title}
              onClick={() => save(old => ({ ...old, queue: move(old.queue, key, offset) }))}>
              {offset < 0 ? '↑' : '↓'}
            </button>)}
            <button aria-label={t('Remove') + ' ' + title}
              onClick={() => save(old => ({ ...old, queue: old.queue.filter(k => k !== key) }))}>×</button>
          </li>
        })}</ol>
        <div>{collections.map(list => <button key={list.name} aria-pressed={selected === list.keys}
          onClick={() => { setName(list.name); select(list.keys) }}>{list.name} ({list.keys.length})</button>)}</div>
        <button disabled={searches.some(same) || (!search && filter === 'All books')}
          onClick={() => save(old => ({ ...old, searches: [...old.searches.filter(s => !same(s)), pending] }))}>
          {t('shelf.saveSearch')}
        </button>
        {searches.map(s => <span key={JSON.stringify(s)}>
          <button onClick={() => { select(); restore(s) }}>{s.search} · {t(s.filter === 'Unread' ? 'shelf.unread' : s.filter)} · {t(s.sort)}</button>
          <button aria-label={t('Remove') + ' ' + s.search + ' ' + t(s.filter === 'Unread' ? 'shelf.unread' : s.filter)}
            onClick={() => save(old => ({ ...old, searches: old.searches.filter(v => JSON.stringify(v) !== JSON.stringify(s)) }))}>×</button>
        </span>)}
        <fieldset disabled={checking}>
          <legend>{t('shelf.select')} ({checked.length})</legend>
          <button onClick={() => setChecked(matches.map(({ book }) => book.key))}>{t('shelf.allResults')}</button>
          <button onClick={() => setChecked([])}>{t('shelf.clear')}</button>
          <div className="list-choices">{matches.map(({ book }) =>
            <label key={book.key}><input type="checkbox" checked={checked.includes(book.key)}
              onChange={event => setChecked(event.target.checked ? [...checked, book.key] : checked.filter(key => key !== book.key))} />
              {book.title} · {book.author}
            </label>)}</div>
          <button disabled={!checked.length} onClick={() => save(old => ({
            ...old, queue: Array.from(new Set([...old.queue, ...checked])),
          }))}>{t('shelf.enqueue')}</button>
          <label>{t('shelf.collection')} <input maxLength={100} value={name} onChange={e => setName(e.target.value)} /></label>
          <button disabled={!checked.length || !listName} onClick={() => assign(true)}>{t('shelf.add')}</button>
          <button disabled={!checked.length || !collections.some(c => c.name === listName)} onClick={() => assign(false)}>
            {t('shelf.drop')}
          </button>
          <button disabled={!checked.length} onClick={checkOffline}>{t('shelf.prepare')}</button>
        </fieldset>
        <div role="status">{status.map((line, i) => <p key={i}>{line}</p>)}</div>
      </>}
    </details>
  </section>
}

export function EditionComparison({ book, data, t }: { book: ShelfBook; data: ReplicaSnapshot; t: Translate }) {
  const related = data.books.filter(other => other.key === book.key ||
    (book.metadata_id && book.metadata_id === other.metadata_id) || (book.isbn && book.isbn === other.isbn))
  return <>
    <a href={'#/book/' + encodeURIComponent(book.key)}>{book.title}</a>
    <details>
    <summary>{t('shelf.compare')}</summary>
    <div className="edition-comparison">{related.map(b => <article key={b.key}>
      {b.key === book.key ? <strong>{b.title}</strong> :
        <a href={'#/book/' + encodeURIComponent(b.key)}>{b.title}</a>}
      <p>{[b.author, b.publisher, b.language, b.isbn, b.sizeBytes && b.sizeBytes + ' B'].filter(Boolean).join(' · ')}</p>
      <p>{t(b.hosted_book_id ? 'shelf.server' : b.opds_href ? 'Catalog' : 'shelf.localFile')} · {b.key.slice(0, 12)}</p>
      <p>{t('Highlights')} · {data.highlights.filter(h => !h.deleted_at && h.document.content_hash === b.key).length}</p>
    </article>)}</div>
    </details>
  </>
}
