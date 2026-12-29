import { useEffect, useId, useMemo, useLayoutEffect, useRef, useState, type FormEvent, type ReactNode } from 'react'
import { CatalogDiagnostics } from './CatalogDiagnostics'
import { InsightPanel } from '../discovery/Insights'
import { catalogInsightIdentity } from '../discovery/api'
import './catalog.css'
import './catalogQueue.css'
import type { Replica, ShelfBook } from '../data'
import { usePlanStorage, type CatalogPick } from '../ReadingLists'
import { queueLabels } from '../queueLabels'
import { catalogPick, enqueuePublication } from './catalogQueue'
import { ownership } from './catalogDiscovery'
import { normalizeIsbn } from '../discovery/books'
import { discoveryLabels } from './discoveryLabels'
import { progressText, useTransfers } from './transfers'
import { catalogLanguageFilter } from './catalogFilters'
import { CATALOG_TIMEOUT_MS, makeCatalogClient, type OpdsFacet, type OpdsFeed, type OpdsPublication, type OpdsSearch } from './opds'

type Client = ReturnType<typeof makeCatalogClient>
type Request = (url: string, init?: RequestInit) => Promise<Response>

type CatalogSnapshot = {
  request?: Request; authorization?: string; url: string;
  feed?: OpdsFeed; latest?: OpdsFeed; trail: OpdsFeed[]; searchLink?: OpdsSearch;
  query: string; sort: string; selected?: OpdsPublication; acquired?: {href: string; key?: string};
  scroll: number;
}
/** Owned by the workspace so opening a reader preserves this catalog's context. */
export type CatalogSession = {current?: CatalogSnapshot}

export interface CatalogProps {
  url: string
  authorization?: string
  request?: Request
  /** Resolves to the library key of the imported book, when there is one. */
  onAcquire: (blob: Blob, publication: OpdsPublication, cover?: Blob) => Promise<string | void>
  onImport?: () => void
  /** The server turns PDFs into EPUBs, so the picker takes both. */
  pdf?: boolean
  onRead?: (key: string) => void
  queueReplica?: Replica
  queueCatalogId?: string
  queueBooks?: ShelfBook[]
  queueTarget?: Pick<CatalogPick, 'id' | 'catalogId' | 'title'>
  onQueueTargetHandled?: () => void
  session?: CatalogSession
  t?: (key: string) => string
  locale?: string
  apiRequest?: Request
  aiAvailable?: boolean
  catalogAuthenticated?: boolean
  signInCatalog?: (username: string, password: string, url?: string) => Promise<void>
  signOutCatalog?: () => void
  /** Offer `signInCatalog` only once the catalog fails to open. */
  signInOnError?: boolean
  /** Shown under the heading: the switcher between catalogs. */
  children?: ReactNode
  /** Move the focus to the heading when shown, as after adding this catalog. */
  focusHeading?: boolean
}

type Destination = { href: string } | { search: OpdsSearch; query: string }

const CREDENTIALS = 'The catalog requires valid credentials'
/** Where the reader had scrolled a page to when they went on from it. */
const leftAt = new WeakMap<OpdsFeed, number>()

function Cover({ client, publication }: { client: Client; publication: OpdsPublication }) {
  const [source, setSource] = useState<string>()
  const [near, setNear] = useState(typeof IntersectionObserver === 'undefined')
  const placeholder = useRef<HTMLDivElement>(null)
  const href = publication.coverHref
  useEffect(() => {
    if (near || !href || !placeholder.current) return
    // A long page asks only for the covers within about a screen of what is shown.
    const observer = new IntersectionObserver(entries => {
      if (entries.some(entry => entry.isIntersecting)) setNear(true)
    }, {rootMargin: '100% 0px'})
    observer.observe(placeholder.current)
    return () => observer.disconnect()
  }, [near, href])
  useEffect(() => {
    setSource(undefined)
    if (!href || !near) return
    const request = new AbortController()
    let objectUrl: string | undefined
    void client.cover(href, request.signal).then(blob => {
      if (request.signal.aborted) return
      objectUrl = URL.createObjectURL(blob)
      setSource(objectUrl)
    }).catch(() => undefined)
    return () => {
      request.abort()
      if (objectUrl) URL.revokeObjectURL(objectUrl)
    }
  }, [client, href, near])

  return source
    ? <img className="catalog-cover" src={source} alt="" />
    : <div ref={placeholder} className="catalog-cover catalog-cover-fallback" aria-hidden="true">{publication.title.slice(0, 1)}</div>
}

