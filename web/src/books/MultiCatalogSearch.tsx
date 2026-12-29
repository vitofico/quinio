import { useCallback, useEffect, useMemo, useRef, useState, type ReactNode } from 'react'
import { authors, indexProgress, nextVolume } from '../Shelf'
import { year } from '../ShelfViews'
import { withDetails } from '../details'
import type { Replica, ReplicaSnapshot, ShelfBook } from '../data'
import { CameraScan, supportsCameraScanning } from '../discovery/CameraScan'
import { QueueStores } from '../QueueStores'
import { normalizeIsbn } from '../discovery/books'
import { words, matchesFilters, ownership, work } from './catalogDiscovery'
import { discoveryLabels } from './discoveryLabels'
import { FilterBar, useDiscoveryFilters } from './DiscoveryFilters'
import './discoverySearch.css'
import { catalogPick, enqueuePublication } from './catalogQueue'
import { progressText, useTransfers } from './transfers'
import { usePlanStorage } from '../ReadingLists'
import { queueLabels } from '../queueLabels'
import { CATALOG_TIMEOUT_MS, makeCatalogClient, type OpdsPublication, type OpdsSearch } from './opds'

export type SearchCatalog = {id: string; name: string; url?: string; client: ReturnType<typeof makeCatalogClient>}
type Result = {source: SearchCatalog; books?: OpdsPublication[]; next?: string | null; seen?: string[]; error?: string; busy?: boolean}

/** `known` keeps where each catalog searches: its home page is loaded again only when that stops working. */
export async function searchCatalog(source: SearchCatalog, query: string, signal: AbortSignal, known: Map<string, OpdsSearch>) {
  const key = sourceKey(source), kept = known.get(key)
  if (kept) {
    try { return await source.client.search(kept, query, signal) } catch {
      signal.throwIfAborted()
      known.delete(key)
    }
  }
  const home = await source.client.feed(undefined, signal)
  signal.throwIfAborted()
  if (!home.search) throw new Error('This catalog does not advertise search')
  const page = await source.client.search(home.search, query, signal)
  known.set(key, home.search)
  return page
}

const sourceKey = (source: SearchCatalog) => JSON.stringify([source.id, source.url ?? source.name])
type Edition = {
  id: string; title: string; author: string; language?: string | null; year?: number | null;
  subjects?: string[]; owned?: ShelfBook; remote?: {source: SearchCatalog; book: OpdsPublication}
}

