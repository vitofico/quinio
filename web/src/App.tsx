import {
  lazy,
  Suspense,
  useCallback,
  useEffect,
  useLayoutEffect,
  useMemo,
  useRef,
  useState,
  type ReactNode,
} from 'react'
import { ShellTools, useStartPage, useScrollMemory, SyncSummary } from './ShellTools'
import { type ShelfShortcut, usePlanStorage } from './ReadingLists'
const Home = lazy(() => import('./Home'))
import { useAccount, AccountSettings, type AccountState } from './account'
import {
  openReplica,
  bookDocument,
  type Highlight,
  type Progress,
  type LocalBook,
  type Replica,
  type ShelfBook,
} from './data'
import { openEpub, type Epub } from './books/epub'
import type { SearchCatalog } from './books/MultiCatalogSearch'
import { catalogAddress, makeCatalogClient } from './books/opds'
import type { CatalogSession } from './books/Catalog'
import {
  distinctSaved,
  listSavedCatalogs,
  needsLogin,
  savedCatalogHome,
  savedCatalogRequest,
  shownEntry,
  type SavedCatalog,
} from './books/saved'
import { BackgroundPicker, Setting, ThemePicker, sectionFor, useVersion } from './settings/Settings'
import { ServerBooks, StorageSettings, removableDownloads } from './settings/Storage'
import { downloadHosted, joining, keepFailed, keepOnServer, keepsOnItsOwn, removeFromServer } from './books/hosted'
import { readBackgroundStyle, readThemeChoice, resolveTheme, type BackgroundStyle, type ThemeChoice } from './settings/theme'
import { EditionComparison } from './ReadingLists'
import { GuestImport, GuestPrompt } from './GuestImport'
import { authors, findProgress, indexProgress, Shelf, shelfFilters, shelfSortOrders } from './Shelf'
import { useReplica } from './useReplica'
import { useOfflineStatus } from './offlineStatus'
import noticesUrl from './legal/notices.txt?url'
import { languages, preferredLanguage } from './locales'
import { messages } from './messages'
import { catalogInsightIdentity, promotePreview } from './discovery/api'
import { missingProvider, useAiState } from './discovery/aiState'
import { useTaste } from './discovery/useTaste'
import { useRatingPrompt } from './discovery/useRatingPrompt'
import { useReadingActivitySync } from './discovery/useReadingActivitySync'
import { bookIdentity, fetchCover, fillDetails } from './details'
import { ConversionList, useConversions } from './Conversions'
import { isPdf } from './convert'
import { saveEpubCopy } from './books/download'
import { importBook, importBatch, importFailure, publicAcquisition, type ImportOutcome, type ImportOptions } from './books/import'
import { useHostingConsent } from './settings/useHostingConsent'
import { allowsBasic, allowsNative } from './account/useAccount'
import { Welcome } from './Welcome'
import { Icon, type IconName } from './icons'
import { BookDetails } from './BookDetails'
import { Mark } from './Mark'
import { Menu } from './Menu'
import { ask } from './ask'
import { ErrorBoundary } from './ErrorBoundary'
import { Splash } from './Splash'
import { sharesIdentifier } from './discovery/books'

const MultiCatalogSearch = lazy(() => import('./books/MultiCatalogSearch').then(m => ({ default: m.MultiCatalogSearch })))
const SettingsPage = lazy(() => import('./settings/SettingsPage'))
const ReadingQueue = lazy(() => import('./ReadingQueue').then(m => ({ default: m.ReadingQueue })))
const ServerShelf = lazy(() => import('./ServerShelf'))
// A first visit may go offline before the service worker controls the page.
// Keep the core book actions available and resume optional panels on reconnect.
async function optionalPanel<T>(load: () => Promise<T>) {
  if (!navigator.onLine && !navigator.serviceWorker?.controller) {
    await new Promise<void>(resolve => window.addEventListener('online', () => resolve(), { once: true }))
  }
  return load()
}

const TidyDetails = lazy(() => optionalPanel(() => import('./TidyDetails')).then(m => ({default: m.TidyDetails})))

const BookRating = lazy(() => optionalPanel(() => import('./discovery/TasteUi')).then(m => ({default: m.BookRating})))
const TasteProfile = lazy(() => import('./discovery/TasteUi').then(m => ({default: m.TasteProfile})))
const DetailsHistory = lazy(() => import('./DetailsHistory').then(m => ({default: m.DetailsHistory})))
const DataResidency = lazy(() => import('./settings/DataResidency').then(m => ({default: m.DataResidency})))
const ReadingDefaults = lazy(() => import('./settings/ReadingDefaults').then(m => ({default: m.ReadingDefaults})))
const SavedCatalogs = lazy(() => import('./settings/SavedCatalogs').then(m => ({default: m.SavedCatalogs})))
const OpenCatalogs = lazy(() => import('./books/OpenCatalogsPanel').then(m => ({default: m.OpenCatalogs})))
const RemoveSavedCatalog = lazy(() => import('./books/RemoveSavedCatalog').then(m => ({default: m.RemoveSavedCatalog})))
const Passages = lazy(() => import('./Passages').then(m => ({default: m.Passages})))
const Reader = lazy(() => import('./reader/Reader'))
const Catalog = lazy(() => import('./books/Catalog'))
const Discovery = lazy(() =>
  import('./discovery').then((m) => ({ default: m.DiscoveryPanel })),
)
const AiSettings = lazy(() =>
  import('./discovery').then((m) => ({ default: m.AiSettingsPanel })),
)
const Insights = lazy(() =>
  import('./discovery').then((m) => ({ default: m.InsightPanel })),
)
const sections = ['Library', 'Catalog', 'Profile', 'Settings']
const sectionIcons: Record<string, IconName> = {
  Library: 'library',
  Catalog: 'catalog',
  Profile: 'profile',
  Settings: 'settings',
}
const href = (section: string, id?: string) =>
  '#/' + section.toLowerCase() + (id ? '/' + encodeURIComponent(id) : '')
const go = (section: string, id?: string) => {
  location.hash = href(section, id)
}