export function Catalog({
  queueReplica, queueCatalogId = '', queueBooks, queueTarget, onQueueTargetHandled,
  url, authorization, request, onAcquire, onImport, pdf, t = key => key, locale = 'en', apiRequest, aiAvailable,
  catalogAuthenticated, signInCatalog: signIn, signOutCatalog, signInOnError, children, focusHeading, onRead, session,
}: CatalogProps) {
  const restored = useRef(session?.current?.url === url && session.current.request === request &&
    session.current.authorization === authorization ? session.current : undefined).current
  const heading = useRef<HTMLHeadingElement>(null)
  useEffect(() => {
    if (focusHeading) heading.current?.focus()
  }, [focusHeading])
  const [feed, setFeed] = useState<OpdsFeed | undefined>(restored?.feed)
  // The catalog's home did not open, so the sign-in held back by `signInOnError` is offered.
  const [homeFailed, setHomeFailed] = useState(false)
  const signInCatalog = signInOnError && !homeFailed ? undefined : signIn
  const [latest, setLatest] = useState<OpdsFeed | undefined>(restored?.latest)
  const [client, setClient] = useState<Client>()
  const [trail, setTrail] = useState<OpdsFeed[]>(restored?.trail ?? [])
  const [searchLink, setSearchLink] = useState<OpdsSearch | undefined>(restored?.searchLink)
  const [query, setQuery] = useState(restored?.query ?? '')
  const [sort, setSort] = useState(restored?.sort ?? 'catalog')
  const languageFilter = feed && catalogLanguageFilter(url, feed.url)
  const [selected, setSelected] = useState<OpdsPublication | undefined>(restored?.selected)
  const [acquired, setAcquired] = useState<{ href: string; key?: string } | undefined>(restored?.acquired)
  const [error, setError] = useState('')
  const [loading, setLoading] = useState(false)
  // The page that did not open, for another try.
  const [unopened, setUnopened] = useState<{destination: Destination; history: OpdsFeed[]}>()
  const [rejected, setRejected] = useState(false)
  const rejectedId = useId()
  const password = useRef<HTMLInputElement>(null)
  useEffect(() => { if (rejected) password.current?.focus() }, [rejected])
  const [downloading, setDownloading] = useState(false)
  const [showCredentials, setShowCredentials] = useState(false)
  const [authenticating, setAuthenticating] = useState(false)
  const navigation = useRef<AbortController | null>(null)
  const acquisition = useRef<string | undefined>(undefined)
  const { stored, failed, save } = usePlanStorage(queueReplica)
  const plan = stored && stored.owner === queueReplica ? stored.value : undefined
  const label = queueLabels(locale)
  const {items, run, cancel} = useTransfers(queueReplica)
  const inLibrary = useMemo(() => ownership(queueBooks ?? []), [queueBooks])
  const [unresolved, setUnresolved] = useState('')
  const [adding, setAdding] = useState('')
  const editions = new Map(queueBooks?.flatMap(book =>
    book.opds_href && (book.catalog_id ?? '') === queueCatalogId ? [[book.opds_href, book.key] as const] : []))

  function queueAction(publication: OpdsPublication) {
    if (!plan) return null
    const pick = catalogPick(queueCatalogId, url, publication)
    const acquiredKey = acquired?.href === publication.epubHref ? acquired.key : undefined
    const key = acquiredKey && (!queueBooks || queueBooks.some(b => b.key === acquiredKey))
      ? acquiredKey : editions.get(publication.epubHref)
    if ((key && plan.queue.includes(key)) || plan.catalog?.some(item => item.id === pick.id)) {
      return <a className="catalog-queue-action" href="#/catalog/queue">{label('added')}</a>
    }
    return <button type="button" className="catalog-queue-action" disabled={!!adding || loading || downloading}
      onClick={async () => {
        setAdding(pick.id)
        try { await save(old => enqueuePublication(old, pick, key)) }
        finally { setAdding('') }
      }}>{label('add')}</button>
  }

  useEffect(() => {
    if (!queueTarget || !feed || loading || queueTarget.catalogId !== queueCatalogId) return
    const target = [...feed.publications, ...(latest?.publications ?? []), ...trail.flatMap(page => page.publications)]
      .find(publication => catalogPick(queueCatalogId, url, publication).id === queueTarget.id)
    // Only use URLs from this live catalog. After a reload, let the reader submit a new search.
    setSelected(target)
    setUnresolved(target ? '' : queueTarget.title)
    if (!target) setQuery(queueTarget.title)
    onQueueTargetHandled?.()
  }, [queueTarget, queueCatalogId, url, feed, trail, latest, loading, onQueueTargetHandled])

  /** `asked`: the reader did, so the page takes the focus when it opens. The first page opens by itself. */
  async function load(active: Client, destination: Destination, history: OpdsFeed[], asked = true) {
    navigation.current?.abort()
    const operation = new AbortController()
    navigation.current = operation
    let late = false
    const timeout = window.setTimeout(() => { late = true; operation.abort() }, CATALOG_TIMEOUT_MS)
    setUnopened({destination, history})
    setRejected(false)
    setLoading(true)
    setUnresolved('')
    setError('')
    setSelected(undefined)
    try {
      const result = 'href' in destination
        ? await active.feed(destination.href, operation.signal)
        : await active.search(destination.search, destination.query, operation.signal)
      operation.signal.throwIfAborted()
      clearTimeout(timeout)
      if (asked) landing.current = {top: 0}
      setUnopened(undefined)
      setFeed(result)
      const language = catalogLanguageFilter(url, result.url)
      if (language) setQuery(language.terms)
      setTrail(history)
      // A catalog home that only lists categories still shows its newest books.
      if (!history.length && !result.publications.length && result.latest) {
        void active.feed(result.latest, operation.signal)
          .then(recent => { if (!operation.signal.aborted) setLatest(recent) }, () => undefined)
      }
      if (result.search) setSearchLink(result.search)
    } catch (reason) {
      if (operation.signal.aborted && !late) return
      setError(late ? 'The catalog took too long to answer.' : reason instanceof Error ? reason.message : String(reason))
      if (!history.length) setHomeFailed(true)
    } finally {
      clearTimeout(timeout)
      if (!operation.signal.aborted || late) setLoading(false)
    }
  }

  function stopLoading() {
    navigation.current?.abort()
    setLoading(false)
    // With a page still shown there is nothing to try again.
    if (feed) setUnopened(undefined)
    heading.current?.focus({preventScroll: true})
  }

  // Where the next render puts the reader: at a book in the list, or else at the page's heading.
  const landing = useRef<{top?: number; book?: string} | undefined>(undefined)
  const opened = useRef<{top: number; book: string} | undefined>(undefined)
  const list = useRef<HTMLUListElement>(null)
  useLayoutEffect(() => {
    const target = landing.current
    if (!target) return
    landing.current = undefined
    const book = target.book && Array.from(list.current?.querySelectorAll<HTMLElement>('.catalog-book') ?? [])
      .find(button => button.dataset.book === target.book)
    ;(book || heading.current)?.focus({preventScroll: target.top !== undefined})
    if (target.top !== undefined) window.scrollTo(0, target.top)
  }, [feed, selected])

  function open(publication: OpdsPublication) {
    opened.current = {top: window.scrollY, book: publication.epubHref}
    setSelected(publication)
  }

  function close() {
    const book = selected?.epubHref
    landing.current = opened.current?.book === book ? opened.current : {book}
    setSelected(undefined)
  }

  useEffect(() => {
    if (!session) return
    session.current = {url, request, authorization, feed, latest, trail, searchLink, query, sort,
      selected, acquired, scroll: session.current?.scroll ?? 0}
  })
  useLayoutEffect(() => {
    if (!restored?.scroll) return
    const frame = requestAnimationFrame(() => window.scrollTo(0, restored.scroll))
    return () => cancelAnimationFrame(frame)
  }, [restored])
  useEffect(() => () => {
    if (session?.current) session.current.scroll = window.scrollY
  }, [session])
  useEffect(() => {
    // A download outlives this page, but not the address or login it was started with.
    if (acquisition.current) cancel(acquisition.current)
    acquisition.current = undefined
    if (restored) {
      setClient(makeCatalogClient({url, authorization, request}))
      return () => navigation.current?.abort()
    }
    setFeed(undefined)
    setLatest(undefined)
    setClient(undefined)
    setTrail([])
    setSearchLink(undefined)
    setQuery('')
    setSelected(undefined)
    setAcquired(undefined)
    setDownloading(false)
    setError('')
    setHomeFailed(false)
    setUnopened(undefined)
    setRejected(false)
    setLoading(false)
    try {
      const active = makeCatalogClient({ url, authorization, request })
      setClient(active)
      void load(active, { href: url }, [], false)
    } catch (reason) {
      setError(reason instanceof Error ? reason.message : String(reason))
    }
    return () => navigation.current?.abort()
  }, [url, authorization, request])

  function goOn(destination: Destination) {
    if (!client || !feed) return
    leftAt.set(feed, window.scrollY)
    void load(client, destination, [...trail, feed])
  }

  function navigate(href: string) {
    goOn({ href })
  }

  function back() {
    const prior = trail.at(-1)
    if (!prior) return
    landing.current = {top: leftAt.get(prior) ?? 0}
    setUnopened(undefined)
    setSelected(undefined)
    setFeed(prior)
    const language = catalogLanguageFilter(url, prior.url)
    if (language) setQuery(language.terms)
    setTrail(trail.slice(0, -1))
    setError('')
  }

  function search(event: FormEvent) {
    event.preventDefault()
    if (!client || !feed || !query.trim()) return
    if (languageFilter) {
      navigate(languageFilter.destination(languageFilter.code, query))
    } else if (searchLink) {
      goOn({ search: searchLink, query: query.trim() })
    }
  }

  async function connect(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    if (!signInCatalog || authenticating) return
    const form = event.currentTarget
    const data = new FormData(form)
    setAuthenticating(true)
    setRejected(false)
    setError('')
    try {
      await signInCatalog(String(data.get('catalogUsername') ?? ''), String(data.get('catalogPassword') ?? ''), url)
      form.reset()
      setShowCredentials(false)
    } catch (reason) {
      const message = reason instanceof Error ? reason.message : String(reason)
      setError(message)
      setRejected(message === CREDENTIALS)
    } finally {
      setAuthenticating(false)
    }
  }

  async function acquire(publication: OpdsPublication) {
    if (!client || acquisition.current) return
    const pick = catalogPick(queueCatalogId, url, publication)
    acquisition.current = pick.id
    setDownloading(true)
    setError('')
    try {
      await run(pick.id, publication.title, async ({signal, progress}) => {
        progress(0)
        const blob = await client.acquire(publication.epubHref, signal, progress)
        // The catalog's cover stands in for books that carry none inside the EPUB.
        const cover = publication.coverHref
          ? await client.cover(publication.coverHref, signal).catch(() => undefined)
          : undefined
        signal.throwIfAborted()
        progress()
        const key = await onAcquire(blob, publication, cover)
        if (key && queueReplica) {
          // Do not re-add a book the reader removed while the download was running.
          await save(old => old.catalog?.some(item => item.id === pick.id) ? enqueuePublication(old, pick, key) : old)
        }
        if (acquisition.current === pick.id) setAcquired({ href: publication.epubHref, key: key || undefined })
        return key
      })
    } finally {
      if (acquisition.current === pick.id) {
        acquisition.current = undefined
        setDownloading(false)
      }
    }
  }

  const needsSignIn = !feed && !catalogAuthenticated && !!signInCatalog &&
    error === CREDENTIALS
  useEffect(() => {
    if (needsSignIn) setShowCredentials(true)
  }, [needsSignIn])
  const current = selected && items[catalogPick(queueCatalogId, url, selected).id]
  const owned = selected && inLibrary(queueCatalogId, selected)
  const acquiredHere = selected && acquired?.href === selected.epubHref
  const openKey = owned?.hasDownload ? owned.key : acquiredHere && (!queueBooks || queueBooks.some(b =>
    b.key === acquired?.key && b.hasDownload)) ? acquired?.key : undefined
  // An ISBN may be shared by different files. Allow an explicit import unless the source matches.
  const done = acquiredHere ? !!openKey || !acquired?.key : !!(openKey && selected && editions.get(selected.epubHref) === openKey)
  const inFlight = downloading || current?.busy
  // Cancel goes away with the download it stops, so the focus returns to the button that started it.
  const download = useRef<HTMLButtonElement>(null)
  const cancelled = useRef(false)
  useEffect(() => {
    if (inFlight || !cancelled.current) return
    cancelled.current = false
    download.current?.focus()
  }, [inFlight])

  const home = !trail.length && !feed?.publications.length && latest?.publications.length ? latest : undefined
  const publications = home ? home.publications.slice(0, 12) : [...(feed?.publications ?? [])]
  if (sort === 'title') publications.sort((a, b) => a.title.localeCompare(b.title))
  if (sort === 'author') publications.sort((a, b) =>
    (a.authors[0] ?? '').localeCompare(b.authors[0] ?? '') || a.title.localeCompare(b.title))

  const facetGroups = new Map<string | null, OpdsFacet[]>()
  for (const facet of feed?.facets ?? []) {
    const group = facetGroups.get(facet.group)
    if (group) group.push(facet)
    else facetGroups.set(facet.group, [facet])
  }
  const filtersDisabled = loading || downloading

  return <section className="catalog">
    <header className="catalog-header">
      <h1 ref={heading} tabIndex={-1}>{feed?.title || t('Catalog')}</h1>
      <div className="catalog-actions">
        {trail.length > 0 && <button type="button" onClick={back} disabled={loading || downloading}>{t('Back')}</button>}
        {catalogAuthenticated && signOutCatalog &&
          <button type="button" onClick={signOutCatalog} disabled={downloading}>{t('Sign out of catalog')}</button>}
        {!catalogAuthenticated && signInCatalog && !needsSignIn &&
          <button type="button" onClick={() => setShowCredentials(open => !open)} aria-expanded={showCredentials}>
            {t('Catalog sign-in')}
          </button>}
        {onImport && <button type="button" onClick={onImport}>{t(pdf ? 'Import EPUB or PDF' : 'Import EPUB')}</button>}
      </div>
    </header>
    {children}
    {needsSignIn && <p>{t('Sign in to browse this catalog.')}</p>}
    {showCredentials && signInCatalog && <form className="catalog-credentials" onSubmit={connect}>
      <label>{t('Catalog username')} <input name="catalogUsername" autoComplete="username" required autoFocus /></label>
      <label>{t('Catalog password')} <input name="catalogPassword" type="password" autoComplete="current-password" required
        ref={password} aria-invalid={rejected || undefined} aria-describedby={rejected ? rejectedId : undefined} /></label>
      {rejected && <p role="alert" id={rejectedId}>{t(CREDENTIALS)}</p>}
      <button type="submit" className="primary" disabled={authenticating}>{t(authenticating ? 'Signing in…' : 'Catalog sign-in')}</button>
    </form>}
    {failed && <p role="alert">{t('shelf.unavailable')}</p>}
    {unresolved && <p role="status">{label('find')} · {unresolved}</p>}
    {error && !needsSignIn && !rejected && <p role="alert">{t(error)}</p>}
    {loading && <div className="catalog-actions">
      <p role="status">{t('Loading catalog…')}</p>
      <button type="button" onClick={stopLoading}>{t('Cancel')}</button>
    </div>}
    {!loading && !authenticating && unopened && !needsSignIn && client &&
      <button type="button" onClick={() => void load(client, unopened.destination, unopened.history)}>{t('Retry')}</button>}
    {(searchLink || languageFilter) && <form className="catalog-actions catalog-search" onSubmit={search}>
      <input type="search" aria-label={t('Search catalog')} placeholder={t('Search catalog')} value={query}
        onChange={event => setQuery(event.target.value)} />
      <button type="submit" disabled={loading || downloading || !query.trim()}>{t('Search')}</button>
    </form>}
    {!selected && (languageFilter || facetGroups.size > 0) && <div className="catalog-actions">
      {languageFilter && <FacetSelect label={t('Language')} options={languageFilter.options(locale, t('All languages'))}
        placeholder={t('Choose a filter')} disabled={filtersDisabled} onSelect={navigate} />}
      {[...facetGroups].map(([group, options]) => <FacetSelect key={group ?? ''} label={group ?? t('Filters')}
        placeholder={t('Choose a filter')} options={options} disabled={filtersDisabled} onSelect={navigate} />)}
    </div>}
    {client && <CatalogDiagnostics client={client} t={t} />}
    {!!feed?.unsupportedAcquisitions && <p>{t('Some entries offer no supported plain EPUB download.')}</p>}
    {client && selected && <article className="catalog-details" aria-label={selected.title}>
      <Cover client={client} publication={selected} />
      <div className="catalog-summary">
        <h2>{selected.title}</h2>
        {selected.authors.length > 0 && <p>{selected.authors.join(', ')}</p>}
        <p className="hint">{[discoveryLabels(locale)('epub'), selected.language, selected.year, normalizeIsbn(selected.metadataId),
          owned && t('In your library')].filter(Boolean).join(' · ')}</p>
        {current?.error && <p role="alert">{t(current.error)}</p>}
        {selected.description && <p>{selected.description}</p>}
        <div className="catalog-actions">
          <button ref={download} type="button" className={done ? undefined : 'primary'} onClick={() => void acquire(selected)}
            disabled={inFlight || !!adding || !!done}>
            {inFlight ? t('Downloading…') + (current ? progressText(current, locale) : '') : t(done ? owned?.hasDownload ? 'Available offline' : 'Download complete' : 'Download EPUB')}
          </button>
          {current?.progress && <button type="button" onClick={() => {
            cancelled.current = true
            cancel(catalogPick(queueCatalogId, url, selected).id)
          }}>{t('Cancel')}</button>}
          {queueAction(selected)}
          {owned && !openKey && <a className="button" href={'#/book/' + encodeURIComponent(owned.key)}>{t('Open in library')}</a>}
          {openKey && <>
            <a className="button primary" href={'#/read/' + encodeURIComponent(openKey)} onClick={event => {
              if (onRead) { event.preventDefault(); onRead(openKey) }
            }}>{t('Read now')}</a>
            <a className="button" href={'#/book/' + encodeURIComponent(openKey)}>{t('Open in library')}</a>
          </>}
          <button type="button" onClick={close} disabled={downloading}>{t('Close details')}</button>
        </div>
      </div>
      {aiAvailable && apiRequest && <InsightPanel t={t} request={apiRequest} aiAvailable
        identity={{ ...catalogInsightIdentity(selected.epubHref, selected.metadataId), calibre_book_id: selected.calibreBookId }}
        metadata={{ title: selected.title, author: selected.authors.join(', '), description: selected.description }} />}
    </article>}
    {!selected && feed && <>
      {home && <div className="catalog-heading">
        <h2>{t('Recently added')}</h2>
        <button type="button" onClick={() => navigate(home.url)} disabled={loading}>{t('Show all')}</button>
      </div>}
      {!home && publications.length > 0 && <label>{t('Sort by')} <select value={sort} onChange={event => setSort(event.target.value)}>
        <option value="catalog">{t('Catalog order')}</option>
        <option value="title">{t('Title')}</option>
        <option value="author">{t('Author')}</option>
      </select></label>}
      {client && publications.length > 0 && <ul ref={list} className="catalog-publications">
        {publications.map(book => <li key={book.epubHref}>
          <button type="button" className="catalog-book" data-book={book.epubHref} onClick={() => open(book)} disabled={loading}>
            <Cover client={client} publication={book} />
            <span className="who">
              <strong>{book.title}</strong>{book.group && <small>{book.group}</small>}
              {book.authors.length > 0 && <small>{book.authors.join(', ')}</small>}
              {book.language && <small>{book.language}</small>}
              {inLibrary(queueCatalogId, book) && <small>{t('In your library')}</small>}
            </span>
          </button>
          {queueAction(book)}
        </li>)}
      </ul>}
      {home && feed.navigation.length > 0 && <h2>{t('Browse')}</h2>}
      {feed.navigation.length > 0 && <ul className="catalog-navigation">
        {feed.navigation.map(link => <li key={link.href}>
          <button type="button" disabled={loading} onClick={() => navigate(link.href)}>{link.title}</button>
        </li>)}
      </ul>}
      {!feed.navigation.length && !publications.length && <p>{t('No EPUB books in this feed.')}</p>}
      {(feed.previous || feed.next) && <nav className="catalog-actions" aria-label={t('Catalog pages')}>
        {feed.previous && <button type="button" onClick={() => navigate(feed.previous!)} disabled={loading}>{t('Previous page')}</button>}
        {feed.next && <button type="button" onClick={() => navigate(feed.next!)} disabled={loading}>{t('Next page')}</button>}
      </nav>}
    </>}
  </section>
}

function FacetSelect({ label, options, placeholder, disabled, onSelect }: {
  label: string
  options: OpdsFacet[]
  placeholder: string
  disabled: boolean
  onSelect: (href: string) => void
}) {
  const active = options.findIndex(option => option.active)
  return <label>{label} <select value={active === -1 ? '' : String(active)} disabled={disabled}
    onChange={event => onSelect(options[Number(event.target.value)].href)}>
    {active === -1 && <option value="" disabled>{placeholder}</option>}
    {options.map((option, index) => <option key={option.href + option.title} value={index}>{option.title}</option>)}
  </select></label>
}

export default Catalog