/** Only explicitly checked sources receive the query. A failed source never hides the others. */
export function MultiCatalogSearch({sources, onAcquire, onRead, t, locale = 'en', data, onDetails,
  onPrepare, canPrepare, onChoose, replica, hosting, conversions, initialQuery}: {
  locale?: string; data?: ReplicaSnapshot; onDetails?: (key: string) => void; replica?: Replica;
  canPrepare?: (book: ShelfBook) => boolean; onChoose?: (key: string) => void;
  hosting?: boolean; onPrepare?: (book: ShelfBook) => Promise<void>; conversions?: ReactNode; initialQuery?: string;
  sources: SearchCatalog[]; onAcquire: (blob: Blob, publication: OpdsPublication, source: SearchCatalog, cover?: Blob) => Promise<string>;
  onRead: (key: string) => void; t: (key: string) => string;
}) {
  const queue = queueLabels(locale)
  const [selected, setSelected] = useState<Set<string>>(new Set())
  const label = discoveryLabels(locale)
  const [query, setQuery] = useState(initialQuery ?? '')
  const [scanning, setScanning] = useState(false)
  const [adding, setAdding] = useState(false)
  const [limit, setLimit] = useState(30)
  const [expanded, setExpanded] = useState(!!initialQuery)
  const panel = useRef<HTMLDetailsElement>(null)
  const filters = useDiscoveryFilters(replica)
  const scan = useCallback((value: string) => { setScanning(false); setQuery(value) }, [])
  useEffect(() => {
    if (initialQuery && panel.current) {
      setQuery(initialQuery)
      panel.current.open = true
      panel.current.querySelector<HTMLInputElement>('input[type=search]')?.focus()
    }
  }, [initialQuery])
  const [submitted, setSubmitted] = useState('')
  const [results, setResults] = useState<Result[]>([])
  const {items: imports, run, dismiss, cancel} = useTransfers(replica)
  const {stored, save, failed} = usePlanStorage(replica)
  const plan = stored && stored.owner === replica ? stored.value : undefined
  const searches = useRef(new Map<string, OpdsSearch>()).current
  const operations = useRef(new Map<string, AbortController>()).current
  useEffect(() => () => { operations.forEach(controller => controller.abort()); operations.clear() }, [operations])
  async function search(source: SearchCatalog, terms: string, previous?: Result) {
    operations.get(source.id)?.abort()
    const controller = new AbortController()
    operations.set(source.id, controller)
    setResults(current => previous ? current.map(r => r.source.id === source.id ? {...previous, busy: true, error: undefined} : r) : [...current.filter(result => result.source.id !== source.id), {source, busy: true}])
    const timeout = window.setTimeout(() => controller.abort(), CATALOG_TIMEOUT_MS)
    try {
      const page = previous?.next ? await source.client.feed(previous.next, controller.signal) :
        await searchCatalog(source, terms, controller.signal, searches)
      const seen = [...(previous?.seen ?? []), page.url]
      if (previous?.next) seen.push(previous.next)
      const next = page.next && !seen.includes(page.next) ? page.next : null
      const editions = new Map((previous?.books ?? []).map(book => [book.epubHref, book]))
      for (const book of page.publications) if (!editions.has(book.epubHref)) editions.set(book.epubHref, book)
      const books = Array.from(editions.values())
      if (operations.get(source.id) === controller) setResults(current => current.map(result =>
        result.source.id === source.id ? {source, books, next, seen} : result))
    } catch (error) {
      if (operations.get(source.id) === controller) setResults(current => current.map(result => result.source.id === source.id ? {...previous, source, busy: false,
        error: controller.signal.aborted ? 'Catalog search timed out. Retry this source.' : error instanceof Error ? error.message : String(error)} : result))
    } finally { clearTimeout(timeout); if (operations.get(source.id) === controller) operations.delete(source.id) }
  }
  function submit() {
    operations.forEach(controller => controller.abort()); operations.clear()
    if (!query.trim()) return
    setResults([]); setLimit(30); setSubmitted(query.trim())
    for (const source of sources.filter(source => selected.has(sourceKey(source)))) void search(source, query.trim())
  }
  function acquire({id, title, remote, owned}: Edition) {
    return run(id, title, async ({signal, progress}) => {
      if (remote) {
        const {book, source} = remote
        progress(0)
        const blob = await source.client.acquire(book.epubHref, signal, progress)
        // The catalog's cover stands in for books that carry none inside the EPUB.
        const cover = book.coverHref
          ? await source.client.cover(book.coverHref, signal).catch(() => undefined)
          : undefined
        signal.throwIfAborted()
        progress()
        const key = await onAcquire(blob, book, source, cover)
        if (replica && source.url) {
          const pick = catalogPick(source.id, source.url, book)
          await save(old => old.catalog?.some(item => item.id === pick.id) ? enqueuePublication(old, pick, key) : old)
        }
        return key
      }
      if (!owned || !onPrepare) throw Error('Needs file')
      await onPrepare(owned)
      return owned.key
    })
  }
  const inLibrary = useMemo(() => ownership(expanded ? data?.books ?? [] : []), [data?.books, expanded])
  const progress = useMemo(() => indexProgress(data?.progress ?? [], data?.isolatedEditions), [data?.progress, data?.isolatedEditions])
  const library = useMemo(() => {
    if (!expanded || !data) return []
    const terms = words(submitted).split(' ').filter(Boolean)
    const identifier = normalizeIsbn(submitted)
    return data.books.map(withDetails).filter(book => {
      if (!submitted) return true
      if (identifier) return normalizeIsbn(book.isbn) === identifier || normalizeIsbn(book.metadata_id) === identifier
      const value = words([book.title, authors(book), book.series_name, book.isbn, ...book.subjects ?? []].join(' '))
      return terms.length && terms.every(part => value.includes(part))
    })
  }, [data, submitted, expanded])
  const curated = useMemo(() => {
    if (submitted) return []
    const rows = library.map(book => ({book, p: progress(book)}))
    const unread = rows.filter(({p}) => !p?.percent && !p?.finished_at && !p?.abandoned_at).map(({book}) => book)
    return [
      {title: t('Next in series'), books: nextVolume(rows)},
      {title: label('classic'), books: unread.filter(b => (year(b) ?? Infinity) < 1900)},
      {title: label('forgotten'), books: unread},
    ].filter(shelf => shelf.books.length)
  }, [library, progress, submitted, locale])
  // A changed address requires fresh consent, even for the default catalog with an empty id.
  const available = sources.filter(source => selected.has(sourceKey(source)))
  const consent = JSON.stringify(available.map(sourceKey))
  const visible = useMemo(() => results.filter(r => available.some(source =>
    sourceKey(source) === sourceKey(r.source))), [results, consent])
  const editions = useMemo(() => {
    if (!expanded || !submitted) return []
    const all: Edition[] = library.map(owned => ({
      id: 'local:' + owned.key, title: owned.title, author: authors(owned), owned, subjects: owned.subjects,
      language: owned.language, year: year(owned),
    }))
    for (const {source, books} of visible) for (const book of books ?? []) {
      all.push({id: catalogPick(source.id, source.url ?? '', book).id, title: book.title, author: book.authors.join(', '),
        language: book.language, subjects: book.subjects, year: book.year, owned: inLibrary(source.id, book), remote: {source, book}})
    }
    return all
  }, [expanded, submitted, library, visible, inLibrary])
  const groups = useMemo(() => {
    const grouped = new Map<string, Edition[]>()
    for (const edition of editions) {
      if (!matchesFilters(filters.filters, edition)) continue
      const key = work(edition.title, edition.author, edition.id)
      const group = grouped.get(key)
      if (group) group.push(edition)
      else grouped.set(key, [edition])
    }
    return grouped
  }, [editions, filters.filters])
  function enqueue({owned, remote}: Edition, exactKey?: string) {
    setAdding(true)
    void save(old => {
      if (remote && remote.source.url) {
        const pick = catalogPick(remote.source.id, remote.source.url, remote.book)
        return enqueuePublication(old, pick, exactKey)
      }
      return owned && !old.queue.includes(owned.key) ? {...old, queue: [...old.queue, owned.key]} : old
    }).finally(() => setAdding(false))
  }
  function result(edition: Edition) {
    const {owned, remote, id} = edition
    const transfer = imports[id]
    // Transfer history survives removals. Only a current shelf entry can stand in for the catalog pick.
    const transferred = transfer?.key ? data?.books.find(b => b.key === transfer.key) : undefined
    const exact = transferred ?? (!remote || (owned?.opds_href === remote.book.epubHref &&
      (owned.catalog_id ?? '') === remote.source.id) ? owned : undefined)
    const open = exact?.hasDownload ? exact.key : owned?.hasDownload ? owned.key : !data ? transfer?.key : undefined
    const queued = (exact && plan?.queue.includes(exact.key)) || plan?.catalog?.some(pick => pick.id === id)
    const p = owned && progress(owned)
    const source = remote?.source.name ?? t(owned?.hosted_book_id ? 'Books on your server' : 'Library')
    const info = [source, edition.language, edition.year, remote && normalizeIsbn(remote.book.metadataId), remote?.book.group,
      remote && label('epub'), owned && t('In your library'), p?.finished_at && t('Finished'),
      owned?.hasDownload && t('Available offline')].filter(Boolean)
    const fromServer = owned?.hosted_book_id && hosting
    const canDownload = remote ? (data ? !exact?.hasDownload : !open) :
      !open && onPrepare && owned && (canPrepare ? canPrepare(owned) : fromServer)
    return <article key={id}>
      <div>
        <small>{info.join(' · ')}</small>
        {transfer?.error && <span role="alert">{t(transfer.error)}</span>}
      </div>
      <div className="actions">
        {plan && (!remote || remote.source.url) && (queued ? <a href="#/catalog/queue">{queue('added')}</a> :
          <button className="link" disabled={adding || transfer?.busy} onClick={() => enqueue(edition, exact?.key)}>{queue('add')}</button>)}
        {owned && onDetails && <button onClick={() => onDetails(owned.key)}>{t('Open in library')}</button>}
        {open && <button onClick={() => onRead(open)}>{t('Read now')}</button>}
        {!remote && !open && !canDownload && owned && onChoose &&
          <button onClick={() => onChoose(owned.key)}>{t('Open your copy')}</button>}
        {canDownload && <button disabled={transfer?.busy || adding} onClick={() => void acquire(edition)}>
          {transfer?.busy ? t('Downloading…') + progressText(transfer, locale) : t(remote ? 'Download EPUB' : fromServer ? 'Download from your library' : 'Download from catalog')}
        </button>}
      </div>
    </article>
  }
  const summary = data ? label('title') : t('Search selected catalogs')
  return <>
    <details ref={panel} className="find-book" onToggle={event => {
      setExpanded(event.currentTarget.open)
      if (!event.currentTarget.open) setScanning(false)
    }}>
      <summary>{summary}</summary>
      {data && <p className="hint">{label('local')}</p>}
      <form onSubmit={event => {event.preventDefault(); submit()}}>
        <input type="search" aria-label={data ? label('query') : t('Search')} placeholder={label('query')}
          value={query} onChange={event => setQuery(event.target.value)} />
        {supportsCameraScanning() && !scanning && <button type="button" onClick={() => setScanning(true)}>{t('Scan barcode')}</button>}
        <button className="primary" disabled={!query.trim() || (!data && !available.length)}>
          {t(data ? 'Search' : 'Search selected catalogs')}
        </button>
        {sources.length > 0 && <fieldset>
          <legend>{t('Choose catalogs to search')}</legend>
          <div className="find-sources">{sources.map(source => {
            const key = sourceKey(source)
            return <label key={key}>
              <input type="checkbox" checked={selected.has(key)} onChange={event => {
                const checked = event.target.checked
                if (!checked) {
                  operations.get(source.id)?.abort()
                  operations.delete(source.id)
                  setResults(old => old.filter(r => r.source.id !== source.id))
                }
                setSelected(current => {
                  const next = new Set(current)
                  if (checked) next.add(key)
                  else next.delete(key)
                  return next
                })
              }} />{source.name}</label>
          })}</div>
          <p className="hint">{t('Search terms go only to catalogs you select. Results keep their source and edition; translations remain separate.')}</p>
        </fieldset>}
      </form>
      {scanning && <CameraScan t={t} onScan={scan} onClose={() => setScanning(false)} />}
      {failed && <p role="alert">{t('shelf.unavailable')}</p>}
      {submitted && <FilterBar {...filters} locale={locale} t={t} hosting={hosting}
        languages={editions.map(e => e.language?.toLowerCase() ?? '')} />}
      {visible.map(({source, books, error, busy, next, seen}) => <section key={source.id} aria-label={source.name}>
        {busy && <p role="status">{source.name} · {t('Searching…')}</p>}
        {error && <><p role="alert">{source.name} · <span>{t(error)}</span></p>
          <button onClick={() => void search(source, submitted, next ? {source, books, next, seen} : undefined)}>{t('Retry this source')}</button></>}
        {books && !books.length && <p>{source.name} · {t('No matching EPUBs in this source')}</p>}
        {next && !error && !busy && <button onClick={() => void search(source, submitted, {source, books, next, seen})}>
          <span>{t('Load more')}</span> · {source.name}
        </button>}
      </section>)}
      {submitted && <p role="status">{submitted} · {groups.size || (!visible.some(r => r.busy) ? t('No matches') : t('Searching…'))}</p>}
      {Array.from(groups.entries()).slice(0, limit).map(([id, group]) => <section className="find-work" key={id}>
        <h3>{group[0].title}</h3>
        <small>{[group[0].author, group.length > 1 && label('editions') + ' · ' + group.length].filter(Boolean).join(' · ')}</small>
        {group.map(result)}
      </section>)}
      {groups.size > limit && <button onClick={() => setLimit(limit + 30)}>{t('Show more')}</button>}
      {curated.map(({title, books}) => <section key={title} className="find-work">
        <h3>{title}</h3>
        <div className="actions">{books.slice(0, 4).map(b => <button key={b.key} onClick={() => onDetails?.(b.key)}>{b.title}</button>)}</div>
      </section>)}
      {data && submitted && <QueueStores key={submitted} initial={submitted} lang={locale} />}
    </details>
    {Object.keys(imports).length > 0 && <section className="find-transfer">
      <h2 className="eyebrow">{label('transfers')}</h2>
      <ul aria-live="polite">{Object.entries(imports).map(([id, item]) => <li key={id}>
        <span>{item.title} · {t(item.busy ? 'Downloading…' : item.error || 'Download complete')}</span>
        {item.progress && <>
          <span aria-live="off">{progressText(item, locale)}</span>
          <button className="link" aria-label={t('Cancel') + ' · ' + item.title} onClick={() => cancel(id)}>{t('Cancel')}</button>
        </>}
        {item.key && data?.books.some(b => b.key === item.key && b.hasDownload) &&
          <button aria-label={t('Read now') + ' · ' + item.title} onClick={() => onRead(item.key!)}>{t('Read now')}</button>}
        {!item.busy && <button className="link" onClick={() => dismiss(id)}>{t('Dismiss')}</button>}
      </li>)}</ul>
    </section>}
    {conversions}
  </>
}