/** The server's own catalog, named for its chip. */
function catalogLabel(url: string, t: (key: string) => string, withPath = false) {
  try {
    const parsed = new URL(url, location.origin)
    if (withPath) return parsed.host + parsed.pathname.replace(/\/+$/, '')
    return parsed.origin === location.origin ? t('This server') : parsed.host
  } catch {
    return t('Catalog')
  }
}
function getRoute() {
  const [view, encoded = ''] = location.hash
    .replace(/^#\/?/, '')
    .split('/')
  let id = ''
  try {
    id = decodeURIComponent(encoded)
  } catch {
    /* invalid URL */
  }
  return { view: view || 'home', id }
}
function stored(key: string) {
  try {
    return localStorage.getItem('quire-ui:' + key)
  } catch {
    return null
  }
}
function store(key: string, value: string | null) {
  try {
    if (value === null) localStorage.removeItem('quire-ui:' + key)
    else localStorage.setItem('quire-ui:' + key, value)
  } catch {
    /* private mode */
  }
}
function useOption(key: string, initial: string) {
  const [value, set] = useState(() => stored(key) ?? initial)
  return [
    value,
    (next: string) => {
      set(next)
      store(key, next)
    },
  ] as const
}
const english = (key:string) => Object.hasOwn(messages,key) ? messages[key][0] : key
function usePreferences() {
  const [lang, setLang] = useOption(
    'language',
    preferredLanguage(navigator.languages),
  )
  // The other four translations are available offline, but English needs only the stable message IDs.
  const initialLanguage = useRef(lang)
  const [locales, setLocales] = useState<typeof import('./language') | null>()
  useEffect(() => {
    if (lang === 'en' || locales) return
    const load = () => { void import('./language').then(setLocales, () => setLocales(null)) }
    load()
    window.addEventListener('online',load)
    return () => window.removeEventListener('online',load)
  }, [lang, locales])
  const [theme, chooseTheme] = useState(() => readThemeChoice(stored))
  const [deviceDark, setDeviceDark] = useState(() => matchMedia('(prefers-color-scheme: dark)').matches)
  const [art, chooseBackground] = useState(() => readBackgroundStyle(stored('art')))
  const setArt = (style: BackgroundStyle) => {
    chooseBackground(style)
    store('art', style)
  }
  const setTheme = (next: ThemeChoice) => {
    chooseTheme(next)
    store('theme-mode', next.mode)
    store('theme-family', next.family)
    store('theme-light', null)
    store('theme-dark', null)
    store('theme', null)
  }
  useEffect(() => {
    document.documentElement.lang = lang
  }, [lang])
  useLayoutEffect(() => {
    const media = matchMedia('(prefers-color-scheme: dark)')
    const update = () => setDeviceDark(media.matches)
    update()
    media.addEventListener('change', update)
    return () => media.removeEventListener('change', update)
  }, [])
  // Keep the shell and browser chrome in sync with the same mode as the theme previews.
  useLayoutEffect(() => {
    const root = document.documentElement
    root.dataset.theme = resolveTheme(theme, deviceDark)
    document
      .querySelector('meta[name=theme-color]')
      ?.setAttribute('content', getComputedStyle(root).getPropertyValue('--paper').trim())
  }, [theme, deviceDark])
  return { lang, setLang, theme, deviceDark, setTheme, art, setArt, t: lang === 'en' ? english : locales?.translator(lang) ?? english, waiting: initialLanguage.current !== 'en' && locales === undefined }
}
type Preferences = ReturnType<typeof usePreferences>
export default function App() {
  const account = useAccount()
  const prefs = usePreferences()
  const [guest, setGuest] = useOption('guest', '')
  const { active, bootstrap, status } = account
  const signInOffered = allowsBasic(bootstrap) || allowsNative(bootstrap)
  const guestAllowed = bootstrap?.guestReading !== false
  // Wait for the server's answer so a signed-in reader never sees the front door flash by.
  if (prefs.waiting || (status === 'loading' && active.mode !== 'connected'))
    return <Splash t={prefs.t} />
  if (signInOffered && active.mode !== 'connected' && !(guestAllowed && guest === 'yes'))
    return (
      <ErrorBoundary t={prefs.t}>
        <Welcome
          account={account}
          artwork={prefs.art}
          t={prefs.t}
          readAsGuest={guestAllowed ? () => setGuest('yes') : undefined}
        />
      </ErrorBoundary>
    )
  return (
    <ErrorBoundary t={prefs.t}>
      <Workspace
        key={active.namespace}
        account={account}
        prefs={prefs}
        signIn={signInOffered ? () => setGuest('') : undefined}
      />
    </ErrorBoundary>
  )
}
function Workspace({
  account,
  prefs,
  signIn,
}: {
  account: AccountState
  prefs: Preferences
  signIn?: () => void
}) {
  const { active, bootstrap } = account
  const [route, setRoute] = useState(getRoute),
    [notice, setNotice] = useState(''),
    [working, setWorking] = useState(false)
  const previousRoute = useRef(route)
  const main = useRef<HTMLElement>(null)
  const [savedShelfFilter, setShelfFilter] = useOption('shelf-filter', shelfFilters[0])
  const [savedShelfSort, setShelfSort] = useOption('shelf-sort', shelfSortOrders[0])
  const [collapsed, setCollapsed] = useOption('compact-nav', '')
  const [shortcut, setShortcut] = useState<ShelfShortcut>()
  const [catalogQuery, setCatalogQuery] = useState('')
  const [savedShelfView, setShelfView] = useOption('shelf-view', 'cover')
  const { lang, setLang, theme, deviceDark, setTheme, art, setArt, t } = prefs
  const report = useCallback((s: string, replaces?: string) =>
    setNotice((shown) => replaces === undefined || shown === replaces ? s : shown), [])
  const { update } = useOfflineStatus(),
    [updateSeen, setUpdateSeen] = useState(false)
  const syncEnabled =
    active.mode === 'connected' &&
    (active.capabilities?.progress_metadata_sync ?? bootstrap?.sync ?? false)
  const transport = syncEnabled ? active.request : undefined
  // Books kept on the server: only beside sync, which says which book each file is.
  const hosting = syncEnabled && active.capabilities?.book_hosting === true ? active.request : undefined
  const { replica, storage, snapshot, sync, busy, syncStatus, unavailable: storageUnavailable } = useReplica(
    active.namespace,
    transport,
    report,
    syncEnabled,
    route.view === 'library' || route.view === 'home' || route.view === 'book',
  )
  const {stored: plan} = usePlanStorage(replica ?? undefined)
  const lists = plan?.owner === replica ? plan.value : undefined
  const [startPage, setStartPage] = useStartPage(replica, route, snapshot.books, report)
  useScrollMemory(route)
  useEffect(() => { if (route.view !== 'catalog') setCatalogQuery('') }, [route.view])
  const [keepNew, setKeepNew, consentReady] = useHostingConsent(replica, report)
  const [reviewLocation, setReviewLocation] = useState<{book: string; locator: string}>()
  const [reviewDetailsFirst, setReviewDetailsFirst] = useState(true)
  const [reviewDetailsReady, setReviewDetailsReady] = useState(false)
  useEffect(() => {
    let live = true
    setReviewDetailsReady(false)
    void replica?.getPreference<boolean>('review-details-first').then(value => { if (live) {setReviewDetailsFirst(value === true); setReviewDetailsReady(true)} })
      .catch(() => { if (live) report('Storage is unavailable.') })
    return () => { live = false }
  }, [replica])
  const readingSync = useReadingActivitySync(replica, transport)
  const taste = useTaste(replica, snapshot, transport, readingSync.snapshot?.sessions, route.view === 'read')
  const prompt = useRatingPrompt(replica, report)
  const completed = taste.ready && prompt.pending && !taste.ratings.has(prompt.pending)
    ? snapshot.books.find(b => b.key === prompt.pending) : undefined
  const [openFailed, setOpenFailed] = useState(false),
    [openAttempt, setOpenAttempt] = useState(0)
  const [epub, setEpub] = useState<Epub>(),
    [jump, setJump] = useState<Highlight>()
  const [catalogOverride, setCatalogOverride] = useState(''),
    [catalogDraft, setCatalogDraft] = useState('')
  const catalogUrl =
    active.catalogUrl || catalogOverride || bootstrap?.catalogUrl || ''
  // Catalogs saved to the Quinio account. The browser cannot reach them
  // itself, so it browses them only when the server fetches for it.
  const savedListed =
    active.mode === 'connected' &&
    active.identity?.backend === 'native' &&
    bootstrap?.catalogSync === true &&
    !!active.request
  const savedBrowsable = savedListed && bootstrap?.catalogProxy === true
  const [saved, setSaved] = useState<SavedCatalog[]>([]),
    [chosenCatalog, setChosenCatalog] = useState(''),
    // The account whose list has answered once (or failed to).
    [savedOf, setSavedOf] = useState<unknown>()
  const [queueTarget, setQueueTarget] = useState<{id: string; catalogId: string; title: string}>()
  const [catalogSource, setCatalogSource] = useState('')
  const viewingCatalog = route.view === 'catalog'
  useEffect(() => {
    if (!replica) return
    let live = true
    if (viewingCatalog) {
      const source = route.id === 'queue' || route.id === 'server' ? route.id : ''
      setCatalogSource(source)
      void replica.setPreference('catalog-source', source).catch(() => undefined)
      if (source) setQueueTarget(undefined)
    } else {
      setQueueTarget(undefined)
      void replica.getPreference<string>('catalog-source').then(value => {
        if (live && (value === 'queue' || value === 'server')) setCatalogSource(value)
      }).catch(() => undefined)
    }
    return () => { live = false }
  }, [replica, viewingCatalog, route.id])
  // Settings lists them too.
  const listingCatalogs = viewingCatalog || route.view === 'settings' ? route.view : ''
  useEffect(() => {
    if (!savedListed || !active.request) {
      setSaved([])
      return
    }
    // Asked again each time the catalog view opens, so a catalog added on a
    // phone shows up. A failed refresh keeps the list already shown.
    const stop = new AbortController()
    const request = active.request
    listSavedCatalogs(request, stop.signal).then(
      (list) => {
        setSaved(list)
        setSavedOf(() => request)
      },
      () => {
        if (!stop.signal.aborted) setSavedOf(() => request)
      },
    )
    return () => stop.abort()
  }, [savedListed, active.request, listingCatalogs])
  // The server's catalog can also be saved to the account, as the Android app
  // does with its Calibre login. It is one catalog: one chip, browsed through
  // that saved copy, which holds the login, unless the reader signed in here.
  const serverCatalogShown =
    !!catalogUrl &&
    !!bootstrap?.catalogUrl &&
    new URL(catalogUrl, location.origin).href ===
      new URL(bootstrap.catalogUrl, location.origin).href
  const serverCopy =
    savedBrowsable && serverCatalogShown && !active.catalogRequest
      ? saved.find((c) => c.server_catalog && !c.needs_login && c.has_login)
      : undefined
  const catalogRequest = useMemo(
    () =>
      active.catalogRequest ??
      (serverCopy && active.request
        ? savedCatalogRequest(active.request, serverCopy)
        : undefined),
    [active.catalogRequest, active.request, serverCopy?.id, serverCopy?.host],
  )
  // Until the list answers, the server's catalog may yet turn out to be saved with its login.
  const savedReady = !savedListed || savedOf === active.request
  const distinct = distinctSaved(saved, serverCatalogShown)
  const chosen = shownEntry(saved, chosenCatalog, serverCatalogShown)
  const activeSaved = savedBrowsable
    ? (distinct.find((c) => c.id === chosen) ?? (catalogUrl ? undefined : distinct[0]))
    : undefined
  const savedRequest = useMemo(
    () =>
      activeSaved && active.request
        ? savedCatalogRequest(active.request, activeSaved)
        : undefined,
    // A refreshed list is new objects: only a different catalog needs a new client.
    [active.request, activeSaved?.id, activeSaved?.host],
  )
  // On a phone the chips scroll sideways: keep the chosen one in sight.
  const switcherRef = useRef<HTMLDivElement>(null)
  useEffect(() => {
    switcherRef.current
      ?.querySelector('[aria-pressed="true"]')
      ?.scrollIntoView({ block: 'nearest', inline: 'nearest' })
  }, [activeSaved?.id, viewingCatalog])
  // After adding an open catalog, focus moves to the catalog it opened.
  const [focusCatalog, setFocusCatalog] = useState('')
  const chooseCatalog = (id: string) => {
    setQueueTarget(undefined)
    setChosenCatalog(id)
    setFocusCatalog('')
    replica?.setPreference('savedCatalog', id).catch(() => undefined)
  }
  /** The catalog to download `b` from again: the saved one it came from, or the server's own. */
  const catalogFor = (b: LocalBook) => {
    if (!b.opds_href) return
    try {
      if (b.catalog_id) {
        const c = saved.find((item) => item.id === b.catalog_id)
        return c && savedBrowsable && !c.needs_login && active.request
          ? makeCatalogClient({
              url: savedCatalogHome(c),
              request: savedCatalogRequest(active.request, c),
            })
          : undefined
      }
      return catalogUrl && savedReady
        ? makeCatalogClient({ url: catalogUrl, request: catalogRequest })
        : undefined
    } catch {
      return undefined
    }
  }
  const [drag, setDrag] = useState(false)
  // Books synced from another device carry no cover. Ask the catalog once per visit and keep the answer.
  const coverless = useRef(new Set<string>())
  const [catalogChecked, setCatalogChecked] = useState(0)
  const [catalogRetry, setCatalogRetry] = useState(0)
  const awaitsCatalogCover = (b: ShelfBook) =>
    !!catalogUrl &&
    savedReady &&
    !!b.opds_href &&
    !b.catalog_id &&
    !(b.cover instanceof Blob) &&
    !coverless.current.has(b.key)
  // The books change with every cover stored: one loop reads the newest list and runs to the end.
  const latestBooks = useRef(snapshot.books)
  latestBooks.current = snapshot.books
  const coversMissing = snapshot.books.some(awaitsCatalogCover)
  useEffect(() => {
    if (!replica || !coversMissing) return
    const stop = new AbortController()
    let retry: number | undefined
    void (async () => {
      const catalog = makeCatalogClient({ url: catalogUrl, request: catalogRequest })
      while (!stop.signal.aborted) {
        const b = latestBooks.current.find(awaitsCatalogCover)
        if (!b) {
          // Books the catalog has no cover for can now be looked up.
          setCatalogChecked((n) => n + 1)
          return
        }
        try {
          const cover = await catalog.coverOf(b.title, b.opds_href!, stop.signal)
          if (stop.signal.aborted) return
          coverless.current.add(b.key)
          if (cover) await replica.setCatalogCover(b.key, cover)
        } catch {
          // Catalog offline or not signed in: ask again in a minute.
          if (!stop.signal.aborted) retry = window.setTimeout(() => setCatalogRetry((n) => n + 1), 60_000)
          return
        }
      }
    })()
    return () => {
      stop.abort()
      window.clearTimeout(retry)
    }
  }, [replica, coversMissing, catalogUrl, catalogRequest, savedReady, catalogRetry, catalogChecked])
  const file = useRef<HTMLInputElement>(null),
    target = useRef<string | undefined>(undefined),
    alive = useRef(true)
  const book = snapshot.books.find((b) => b.key === route.id)
  const sourceBook = useMemo(() => book && {...book, displayEdits: undefined}, [book])
  const current = book && findProgress(book, snapshot.progress, snapshot.isolatedEditions)
  const editionConflict = book?.editionConflict
  const aiAvailable = bootstrap?.aiAvailable === true && !!active.request
  // Finding and tidying details, and thinking through highlights, need the
  // server's feature and the reader's AI opt-in.
  const { settings: ai } = useAiState(active.request, aiAvailable)
  const aiReady =
    ai?.config.configured && ai.preferences.ai_enabled && !missingProvider(ai.config, ai.preferences)
  const detailsRequest =
    aiReady && ai.preferences.permissions?.metadata !== false && ai.config.details_supported && active.capabilities?.book_details !== false
      ? active.request
      : undefined
  const discussLimits = aiReady && ai.preferences.permissions?.discussion !== false && ai.config.highlights_discuss ? ai.config.highlights_discuss_limits : undefined
  const discuss = discussLimits && active.request ? { request: active.request, limits: discussLimits } : undefined
  const detailsFor =
    route.view === 'book' ? (book ? [book] : []) : route.view === 'library' ? snapshot.books : []
  useEffect(() => {
    if (!replica || !detailsRequest || reviewDetailsFirst) return
    // Wait for a catalog's own cover before asking for one to be found or drawn.
    const fill = () =>
      fillDetails(replica, detailsRequest, detailsFor.filter((b) => !awaitsCatalogCover(b)), route.view === 'book')
    const stop = fill()
    window.addEventListener('online', fill)
    return () => {
      stop()
      window.removeEventListener('online', fill)
    }
  }, [replica, detailsRequest, snapshot.books, route.view, route.id, catalogChecked, reviewDetailsFirst])
  const loadCover = useCallback(
    async (key: string, shared?: string) => shared && active.request
      ? replica?.getSharedCover(key, shared, (url, signal) => fetchCover(active.request!, url, signal))
      : shared ? undefined : replica?.getFoundCover(key),
    [replica, active.request],
  )
  const passages = snapshot.highlights.filter((h) => !h.deleted_at)
  useEffect(() => {
    alive.current = true
    return () => {
      alive.current = false
    }
  }, [])
  useEffect(() => {
    const onHash = () => {
      setRoute(getRoute())
      setNotice('')
    }
    window.addEventListener('hashchange', onHash)
    return () => window.removeEventListener('hashchange', onHash)
  }, [])
  const section = route.view === 'home' ? 'home.title' : route.view === 'discover' ? 'Discover' :
    route.view === 'book' || route.view === 'read'
      ? 'Library'
      : (sections.find((name) => name.toLowerCase() === route.view) ??
        'Library')
  const pageTitle =
    (route.view === 'book' || route.view === 'read') && book
      ? book.title
      : route.view === 'highlights' ? t('Notebook') : t(section)
  // Before the effects of the page: the settings page adds the topic that is open.
  useLayoutEffect(() => {
    document.title = 'Quinio · ' + pageTitle
  }, [pageTitle])
  useEffect(() => {
    const previous = previousRoute.current
    previousRoute.current = route
    // Let the reader finish the last page. Ask after leaving it, then let navigation dismiss the question.
    if (previous.view !== 'read' && (previous.view !== route.view || previous.id !== route.id)) prompt.dismiss()
    if (previous.view === 'book' && previous.id && route.view === 'library') {
      const row = main.current?.querySelector<HTMLButtonElement>(`[data-book-key="${CSS.escape(previous.id)}"]`)
      if (row) {
        row.focus()
        return
      }
    }
    if (
      (previous.view !== route.view || previous.id !== route.id) &&
      route.view !== 'read' &&
      // A link to one part of the settings focuses that part instead.
      !(route.view === 'settings' && sectionFor(route.id))
    )
      main.current?.focus()
  }, [route])
  useEffect(() => {
    let live = true
    if (replica)
      replica
        .getPreference<string>('catalog')
        .then((v) => {
          if (live && v) setCatalogOverride(v)
        })
        .catch((e) => report(String(e)))
    replica
      ?.getPreference<string>('savedCatalog')
      .then((v) => {
        if (live && typeof v === 'string') setChosenCatalog(v)
      })
      .catch(() => undefined)
    return () => {
      live = false
    }
  }, [replica, report])
  useEffect(() => {
    let live = true
    setEpub(undefined)
    setOpenFailed(false)
    if (route.view === 'read' && replica && route.id) {
      replica
        .getEpub(route.id)
        .then((blob) => {
          if (!blob) throw new Error('Open your copy to read this book.')
          return openEpub(blob)
        })
        .then((parsed) => {
          if (live) setEpub(parsed)
        })
        .catch((e) => {
          if (!live) return
          setOpenFailed(true)
          report(String(e))
        })
    }
    return () => {
      live = false
    }
  }, [route.view, route.id, replica, report, openAttempt])
  const run = async (fn: () => Promise<unknown>) => {
    setWorking(true)
    setNotice('')
    try {
      await fn()
    } catch (e) {
      if (alive.current) report(e instanceof Error ? e.message : String(e))
    } finally {
      if (alive.current) setWorking(false)
    }
  }
  function choose(match?: string) {
    if (!replica) {
      report('Storage is unavailable.')
      return
    }
    target.current = match
    if (file.current) {
      file.current.multiple = !match
      file.current.click()
    }
  }
  type Source = Omit<ImportOptions, 'confirmEdition'> & { origin?: 'download' | 'file' }
  async function performImport(blob: Blob, {origin = 'download', ...options}: Source) {
    const {acquisition} = options
    const store = await storage()
    const outcome = await importBook(store, blob, {
      catalogId: null, ...options,
      confirmEdition: () => ask(t('Another edition has this identifier. Keep this copy only in this browser?'),
        {confirm: t('Keep in this browser'), cancel: t('Cancel')}),
    })
    const {record, localOnly, isbn} = outcome
    // A failed upload leaves the book in the library: the reader only hears about it.
    if (hosting && keepsOnItsOwn(origin, keepNew, { localOnly, hosted_book_id: outcome.hosted_book_id, opds_href: record.opds_href }))
      void keep(record.key, record.identity_hash_version, store).catch((e) => {
        if (alive.current) report(e instanceof Error ? e.message : String(e))
      })
    if (aiAvailable && active.request && syncEnabled)
      void sync()
        .then(() =>
          promotePreview(active.request!, {
            content_hash: record.content_hash, metadata_id: record.metadata_id,
            identity_hash_version: record.identity_hash_version, isbn,
            ...(publicAcquisition(acquisition)
              ? { opds_href: catalogInsightIdentity(acquisition!).opds_href }
              : {}),
          }),
        )
        .catch(() => {})
    return outcome
  }
  const imported = async (...args: Parameters<typeof performImport>) => (await performImport(...args)).key
  const importLatest = useRef(imported)
  importLatest.current = imported
  const conversions = useConversions({
    namespace: active.namespace,
    store: replica,
    request: active.mode === 'connected' ? active.request : undefined,
    capability: active.capabilities?.pdf_conversion,
    // A conversion finishes in the background: it never asks, the list offers the choice.
    importEpub: (epub, keepLocal) =>
      importLatest.current(epub, {conflict: keepLocal ? 'keep' : 'refuse', origin: 'file'}),
  })
  const [batch, setBatch] = useState<{owner: Replica; match?: string; results: ImportOutcome[]}>()
  const importOutcomes = batch?.owner === replica ? batch?.results ?? [] : []
  useEffect(() => { setBatch(undefined); target.current = undefined }, [replica])
  async function importFiles(files: File[], match?: string) {
    if (!replica) return
    const pdfs = files.filter(isPdf), epubs = files.filter((picked) => !isPdf(picked))
    let pdfsWaiting = false
    if (pdfs.length && match) {
      report('Choose an EPUB to replace this edition.')
    } else if (pdfs.length) {
      // A PDF becomes an EPUB on the server first: the reader confirms it in the conversions list.
      const refusal = await conversions.choose(pdfs, await storage())
      if (refusal) report(refusal)
      else pdfsWaiting = true
    }
    const outcomes = await importBatch(epubs,
      picked => performImport(picked, {match, origin: 'file'}),
      () => alive.current)
    if (!alive.current) return
    setBatch({owner: replica, match, results: outcomes})
    const completed = outcomes.filter(item => item.status === 'imported' || item.status === 'duplicate')
    // PDFs wait for the reader's word in a list on the shelf.
    if (pdfsWaiting) go('library')
    else if (completed.length) {
      const only = completed.length === 1 && outcomes.length === 1 ? completed[0] : undefined
      go(only && 'key' in only ? 'book' : 'library', only && 'key' in only ? only.key : undefined)
    }
  }

  async function clearNamespace(ns: string, discardPending = false) {
    const store = await openReplica(ns)
    try {
      await store.clear({ discardPending })
    } finally {
      store.close()
    }
  }
  const saveStatus = async (b: ShelfBook, status: string) => {
    const p = findProgress(b, snapshot.progress, snapshot.isolatedEditions),
      now = new Date().toISOString()
    await replica?.putProgress({
      document: bookDocument(b),
      locator: p?.locator ?? '',
      percent: p?.percent ?? 0,
      client_updated_at: now,
      finished_at: status === 'finished' ? now : null,
      abandoned_at: status === 'abandoned' ? now : null,
    })
    if (status === 'finished' && !taste.ratings.has(b.key)) prompt.finish(b.key)
    else prompt.dismiss()
    if (!status) setNotice(t('Reading status cleared. Your position is saved.'))
  }
  const catalogSessions = useRef(new Map<string, CatalogSession>()).current
  const catalogSession = (key: string) => {
    const session = catalogSessions.get(key) ?? {}
    catalogSessions.set(key, session)
    return session
  }
  const readerReturn = useRef<string | undefined>(undefined)
  const readFromCatalog = (key: string) => {
    setReviewLocation(undefined)
    readerReturn.current = location.hash
    setJump(undefined)
    go('read', key)
  }
  const details = (id: string) => go('book', id)
  const read = (id: string, h?: Highlight) => {
    setReviewLocation(undefined)
    readerReturn.current = route.view === 'home' ? '#/home' : undefined
    setJump(h)
    go('read', id)
  }
  const download = async (b: ShelfBook) => {
    const catalog = catalogFor(b)
    if (!catalog || !b.opds_href)
      throw new Error('Choose a catalog before downloading this book.')
    const blob = await catalog.acquire(b.opds_href)
    await imported(blob, {acquisition: b.opds_href, match: b.key, catalogId: b.catalog_id ?? null})
  }
  // One upload per book: a second ask while it runs, by hand or a second import, joins it.
  const uploads = useMemo(() => joining(), [replica])
  const latest = useRef({replica, hosting, keepNew})
  latest.current = {replica, hosting, keepNew}
  const refreshAfterUpload = useRef<number | undefined>(undefined)
  useEffect(() => () => window.clearTimeout(refreshAfterUpload.current), [replica])
  const keep = (key: string, identity_hash_version?: number, automatic?: Replica) => uploads(key, async () => {
    const store = automatic ?? await storage()
    const current = () => alive.current && latest.current.replica === store && !!hosting && latest.current.hosting === hosting
    if (!hosting || !current()) return
    if (automatic) {
      const book = await store.importCandidate(key)
      if (!book || !keepsOnItsOwn('file', latest.current.keepNew, book) ||
          !(await store.getPreference<boolean>('keep-on-server')) || !current()) return
    }
    const epub = await store.getEpub(key)
    if (!current() || (automatic && !latest.current.keepNew)) return
    if (!epub) throw new Error(keepFailed)
    await keepOnServer(hosting, epub, {content_hash: key, identity_hash_version})
    if (!current()) return
    if (automatic) {
      window.clearTimeout(refreshAfterUpload.current)
      refreshAfterUpload.current = window.setTimeout(() => {
        if (current()) void sync(true).catch(() => undefined)
      }, 200)
    } else await sync(true).catch(() => undefined)
  })
  const fromLibrary = async (b: ShelfBook) => {
    if (!hosting || !b.hosted_book_id) return
    await imported(await downloadHosted(hosting, b.hosted_book_id), {match: b.key, catalogId: b.catalog_id ?? null})
  }
  const storeHighlight = async (h: Highlight, previousLocator?: string | null) => {
    if (!replica) throw new Error('Storage is unavailable.')
    await replica.putHighlight(h, previousLocator)
  }
  const connected = active.mode === 'connected'
  const offline = !!active.offline || !account.online
  const accountChip = connected ? (
    <a className="account-chip" href="#/settings/account">
      <Icon name="cloud" />
      <span>
        <strong>
          {active.identity?.id} · {active.identity?.backend === 'native' ? 'Quinio' : 'Calibre-Web'}
        </strong>
        <small>
          {offline
            ? t('Offline')
            : !syncEnabled
              ? t('Signed in')
              : busy
                ? t('Syncing…')
                : syncStatus.failed ? t('home.syncFailed') : snapshot.pending
                  ? t(snapshot.pending === 1 ? '{count} pending change.' : '{count} pending changes.').replace(
                      '{count}',
                      String(snapshot.pending),
                    )
                  : t(syncStatus.last ? 'Up to date' : 'Signed in')}
        </small>
      </span>
    </a>
  ) : (
    <div className="account-chip">
      <a className="compact-account" href="#/settings/account" aria-label={t('Account')} title={t('Account')}><Icon name="device" /></a>
      <Icon name="device" />
      <span>
        <strong>{t('On this device only')}</strong>
        {signIn ? (
          <button type="button" className="link" onClick={signIn}>
            {t('Sign in to sync')}
          </button>
        ) : (
          <small>{t('Books stay in this browser.')}</small>
        )}
      </span>
    </div>
  )
  const nav = (
    <header className="rail">
      <a className="brand" href="#/home" aria-label="Quinio">
        <Mark />
        <span>Quinio</span>
      </a>
      <ShellTools lang={lang} data={snapshot} t={t} view={route.view} replica={replica} lists={lists}
        collapsed={!!collapsed} toggle={() => setCollapsed(collapsed ? '' : 'yes')}
        onShortcut={value => { setShortcut(value); go('library') }}
        onCatalog={value => { setCatalogQuery(value); go('catalog') }}
        details={details} read={read} choose={() => choose()} pdf={conversions.offered} />
      <nav aria-label="Quinio">
        {sections.map((name) => (
          <a
            key={name} title={t(name)}
            href={href(name, name === 'Catalog' && (catalogSource !== 'server' || hosting) ? catalogSource : undefined)}
            aria-current={section === name ? 'page' : undefined}
          >
            <Icon name={sectionIcons[name]} />
            <span>{t(name)}</span>
          </a>
        ))}
      </nav>
      {accountChip}
    </header>
  )
  const back = (
    <a className="back" href="#/library">
      <Icon name="back" />
      {t('Back to library')}
    </a>
  )
  const canPrepare = (b: ShelfBook) => !!((hosting && b.hosted_book_id) || (b.opds_href && catalogFor(b)))
  const prepare = (b: ShelfBook) => b.hosted_book_id && hosting ? fromLibrary(b) : download(b)
  const conversionList = (
    <ConversionList
      onReviewOpen={(key, locator) => {
        readerReturn.current = location.hash
        setJump(undefined)
        setReviewLocation({book: key, locator})
        go('read', key)
      }}
      items={conversions.items}
      queue={conversions.queue}
      limits={conversions.limits}
      pick={() => choose()}
      t={t}
    />
  )
  let content: ReactNode
  if (
    route.view === 'read' &&
    book &&
    epub &&
    epub.identity.content_hash === book.key &&
    replica
  ) {
    const hs = passages.filter((h) => h.document.content_hash === book.key)
    content = (
      <Reader
        key={book.key}
        epub={epub}
        readerStorage={replica}
        pauseRequest={syncEnabled ? active.request : undefined}
        locale={lang}
        bookId={book.key}
        title={book.title}
        author={authors(book)}
        locator={reviewLocation?.book === book.key ? reviewLocation.locator : current?.locator}
        highlights={hs}
        jumpTo={jump}
        onBack={() => { if (readerReturn.current) location.hash = readerReturn.current; else details(book.key) }}
        onProgress={async (locator, percent, reachedEnd = false) => {
          const now = new Date().toISOString()
          await replica
            .putProgress({
              ...current,
              document: bookDocument(book),
              locator,
              percent,
              finished_at:
                current?.finished_at ??
                (reachedEnd && !current?.abandoned_at ? now : null),
              client_updated_at: now,
            })
          if (reachedEnd && !current?.finished_at && !current?.abandoned_at && !taste.ratings.has(book.key)) {
            prompt.finish(book.key)
          }
        }}
        onCreateHighlight={async (input) => {
          const now = Date.now()
          await storeHighlight({
            ...input,
            document: bookDocument(book),
            id: crypto.randomUUID(),
            book_title: book.title,
            book_author: authors(book),
            created_at: now,
            updated_at: now,
          })
        }}
        onEditHighlight={async (id, patch, previousLocator) => {
          const h = hs.find((h) => h.id === id)
          if (!h) throw new Error('Passage unavailable')
          await storeHighlight({
            ...h,
            ...patch,
            updated_at: Math.max(Date.now(), h.updated_at + 1),
          }, previousLocator)
        }}
        onDeleteHighlight={async (id) => {
          const h = hs.find((h) => h.id === id)
          if (h) {
            const now = Math.max(Date.now(), h.updated_at + 1)
            await storeHighlight({ ...h, deleted_at: now, updated_at: now })
            return () => storeHighlight({ ...h, deleted_at: null, updated_at: Math.max(Date.now(), now + 1) })
          }
        }}
      />
    )
  } else if (route.view === 'book' && book) {
    content = (
      <>
        {replica && book.hasDownload && snapshot.books.some(other => other.key !== book.key && other.hasDownload && sharesIdentifier(book, other)) &&
          <EditionComparison book={book} data={snapshot} t={t} />}
        {replica && current && snapshot.previousPositions?.[book.key] && (
          <EarlierPosition previous={snapshot.previousPositions[book.key]} current={current} t={t}
            restore={previous => void run(async () => {
              await replica.putProgress({...current, locator: previous.locator, percent: previous.percent,
                client_updated_at: new Date().toISOString()})
              if (book.hasDownload) { setReviewLocation({book: book.key, locator: previous.locator}); go('read', book.key) }
            })}
            dismiss={() => void run(() => replica.dismissPreviousPosition(book.key))} />
        )}
        <BookDetails
          key={active.namespace + ':' + book.key} data={snapshot} sessions={readingSync.snapshot?.sessions}
          cutoff={readingSync.snapshot?.cutoff} storage={replica ?? undefined} lang={lang}
          openBook={details} openHighlight={book.hasDownload ? h => read(book.key, h) : undefined}
          book={book}
          loadCover={loadCover}
          progress={current}
          t={t}
          rating={replica && <Suspense fallback={null}><BookRating key={book.key} lang={lang}
            book={book} taste={taste} prompt={completed?.key === book.key ? prompt : undefined} /></Suspense>}
          conflict={
            editionConflict && (
              <p role="status">
                {t('Another edition is using this identifier on the server.')}{' '}
                <button
                  disabled={working || !replica}
                  onClick={() =>
                    void run(async () => {
                      await replica?.keepLocalEdition(book.key)
                    })
                  }
                >
                  {t('Keep this edition on this device')}
                </button>
              </p>
            )
          }
          back={back}
          tidy={
            <Suspense fallback={null}><TidyDetails
              key={book.key} book={sourceBook!} store={replica} request={detailsRequest} loadCover={loadCover} t={t}
              coverChoice={ai?.config.cover_choice_supported} painting={ai?.config.cover_painting_supported}
            /></Suspense>
          }
          actions={
            <div className="actions">
              {book.hasDownload ? (
                <button className="primary large" onClick={() => read(book.key)}>
                  {t('Read')}
                </button>
              ) : (
                <>
                  {hosting && book.hosted_book_id && (
                    <button
                      className="primary large"
                      disabled={working}
                      onClick={() => void run(() => fromLibrary(book))}
                    >
                      {t('Download from your library')}
                    </button>
                  )}
                  {catalogFor(book) && (
                    <button
                      className={hosting && book.hosted_book_id ? undefined : 'primary large'}
                      disabled={working}
                      onClick={() => void run(() => download(book))}
                    >
                      {t('Download from catalog')}
                    </button>
                  )}
                  <button
                    className={catalogFor(book) || (hosting && book.hosted_book_id) ? undefined : 'primary large'}
                    onClick={() => choose(book.key)}
                  >
                    {t('Open your copy')}
                  </button>
                </>
              )}
              {current?.finished_at || current?.abandoned_at ? (
                <button onClick={() => void run(() => saveStatus(book, ''))}>
                  {t(current.finished_at ? 'Undo finished' : 'Undo abandoned')}
                </button>
              ) : (
                <button
                  onClick={() => void run(() => saveStatus(book, 'finished'))}
                >
                  {t('Mark finished')}
                </button>
              )}
              <Menu label={t('More actions')}>
                {!current?.finished_at && !current?.abandoned_at && (
                  <button onClick={() => void run(() => saveStatus(book, 'abandoned'))}>
                    {t('Mark abandoned')}
                  </button>
                )}
                {book.hasDownload && <button onClick={() => void run(async () => {
                  const blob = await replica?.getEpub(book.key)
                  if (!blob) throw new Error('No local downloads')
                  saveEpubCopy(blob, book.title)
                })}>{t('Save a copy')}</button>}
                {book.hasDownload && (
                  <button
                    onClick={() =>
                      void run(async () => {
                        if (!removableDownloads([book], !!hosting).length && !(await ask(
                          t('Remove this download? Quinio has no known way to download it again. Save a copy first, or you will need to import the original EPUB to read it again.'),
                          {confirm: t('Remove download'), cancel: t('Keep download'), destructive: true},
                        ))) return
                        await replica?.removeDownload(book.key)
                      })
                    }
                  >
                    {t('Remove download')}
                  </button>
                )}
                {hosting && book.hasDownload && !book.localOnly && !book.hosted_book_id && (
                  <button
                    disabled={working}
                    onClick={() =>
                      void run(async () => {
                        await keep(book.key, book.identity_hash_version)
                        setNotice('Kept on the server. Your other devices can download it from your library.')
                      })
                    }
                  >
                    {t('Keep on the server')}
                  </button>
                )}
                {hosting && book.hosted_book_id && (
                  <button
                    className="danger"
                    disabled={working}
                    onClick={() =>
                      void run(async () => {
                        if (
                          !(await ask(
                            t('Remove the copy of “{title}” kept on the server? Your devices can no longer download it from your library. The book stays in your library, and downloads already on a device stay there.').replace(
                              '{title}',
                              book.title,
                            ) + (book.hasDownload ? '' : ' ' + t('This browser has no copy of it, so if no other device has one, the book file is gone.')),
                            { confirm: t('Remove from the server'), cancel: t('Cancel'), destructive: true },
                          ))
                        )
                          return
                        await removeFromServer(hosting, book.hosted_book_id!)
                        await sync(true).catch(() => undefined)
                        setNotice('Removed from the server.')
                      })
                    }
                  >
                    {t('Remove from the server')}
                  </button>
                )}
                <button
                  className="danger"
                  onClick={() =>
                    void run(async () => {
                      const hosted = hosting && book.hosted_book_id
                      if (
                        !(await ask(
                          t('Remove “{title}” from this library? This removes the download and local bookmarks, including the pause note. Reading positions and highlights stay.').replace(
                            '{title}',
                            book.title,
                          ) + (hosted ? ' ' + t('The copy kept on the server is removed too.') : ''),
                          { confirm: t('Remove from library'), cancel: t('Cancel'), destructive: true },
                        ))
                      )
                        return
                      // A failure stops here: the book stays, so its server copy is not stranded.
                      if (hosted) await removeFromServer(hosting, hosted)
                      await replica?.removeBook(book.key)
                      go('library')
                    })
                  }
                >
                  {t('Remove from library')}
                </button>
              </Menu>
            </div>
          }
        />

        {aiAvailable && (
          <Insights
            t={t}
            request={active.request}
            aiAvailable={aiAvailable}
            identity={bookIdentity(book)}
            metadata={{
              ...book,
              author: authors(book),
              series_position: book.series_index,
            }}
          />
        )}
      </>
    )
  } else if (route.view === 'book' || route.view === 'read') {
    content = (
      <section>
        {back}
        <p>
          {replica && !book
            ? t('This book is unavailable in this library.')
            : t(openFailed ? 'This book could not be opened.' : 'Opening book…')}
        </p>
        {book && openFailed && (
          <div className="actions">
            <button onClick={() => { setNotice(''); setOpenAttempt((n) => n + 1) }}>{t('Try again')}</button>
            <button onClick={() => choose(book.key)}>
              {t('Open your copy')}
            </button>
          </div>
        )}
      </section>
    )
  } else if (route.view === 'home') {
    content = <Home unavailable={storageUnavailable} remote={readingSync.snapshot?.sessions} replica={replica} data={snapshot} lists={lists} t={t} lang={lang}
      cutoff={readingSync.snapshot?.cutoff} loadCover={loadCover} read={read} details={details} choose={() => choose()} pdf={conversions.offered} />
  } else if (route.view === 'highlights') {
    content = (
      <>
        {back}
        {aiAvailable && ai?.config.highlights_discuss && !discuss && (
          <p className="hint"><a href="#/settings/ai">{t('AI features')}</a> · {t('Think it through')}</p>
        )}
        <Passages storage={replica ?? undefined} key={active.namespace + ':' + route.id}
          bookKey={route.id || undefined} storeHighlight={storeHighlight}
          t={t}
          report={report}
          books={snapshot.books}
          passages={passages}
          discuss={discuss}
          open={(book, h) =>
            book.hasDownload ? read(book.key, h) : details(book.key)
          }
        />
      </>
    )
  } else if (route.view === 'catalog') {
    const source = (
      <form
        className="tools"
        onSubmit={(e) => {
          e.preventDefault()
          void run(async () => {
            const v = catalogAddress(catalogDraft)
            if (
              v.username ||
              v.password ||
              v.searchParams.has('token') ||
              !['https:', 'http:'].includes(v.protocol)
            )
              throw new Error('Use a catalog URL without credentials.')
            await replica?.setPreference('catalog', v.href)
            setCatalogOverride(v.href)
            setCatalogDraft('')
            chooseCatalog('')
          })
        }}
      >
        <input
          aria-label={t('Catalog URL')}
          value={catalogDraft}
          placeholder={catalogUrl || 'https://books.example.org/opds'}
          onChange={(e) => setCatalogDraft(e.target.value)}
        />
        <button disabled={!catalogDraft.trim()}>{t('Open catalog')}</button>
      </form>
    )
    const shownSaved = savedBrowsable ? distinct : []
    const label = catalogUrl ? catalogLabel(catalogUrl, t) : ''
    const choices = [
      ...(catalogUrl
        ? [{
            id: '',
            // Another catalog on the same host is told apart by its path.
            name: shownSaved.some((c) => c.name === label)
              ? catalogLabel(catalogUrl, t, true)
              : label,
          }]
        : []),
      ...shownSaved,
    ]
    const switcher = choices.length > 1 && (
      <div className="chips" role="group" aria-label={t('Catalogs')} ref={switcherRef}>
        {choices.map((c) => (
          <button
            key={c.id}
            className="chip"
            aria-pressed={(activeSaved?.id ?? '') === c.id}
            onClick={() => chooseCatalog(c.id)}
          >
            {c.name}
          </button>
        ))}
      </div>
    )
    const savedHint =
      savedListed &&
      (!saved.length ? (
        <p className="hint">{t('Catalogs you add here or in the Quinio app on Android are kept in your Quinio account and appear on all your devices.')}</p>
      ) : !savedBrowsable ? (
        <p className="hint">
          {t('Your saved catalogs open in the Quinio app on Android. This server does not open them in the browser.')}
        </p>
      ) : null)
    const removedSaved = (c: SavedCatalog) => {
      setSaved((list) => list.filter((item) => item.id !== c.id && item.duplicate_of !== c.id))
      setNotice(t('{name} removed.').replace('{name}', c.name))
    }
    const open = savedBrowsable && active.request && (
      <OpenCatalogs
        language={lang}
        saved={saved}
        request={active.request}
        t={t}
        onAdded={(c) => {
          setSaved((list) => (list.some((item) => item.id === c.id) ? list : [...list, c]))
          chooseCatalog(c.id)
          setNotice(t('{name} added.').replace('{name}', c.name))
          setFocusCatalog(c.id)
        }}
        onRemoved={removedSaved}
      />
    )
    const removeSaved = activeSaved && active.request && (
      <RemoveSavedCatalog
        catalog={activeSaved}
        saved={saved}
        request={active.request}
        onRemoved={removedSaved}
        t={t}
      />
    )
    // While a catalog is open, the other ways to add one wait behind a summary.
    const searchSources: SearchCatalog[] = [
      ...(catalogUrl ? [{id: '', name: label, url: catalogUrl, request: catalogRequest}] : []),
      ...shownSaved.filter(source => !source.needs_login).map(source => ({id: source.id, name: source.name,
        url: savedCatalogHome(source), request: active.request ? savedCatalogRequest(active.request, source) : undefined})),
    ].flatMap(source => {
      try { return [{id: source.id, name: source.name, url: source.url, client: makeCatalogClient(source)}] }
      catch { return [] } // The ordinary catalog panel explains an invalid URL.
    })
    const searchAll = <MultiCatalogSearch key={active.namespace + ':' + catalogQuery} initialQuery={catalogQuery}
      locale={lang} data={snapshot} onDetails={details} replica={replica ?? undefined} onPrepare={prepare} onChoose={choose} canPrepare={canPrepare}
      conversions={route.id !== 'queue' ? conversionList : undefined} hosting={!!hosting} sources={searchSources} t={t} onRead={readFromCatalog}
      onAcquire={(blob, publication, source, cover) => imported(blob, {acquisition: publication.epubHref, catalogCover: cover, catalogId: source.id || null})} />
    const otherSource = (!active.catalogUrl || open) && (
      <details className="catalog-source">
        <summary>{t('Use a different catalog')}</summary>
        {!active.catalogUrl && source}
        {open}
      </details>
    )
    content = activeSaved ? (
      <>
        {activeSaved.needs_login ? (
          <section className="catalog">
            <h1>{activeSaved.name}</h1>
            {switcher}
            <p role="alert">{t(needsLogin)}</p>
            {removeSaved}
          </section>
        ) : (
          <Catalog
            queueReplica={replica ?? undefined} queueCatalogId={activeSaved.id} queueBooks={snapshot.books}
            queueTarget={queueTarget} onQueueTargetHandled={() => setQueueTarget(undefined)}
            session={catalogSession('saved:' + activeSaved.id + ':' + activeSaved.updated_at)}
            onRead={readFromCatalog}
            key={'saved:' + activeSaved.id + ':' + activeSaved.updated_at}
            focusHeading={focusCatalog === activeSaved.id}
            url={savedCatalogHome(activeSaved)}
            locale={lang}
            request={savedRequest}
            apiRequest={active.request}
            aiAvailable={aiAvailable}
            t={t}
            onImport={() => choose()}
            pdf={conversions.offered}
            onAcquire={(blob, p, cover) =>
              imported(blob, {acquisition: p.epubHref, catalogCover: cover, catalogId: activeSaved.id})
            }
          >
            {switcher}
            {removeSaved}
          </Catalog>
        )}
        {otherSource}
      </>
    ) : catalogUrl && !savedReady ? (
      <p role="status">{t('Loading catalog…')}</p>
    ) : catalogUrl ? (
      <>
        <Catalog
          queueReplica={replica ?? undefined} queueCatalogId="" queueBooks={snapshot.books}
          queueTarget={queueTarget} onQueueTargetHandled={() => setQueueTarget(undefined)}
          session={catalogSession(catalogUrl + ':' + (active.catalogRevision ?? 0))}
          onRead={readFromCatalog}
          key={catalogUrl + ':' + (active.catalogRevision ?? 0)}
          url={catalogUrl}
          request={catalogRequest}
          locale={lang}
          apiRequest={active.request}
          aiAvailable={aiAvailable}
          t={t}
          onImport={() => choose()}
          pdf={conversions.offered}
          onAcquire={(blob, p, cover) =>
            imported(blob, {acquisition: p.epubHref, catalogCover: cover})
          }
          signInCatalog={account.signInCatalog}
          // Through the saved copy no login is asked, unless that copy fails.
          signInOnError={!!serverCopy}
          signOutCatalog={account.signOutCatalog}
          catalogAuthenticated={active.catalogAuthenticated}
        >
          {switcher}
        </Catalog>
        {otherSource}
        {savedHint}
      </>
    ) : (
      <>
        <h1>{t('Catalog')}</h1>
        <section className="panel narrow">
          <h2>{t('Connect a catalog')}</h2>
          <p className="hint">
            {t('Enter the address of an OPDS catalog, such as Calibre-Web’s /opds.')}
          </p>
          {source}
        </section>
        {savedHint}
        {open}
      </>
    )
    const queue = route.id === 'queue'
    const server = route.id === 'server' && !!hosting
    const hosted = snapshot.books.filter(b => b.hosted_book_id)
    content = <>
      <nav className="source-tabs" aria-label={t('Catalog source')}>
        <a href="#/catalog/queue" aria-current={queue ? 'page' : undefined}>
          <Icon name="list" />{t('Reading queue')}
        </a>
        {hosting && <a href="#/catalog/server" aria-current={server ? 'page' : undefined}>
          <Icon name="cloud" />{t('Books on your server')} ({hosted.length})
        </a>}
        <a href="#/catalog" aria-current={!queue && !server ? 'page' : undefined}>
          <Icon name="catalog" />{t('Catalogs')}
        </a>
      </nav>
      {searchAll}
      {queue ? (replica ? <ReadingQueue cutoff={readingSync.snapshot?.cutoff} remote={readingSync.snapshot?.sessions} hosted={!!hosting} loadCover={loadCover} key={active.namespace} replica={replica} lang={lang}
        books={snapshot.books} progress={snapshot.progress} isolatedEditions={snapshot.isolatedEditions}
        onReopen={entry => {
          chooseCatalog(entry.catalogId)
          setQueueTarget(entry)
          go('catalog')
        }}
        suggestions={taste.suggestions} t={t} read={readFromCatalog} details={details} prepare={prepare}
        choose={choose} pdf={conversions.offered} canPrepare={canPrepare} conversions={conversionList} /> : <p role="status">{t('Storage is unavailable.')}</p>)
        : server ? <ServerShelf books={hosted} t={t} load={loadCover} details={details} read={readFromCatalog}
            replica={replica ?? undefined} download={fromLibrary} busy={busy} sync={() => run(sync)} />
        : content}
    </>
  } else if (route.view === 'profile' || route.view === 'discover') {
    const lookup = indexProgress(snapshot.progress, snapshot.isolatedEditions)
    content = (
      <>
        <h1>{t(route.view === 'discover' ? 'Discover' : 'Profile')}</h1>
        {!connected && bootstrap?.aiAvailable && signIn && (
          <p className="notice">
            {t('Sign in to get reading insights and check books against your library.')}{' '}
            <button type="button" className="link" onClick={signIn}>
              {t('Sign in')}
            </button>
          </p>
        )}
        <Discovery key={active.namespace} page={route.view === 'discover' ? 'discover' : route.id}
          lang={lang} highlights={snapshot.highlights} estimates={taste.estimates}
          t={t}
          readingStorage={replica ?? undefined}
          readingSync={readingSync}
          tasteProfile={replica && !completed && (
            <Suspense fallback={null}>
              <TasteProfile recommendations={route.id === 'recommendations'} lang={lang} taste={taste} prompt={prompt}
                books={snapshot.books} open={details} syncAvailable={syncEnabled} />
            </Suspense>
          )}
          syncAvailable={syncEnabled}
          request={active.request}
          aiAvailable={aiAvailable}
          onOpenBook={details}
          books={snapshot.books.map((b) => {
            const p = lookup(b)
            return {
              id: b.key,
              metadataId: b.metadata_id,
              title: b.title,
              author: authors(b),
              isbn: b.isbn,
              seriesName: b.series_name,
              seriesPosition: b.series_index,
              subjects: b.subjects,
              completedAt: p?.finished_at ?? undefined,
              percent: p?.percent,
              status: p?.finished_at
                ? 'finished'
                : p?.abandoned_at
                  ? 'abandoned'
                  : undefined,
            }
          })}
        />
      </>
    )
  } else if (route.view === 'settings') {
    const downloaded = snapshot.books.filter((b) => b.hasDownload)
    const removable = removableDownloads(snapshot.books, !!hosting)
    content = (
      <SettingsPage lang={lang} t={t} focus={sectionFor(route.id)}>
        {{
          appearance: (
            <>
              <Setting label={t('home.start')}>
                {({id}) => <select id={id} value={startPage} onChange={event => setStartPage(event.target.value)}>
                  <option value="library">{t('Library')}</option>
                  <option value="home">{t('home.title')}</option>
                  <option value="last">{t('home.last')}</option>
                </select>}
              </Setting>
              <ThemePicker choice={theme} deviceDark={deviceDark} onChange={setTheme} t={t} />
              <BackgroundPicker artwork={art} onChange={setArt} t={t} />
              <Setting label={t('Language')} description={t('The language of Quinio’s menus and messages in this browser.')}>
                {({ id, describedBy }) => (
                  <select id={id} aria-describedby={describedBy} value={lang} onChange={(e) => setLang(e.target.value)}>
                    {Object.entries(languages).map(([key, v]) => (
                      <option key={key} value={key} lang={key}>
                        {v}
                      </option>
                    ))}
                  </select>
                )}
              </Setting>
            </>
          ),
          reading: <ReadingDefaults store={replica ?? undefined} unavailable={storageUnavailable} lang={lang} t={t} />,
          // Only a server with AI offers its settings, as only it can use them.
          ai: aiAvailable && <AiSettings t={t} request={active.request} aiAvailable={aiAvailable} />,
          catalogs: savedListed && active.request && (
            <SavedCatalogs
              saved={saved}
              request={active.request}
              onChange={setSaved}
              onRemoved={(c) => {
                setSaved((list) => list.filter((item) => item.id !== c.id && item.duplicate_of !== c.id))
                setNotice(t('{name} removed.').replace('{name}', c.name))
              }}
              t={t}
            />
          ),
          account: (
            <>
              <AccountSettings
                account={account}
                pending={snapshot.pending}
                sync={sync}
                clear={clearNamespace}
                t={t}
              />
            </>
          ),
          sync: transport && (
            <>
              <SyncSummary status={syncStatus} data={snapshot} offline={offline} busy={busy} lang={lang} t={t} />
              <Setting
                  action
                  label={t('Sync now')}
                  description={t(snapshot.pending === 1 ? '{count} pending change.' : '{count} pending changes.').replace(
                    '{count}',
                    String(snapshot.pending),
                  )}
                >
                  {({ id, describedBy }) => (
                    <button id={id} aria-describedby={describedBy} disabled={busy || offline} onClick={() => void run(sync)}>
                      {t(busy ? 'Syncing…' : 'Sync now')}
                    </button>
                  )}
              </Setting>
              {active.mode === 'connected' && syncEnabled && replica && (
                <GuestImport destination={replica} t={t} />
              )}
            </>
          ),
          storage: (
            <>
              {replica && <>
                <label><input type="checkbox" disabled={!reviewDetailsReady} checked={reviewDetailsFirst} onChange={event => {
                  const on = event.target.checked
                  void replica.setPreference('review-details-first', on).then(() => setReviewDetailsFirst(on), () => report('Storage is unavailable.'))
                }} />{t('Review metadata improvements before applying')}</label>
                <p>{t('When enabled, automatic enrichment pauses. Use Improve details on a book to review each change first.')}</p>
                <DetailsHistory storage={replica} books={snapshot.books} t={t} />
              </>}
              <DataResidency syncAvailable={!!transport} aiAvailable={aiAvailable} books={snapshot.books} sync={syncEnabled} pending={snapshot.pending} hosting={!!hosting}
                activitySync={readingSync.snapshot?.enabled === true} ai={ai?.preferences.ai_enabled === true} t={t} />
              <StorageSettings
                t={t}
                hosted={!!hosting}
                downloads={downloaded.length}
                removable={removable.length}
                removeDownloads={async () => {
                  for (const b of removable) await replica?.removeDownload(b.key)
                }}
              />
              {hosting && (
                <ServerBooks t={t} lang={lang} request={hosting} stored={snapshot.books.filter((b) => b.hosted_book_id).length} consentReady={consentReady} keep={keepNew} onKeepChange={(on) => void setKeepNew(on)} />
              )}
            </>
          ),
          about: <About t={t} />,
        }}
      </SettingsPage>
    )
  } else
    content = (
      <>
        <Shelf key={active.namespace} shortcut={shortcut} clearShortcut={() => setShortcut(undefined)}
          ratings={taste.ratings} canPrepare={canPrepare}
          markFinished={b => void run(() => saveStatus(b,'finished'))}
          returnBook={previousRoute.current.view === 'book' ? previousRoute.current.id : undefined}
          replica={replica}
          prepare={prepare}
          ready={!!replica && account.status !== 'loading'}
          local={!connected}
          t={t}
          data={snapshot}
          filter={shelfFilters.find(filter => filter === savedShelfFilter) ?? shelfFilters[0]}
          onFilterChange={setShelfFilter}
          sort={shelfSortOrders.find(sort => sort === savedShelfSort) ?? shelfSortOrders[0]}
          onSortChange={setShelfSort}
          view={savedShelfView === 'list' || savedShelfView === 'table' ? savedShelfView : 'cover'}
          onViewChange={setShelfView}
          loadCover={loadCover}
          choose={() => choose()}
          read={read}
          details={details}
          pdf={conversions.offered}
          conversions={conversionList}
        />
      </>
    )
  return (
    <div
      className={route.view === 'read' ? undefined : 'shell'}
      data-compact={collapsed || undefined}
      data-background={route.view === 'read' ? undefined : art}
    >
      <a
        className="skip"
        href="#content"
        onClick={(e) => {
          e.preventDefault()
          main.current?.focus()
        }}
      >
        {t('Skip to content')}
      </a>
      {route.view !== 'read' && nav}
      <main
        className={
          (route.view === 'read' ? '' : 'workspace ') +
          (drag ? 'drop-zone' : '')
        }
        data-view={route.view}
        id="content"
        ref={main}
        tabIndex={-1}
        onDragOver={(e) => {
          if (e.dataTransfer.types.includes('Files')) {
            e.preventDefault()
            setDrag(true)
          }
        }}
        onDragLeave={(e) => {
          // Moving on to an element inside is not leaving.
          if (!e.currentTarget.contains(e.relatedTarget as Node | null)) setDrag(false)
        }}
        onDrop={(e) => {
          e.preventDefault()
          setDrag(false)
          if (
            replica &&
            account.status !== 'loading' &&
            e.dataTransfer.files.length
          )
            void run(() => importFiles(Array.from(e.dataTransfer.files)))
        }}
      >
        {route.view !== 'read' && <a className="mobile-state" href={transport ? '#/settings/sync' : '#/settings/account'}>
          <Icon name={connected ? 'cloud' : 'device'} />
          {t(!connected ? 'On this device only' : offline ? 'Offline' : !transport ? 'Signed in' :
            busy ? 'Syncing…' : syncStatus.failed ? 'home.syncFailed' : snapshot.pending ? 'home.pending' : syncStatus.last ? 'Up to date' : 'Signed in')}
        </a>}
        {route.view !== 'read' && !!snapshot.unsyncedPassages?.length && <aside className="notice">
          {t('Some highlights could not sync. A copy stays in this browser.')}
          <button onClick={() => {
            const url = URL.createObjectURL(new Blob([JSON.stringify(snapshot.unsyncedPassages)], {type: 'application/json'}))
            const link = document.createElement('a')
            link.href = url
            link.download = 'quinio-local-highlights.json'
            link.click()
            window.setTimeout(() => URL.revokeObjectURL(url), 1000)
          }}>{t('Export local highlights')}</button>
        </aside>}
        {/* Settings, Storage says it too. The new version only opens once every tab is closed, so nothing is reloaded here. */}
        {update && !updateSeen && route.view !== 'read' && !(route.view === 'settings' && route.id === 'storage') && <aside className="notice">
          {t('An update is ready. Close all Quinio tabs and reopen to use it.')}{' '}
          <button onClick={() => {
            setUpdateSeen(true)
            main.current?.focus({ preventScroll: true })
          }}>{t('Dismiss')}</button>
        </aside>}
        {/* The live region stays in place; only its text changes. */}
        <div className={notice ? 'page-notice notice' : 'page-notice'}>
          <span role="status">{notice && t(notice.replace(/^Error: /, ''))}</span>
          {notice && (
            <button
              onClick={() => {
                setNotice('')
                main.current?.focus({ preventScroll: true })
              }}
            >
              {t('Dismiss')}
            </button>
          )}
        </div>

        {replica && account.status !== 'loading' && <input
          ref={file}
          type="file"
          hidden
          accept={'.epub,application/epub+zip' + (conversions.offered ? ',.pdf,application/pdf' : '')}
          multiple
          onChange={(e) => {
            const files = Array.from(e.target.files ?? [])
            e.target.value = ''
            if (files.length) void run(() => importFiles(files, target.current))
          }}
        />}
        <Suspense
          fallback={
            <p aria-busy="true" className="muted shell-loading">
              {t('Loading…')}
            </p>
          }
        >
          {completed && route.view !== 'read' && !(route.view === 'book' && completed.key === book?.key) &&
            <Suspense fallback={null}><BookRating key={completed.key} book={completed} lang={lang} taste={taste} prompt={prompt} /></Suspense>}
          {(route.view === 'home' || route.view === 'library') && <>
            {active.mode !== 'connected' && account.retained.length > 0 && (
              <p className="notice">
                {t('Your library for {account} is locked on this device.').replace(
                  '{account}',
                  account.retained.map(({ identity }) => identity.id).join(', '),
                )}{' '}
                {account.bootstrapFailed && <>
                  {t('Check your connection and retry. Your saved books and unsent changes stay on this device.')}{' '}
                  <button disabled={account.status !== 'ready'} onClick={account.retryBootstrap}>{t('Retry sign-in options')}</button>{' '}
                </>}
                <a href="#/settings/account">{t('Sign in again')}</a>
              </p>
            )}
            {connected && syncEnabled && replica && <GuestPrompt key={active.namespace} destination={replica} t={t} />}
          </>}
          {content}
        </Suspense>
        {route.view !== 'read' && importOutcomes.length > 0 && <section aria-label={t('Import results')}>
          <ul>{importOutcomes.map((item, index) => <li key={index}>
            {item.file.name}: {t(item.status === 'imported' ? 'Imported' : item.status === 'duplicate' ? 'Already in library' :
              item.status === 'cancelled' ? 'Cancelled' : item.status === 'not-attempted' ? 'Not attempted' : 'Import failed')}
            {item.status === 'failed' && <span> · {t(importFailure(item.error))}</span>}
          </li>)}</ul>
          {importOutcomes.some(item => item.status === 'failed' || item.status === 'not-attempted') && <button
            disabled={working} onClick={() => void run(() => importFiles(importOutcomes.filter(item =>
              item.status === 'failed' || item.status === 'not-attempted').map(item => item.file), batch?.match))}>
            {t('Retry unfinished imports')}
          </button>}
          <button onClick={() => setBatch(undefined)}>{t('Dismiss')}</button>
        </section>}
      </main>
    </div>
  )
}
function About({ t }: { t: (s: string) => string }) {
  const version = useVersion()
  return (
    <>
      <h3>{t('What’s new')}</h3>
      <ul className="updates">
        <li>{t('Open Notebook in Library to discuss selected passages. Find your reading queue in Catalog and your statistics and tastes in Profile.')}</li>
        <li>{t('In Appearance, turn on the reading guide or save typography for just this edition.')}</li>
        <li>{t('Open Contents to preview a section in Book map. In Find, use Past mentions to search only what comes before your place.')}</li>
        <li>{t('In Highlights, review up to five passages offline or export quotations. Private comments and locations stay out unless you include them.')}</li>
      </ul>
      {version && (
        <dl className="facts">
          <div><dt>{t('Version')}</dt><dd>{version}</dd></div>
        </dl>
      )}
      <p className="actions">
        <a href={noticesUrl}>{t('Open-source licenses')}</a>
        <a href="https://github.com/vitofico/quinio">{t('Source code')}</a>
      </p>
    </>
  )
}

function EarlierPosition({previous, current, t, restore, dismiss}: {
  previous: Progress; current: Progress; t: (key: string) => string
  restore: (progress: Progress) => void; dismiss: () => void
}) {
  function describe(row: Progress) {
    let chapter = ''
    try {
      const point = JSON.parse(row.locator)
      chapter = typeof point.title === 'string' ? point.title : typeof point.href === 'string' ? point.href : ''
    } catch { /* Older locators can still show a percentage. */ }
    return [chapter, new Intl.NumberFormat(document.documentElement.lang || 'en', {style:'percent'}).format(row.percent)].filter(Boolean).join(' · ')
  }
  return <aside className="notice">
    <p>{t('Synced position')} · {describe(current)}</p>
    <p>{t('Earlier position on this device')} · {describe(previous)}</p>
    <button onClick={() => restore(previous)}>{t('Return to earlier position')}</button>
    <button onClick={dismiss}>{t('Dismiss')}</button>
  </aside>
}
