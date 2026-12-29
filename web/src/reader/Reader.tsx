import { useEffect, useLayoutEffect, useMemo, useRef, useState, type CSSProperties, type KeyboardEvent } from 'react'
import { canSyncHighlight, type CommentVersion, type Replica } from '../data'
import type { Epub } from '../books/epub'
import { aligned, captureRange, chapterProgress, currentPage, displayRange, pageCount, parseLocator, scrolling, resolveRange, showElement, showPage, startOf, viewportRange, type Locator } from './anchors'
import { chapterShell, readerSandbox, jumpFragment, mountChapter } from './publication'
import { BookMap } from './BookMap'
import { ReadingBreak } from './ReadingBreak'
import { Reference, readingReference, referenceBlocks } from './Reference'
import { Appearance } from './Appearance'
import { BookPosition } from './BookPosition'
import { NamedBookmarks, targetName } from './NamedBookmarks'
import { currentSection, indexPassages, navigation } from './navigation'
import { chapterStyles, pagePalette, editionType, type EditionType, sanitizePreferences, type PauseBookmark, type ReaderPreferences } from './preferences'
import { PauseSync } from './PauseSync'
import type { PauseRequest } from './pauseSharing'
import { positionCapture, pageDirection } from './positionCapture'
import { bookSearch, pastBoundary, type SearchBoundary, type BookMatch } from './bookSearch'
import { findMatches, matchRange, searchableText } from './search'
import { loadReaderFonts } from './fonts'
import { readerStrings } from './strings'
import { organisationKey, type Organisation } from '../notebookOrganisation'
import { Reflection } from '../discovery/Reflection'
import { profileLabels } from '../discovery/profileLabels'
import { FormattedNote } from '../FormattedNote'
import { pageTap, PastTerms, readingTime, readTools, SelectionLookup, useChapterLengths, type ReadingTools } from './ReadingTools'
import { scrollsInside, wheelGesture, wheelPixels } from './wheelGesture'
import { useStayAwake } from './stayAwake'
import { useReadingSession, wordsInView } from './useReadingSession'
import { Icon, type IconName } from '../icons'
import { ask } from '../ask'
import { formatDuration } from '../duration'
import './reader.css'

const colours = ['YELLOW', 'PINK', 'GREEN'] as const
export type ReaderColour = typeof colours[number]
export interface ReaderHighlight {
  id: string
  locator: string
  text: string
  colour: string
  comment?: string | null
}

type RestorePassage = () => Promise<void>

interface Props {
  epub: Epub
  readerStorage: Replica
  bookId: string
  title: string
  author?: string | null
  locator?: string | null
  highlights?: ReaderHighlight[]
  jumpTo?: ReaderHighlight | null
  onProgress(locator: string, progression: number, reachedEnd: boolean): void | Promise<void>
  onCreateHighlight(input: { locator: string; text: string; colour: ReaderColour; comment: string | null }): void | Promise<void>
  onEditHighlight?(id: string, patch: { colour?: ReaderColour; comment?: string | null; locator?: string }, previousLocator?: string | null): void | Promise<void>
  onDeleteHighlight?(id: string): void | Promise<void | RestorePassage>
  onBack(): void
  locale?: string
  pauseRequest?: PauseRequest
}

interface Destination {
  index: number
  locator?: Locator
  fragment?: string
  fraction?: number
  block?: number
  find?: { query: string; occurrence: number }
  highlight?: ReaderHighlight
  keepProgress?: boolean
}

type Panel = 'contents' | 'find' | 'passages' | 'type' | 'pause' | 'help'
type ChapterDoc = { doc: Document; index: number }
type HighlightWindow = Window & {
  Highlight?: new (...ranges: Range[]) => object
  CSS?: { highlights?: Map<string, object> }
}

const colourOf = (item: ReaderHighlight) => colours.find(value => value === item.colour) ?? 'YELLOW'
const emptyHighlights: ReaderHighlight[] = []
const clamp = (value: number) => Math.min(1, Math.max(0, Number.isFinite(value) ? value : 0))

function paint(doc: Document, name: string, ranges: Range[]) {
  const frame = doc.defaultView as HighlightWindow | null
  const registry = frame?.CSS?.highlights
  if (frame?.Highlight && registry) {
    if (ranges.length) registry.set(name, new frame.Highlight(...ranges))
    else registry.delete(name)
  }
}


function restoreLegacy(doc: Document, locator: Locator): boolean {
  const selector = locator.locations?.cssSelector
  if (typeof selector === 'string' && typeof locator.text?.highlight === 'string') {
    try {
      const node = doc.querySelector(selector)
      if (node && node.textContent?.trim() === locator.text.highlight.trim()) {
        showElement(doc, node)
        return true
      }
    } catch { /* Invalid selectors fall back to chapter progression. */ }
  }
  const fragments = locator.locations?.fragments
  return Array.isArray(fragments)
    && fragments.some((value: unknown) => typeof value === 'string' && !!jumpFragment(doc, value))
}

export default function Reader({
  epub, readerStorage, bookId, title, author, locator, highlights = emptyHighlights, jumpTo,
  onProgress, onCreateHighlight, onEditHighlight, onDeleteHighlight, onBack, locale, pauseRequest,
}: Props) {
  const lang = locale || document.documentElement.lang || 'en'
  const t = readerStrings(lang)
  // Palette and colour values are stored identifiers; their labels are sentence case.
  const option = (value: string) => t(value[0].toUpperCase() + value.slice(1).toLowerCase())
  const [preferences, setPreferences] = useState(() => sanitizePreferences(undefined))
  const preferencesRef = useRef(preferences)
  const [pause, setPause] = useState<PauseBookmark>()
  const [note, setNote] = useState('')
  const globalPreferences = useRef(preferences)
  const editionOverride = useRef<EditionType | null>(null)
  const [edition, setEdition] = useState(false)
  const [zoom, setZoom] = useState(1)
  const [quiet, setQuiet] = useState(false)
  const quietRef = useRef(false)
  quietRef.current = quiet
  const [guide, setGuide] = useState(false)
  const [guideLine, setGuideLine] = useState(50)
  const [guideWidth, setGuideWidth] = useState(2)
  const navigationIndex = useMemo(() => navigation(epub), [epub])
  const {resource, adjacent} = navigationIndex
  function locatorAt(index: number, fraction: number): Locator {
    const chapter = epub.spine[index]
    return {
      href: chapter.href,
      type: chapter.mediaType,
      locations: { progression: fraction, totalProgression: clamp(navigationIndex.progression(index, fraction)) },
    }
  }

  const chapterName = (index: number) => navigationIndex.sections.get(index)?.[0]?.title || t('Chapter') + ' ' + (index + 1)

  const passages = useMemo(() => indexPassages(resource, highlights), [resource, highlights])
  const oversized = useMemo(() => new Set(highlights.filter(item => !canSyncHighlight(item)).map(item => item.id)), [highlights])
  const [relinking, setRelinking] = useState<ReaderHighlight | null>(null)
  const [commentVersions, setCommentVersions] = useState<Record<string, CommentVersion[]>>({})
  const [relinkUndo, setRelinkUndo] = useState<Record<string, string>>({})
  const [settingsReady, setSettingsReady] = useState(false)
  const [panel, setPanel] = useState<Panel | null>(null)
  const [notice, setNotice] = useState('')
  const [restorePassage, setRestorePassage] = useState<RestorePassage>()
  useEffect(() => {
    if (!restorePassage) return
    const timer = window.setTimeout(() => setRestorePassage(undefined), 12_000)
    return () => clearTimeout(timer)
  }, [restorePassage])
  async function undoDelete() {
    if (!restorePassage || busy) return
    setBusy(true)
    try {
      await restorePassage()
      setRestorePassage(undefined)
    } catch { setNotice(t('Could not save passage')) }
    finally { setBusy(false) }
  }
  const externalTrigger = useRef<HTMLElement | null>(null)
  const externalCancel = useRef<HTMLButtonElement>(null)
  const [external, setExternal] = useState<string | null>(null)
  // `low`: the selection leaves more room above it than below, so the bars are drawn over the top.
  const [selected, setSelected] = useState<{ range: Range; quote: string; low: boolean } | null>(null)
  // Typed but unsaved comments by passage, so closing the panel does not lose them.
  const [drafts, setDrafts] = useState<Record<string, string>>({})
  const selectedRef = useRef(selected)
  selectedRef.current = selected
  const [comment, setComment] = useState('')
  const [colour, setColour] = useState<ReaderColour>('YELLOW')
  const [editing, setEditing] = useState<string | null>(null)
  const [openedPassage, setOpenedPassage] = useState<ReaderHighlight | null>(null)
  const [busy, setBusy] = useState(false)
  const [legend, setLegend] = useState<Organisation['legend']>({})
  const [termsOpen, setTermsOpen] = useState(false)
  const [toolsSettings, setToolsSettings] = useState(() => readTools())
  const taps = useRef(toolsSettings.taps)
  taps.current = toolsSettings.taps
  useStayAwake(toolsSettings.awake)
  const [finished, setFinished] = useState(false)
  const [tocSearch, setTocSearch] = useState('')
  const [mapOpen, setMapOpen] = useState(false)
  const lengths = useChapterLengths(epub, toolsSettings.footer === 'Time remaining' || (mapOpen && panel === 'contents'))
  const [boundary, setBoundary] = useState<SearchBoundary>()
  const [query, setQuery] = useState('')
  const search = useMemo(() => bookSearch(epub), [epub])
  const [batch, setBatch] = useState<{query: string; results: BookMatch[]; boundary?: SearchBoundary}>({query: '', results: []})
  const matchingBatch = batch.query === query && batch.boundary === boundary
  const searchResults = matchingBatch ? batch.results : []
  const [searchLimit, setSearchLimit] = useState(1000)
  const [searchMore, setSearchMore] = useState(false)
  const [searchSkipped, setSearchSkipped] = useState(0)
  const [resultPage, setResultPage] = useState(0)
  const capture = useRef(positionCapture()).current
  const [scanning, setSearchPending] = useState(false)
  const searchPending = scanning || (!!query.trim() && !matchingBatch)
  const [result, setResult] = useState(-1)
  const frame = useRef<HTMLIFrameElement>(null)
  const reader = useRef<HTMLElement>(null)
  const panelHeading = useRef<HTMLHeadingElement>(null)
  const findInput = useRef<HTMLInputElement>(null)
  const panelTrigger = useRef<HTMLButtonElement>(null)
  const handleReaderKey = useRef(keyAction)
  handleReaderKey.current = keyAction
  useEffect(() => { reader.current?.focus() }, [])
  useEffect(() => {
    if (panel) (panel === 'find' ? findInput.current : panelHeading.current)?.focus()
  }, [panel])
  useEffect(() => {
    if (panel === 'contents' && !mapOpen) reader.current?.querySelector('.qr-toc [aria-current]')?.scrollIntoView?.({block: 'center'})
  }, [panel, mapOpen])
  useEffect(() => {
    if (result >= 0) reader.current?.querySelector('.qr-search-results [aria-current]')?.scrollIntoView?.({block: 'nearest'})
  }, [result])
  const style = useRef<HTMLStyleElement | null>(null)
  const readerFonts = useRef('')
  const warm = useRef<Range | undefined>(undefined)
  const latest = useRef<Locator | undefined>(undefined)
  const history = useRef<Locator[]>([])
  const captureSequence = useRef(0)
  const intentional = useRef(false)
  const pendingNavigation = useRef(false)
  // Outlives a chapter change, so the tail of the swipe that crossed it turns no second page.
  const wheelTurn = useRef(wheelGesture())
  const [loaded, setLoaded] = useState(false)
  const [active, setActive] = useState<ChapterDoc | null>(null)
  const [mountFailure, setMountFailure] = useState(false)
  // Counts the times the pages were laid out anew, for the page number and the time left in the footer.
  const [, setLayout] = useState(0)
  const [retry, setRetry] = useState(0)
  const [destination, setDestination] = useState<Destination>(() => {
    const saved = parseLocator(locator)
    const index = saved ? resource(saved.href) : navigationIndex.first
    return {index: index >= 0 ? index : navigationIndex.first, locator: index >= 0 ? saved : undefined, keepProgress: true}
  })
  const [progress, setProgress] = useState(() => clamp(parseLocator(locator)?.locations?.totalProgression ?? 0))
  const index = destination.index
  const rtl = pageDirection(epub.pageProgression, active?.doc.defaultView?.getComputedStyle(active.doc.body).direction)
  const recordTurn = useReadingSession(readerStorage, bookId, title, !!active, epub)

  useLayoutEffect(() => {
    // Firefox can finish the frame's Enter activation after the parent has
    // rendered. Move focus out of the frame and check once more on the next
    // paint, without stealing focus if the reader chose another control.
    const host = reader.current
    const chapter = frame.current
    const trigger = externalTrigger.current
    if (!host || !chapter || !trigger) return
    const focus = () => {
      if (external) {
        externalCancel.current?.focus({preventScroll: true})
      } else if (trigger.isConnected && trigger.ownerDocument === chapter.contentDocument) {
        chapter.focus({preventScroll: true})
        trigger.focus({preventScroll: true})
      }
    }
    if (!external) externalTrigger.current = null
    focus()
    const request = requestAnimationFrame(() => {
      const current = document.activeElement
      if (current === host || current === document.body ||
          (current === chapter && (external || chapter.contentDocument?.activeElement !== trigger))) focus()
    })
    return () => cancelAnimationFrame(request)
  }, [external])

  useEffect(() => {
    if (!toolsSettings.autoHide || quiet || panel || selected || external || mountFailure || !active || finished) return
    let timer: number
    const reset = () => {
      clearTimeout(timer)
      timer = window.setTimeout(() => {
        if (document.activeElement?.closest('.qr-bar') && document.activeElement.matches(':focus-visible')) return
        setQuiet(true)
      }, 8000)
    }
    const events = ['pointermove', 'pointerdown', 'keydown', 'scroll', 'wheel']
    const docs = [document, active.doc]
    for (const doc of docs) for (const event of events) doc.addEventListener(event, reset, true)
    reset()
    return () => {
      clearTimeout(timer)
      for (const doc of docs) for (const event of events) doc.removeEventListener(event, reset, true)
    }
  }, [toolsSettings.autoHide, quiet, panel, selected, external, mountFailure, active, finished])

  // A slider sends dozens of values on its way: store the first, so a single choice
  // survives an immediate reload, and then the one it stops at.
  const preferenceWrites = useMemo(() => {
    const recent = new Set<string>()
    const waiting = new Map<string, unknown>()
    const delay = positionCapture(300)
    const store = (key: string, value: unknown) => void readerStorage.setPreference(key, value)
      .catch(() => setNotice(callbacks.current.t('Could not save reading preferences')))
    return {
      set(key: string, value: unknown) {
        if (recent.has(key)) waiting.set(key, value)
        else store(key, value)
        recent.add(key)
        delay.schedule(() => {
          waiting.forEach((latest, name) => store(name, latest))
          waiting.clear()
          recent.clear()
        })
      },
      flush: delay.flush,
    }
  }, [readerStorage])
  useEffect(() => {
    window.addEventListener('pagehide', preferenceWrites.flush)
    return () => { window.removeEventListener('pagehide', preferenceWrites.flush); preferenceWrites.flush() }
  }, [preferenceWrites])

  function updateTools(patch: Partial<ReadingTools>) {
    const next = {...toolsSettings, ...patch}
    setToolsSettings(next)
    preferenceWrites.set('reader-tools', next)
  }

  function dismissExternal() {
    // Wait until React has removed inert from the publication before restoring focus.
    setExternal(null)
  }

  function applyStyles(sheet: HTMLStyleElement, prefs: ReaderPreferences) {
    sheet.ownerDocument.documentElement.toggleAttribute('data-quire-scroll', prefs.layout === 'scroll')
    sheet.textContent = readerFonts.current + chapterStyles(prefs)
  }

  // The same frame is kept mounted while reading. Its document contains only
  // the inert shell, trusted stylesheet and sanitized publication nodes.
  useLayoutEffect(() => {
    const doc = frame.current?.contentDocument
    if (!loaded || !doc?.body) return
    let dispose: (() => void) | undefined
    try {
      const stylesheet = doc.createElement('style')
      doc.head.append(stylesheet)
      style.current = stylesheet
      applyStyles(stylesheet, preferencesRef.current)
      dispose = mountChapter(doc, epub, epub.spine[index].href)
      doc.title = title
      setMountFailure(false)
      setZoom(1)
      setActive({doc, index})
      return () => {
        dispose?.()
        stylesheet.remove()
        doc.getSelection()?.removeAllRanges()
        setActive(null)
      }
    } catch {
      dispose?.()
      style.current?.remove()
      doc.body.replaceChildren()
      warm.current = undefined
      setMountFailure(true)
      pendingNavigation.current = false
      setActive(null)
    }
  }, [loaded, epub, index, title, retry])

  const callbacks = useRef({ onProgress, t })
  callbacks.current = { onProgress, t }

  useEffect(() => {
    let cancelled = false
    void Promise.all([
      readerStorage.getPreference<ReaderPreferences>('reader'),
      readerStorage.getBookmark<PauseBookmark>(bookId),
      readerStorage.getPreference<EditionType>('reader-edition:' + bookId),
      readerStorage.getBookmark<Record<string, string>>('relinks:' + bookId),
      readerStorage.getPreference<ReadingTools>('reader-tools'),
      readerStorage.getPreference<Organisation>(organisationKey),
    ]).then(([storedPreferences, bookmark, overrides, undo, controls, organisation]) => {
      if (cancelled) return
      setToolsSettings(readTools(controls))
      setLegend(organisation?.legend ?? {})
      globalPreferences.current = sanitizePreferences(storedPreferences)
      editionOverride.current = editionType(overrides)
      setEdition(!!editionOverride.current)
      const next = {...globalPreferences.current, ...editionOverride.current}
      // A cached font can finish in this same turn, before React commits the state update.
      preferencesRef.current = next
      const doc = frame.current?.contentDocument
      if (style.current) applyStyles(style.current, next)
      if (doc && warm.current && doc.body.contains(warm.current.startContainer)) displayRange(doc, warm.current)
      setPreferences(next)
      setPause(bookmark)
      setNote(bookmark?.note ?? '')
      setRelinkUndo(undo ?? {})
    }).catch(() => {
      if (!cancelled) setNotice(callbacks.current.t('Could not load reader settings'))
    }).finally(() => {
      if (!cancelled) setSettingsReady(true)
    })
    return () => { cancelled = true }
  }, [readerStorage, bookId])

  useEffect(() => {
    const controller = new AbortController()
    let release: (() => void) | undefined
    void loadReaderFonts(controller.signal).then(fonts => {
      if (controller.signal.aborted) {
        fonts.release()
        return
      }
      release = fonts.release
      readerFonts.current = fonts.css
      const doc = frame.current?.contentDocument
      if (!doc || !style.current) return
      applyStyles(style.current, preferencesRef.current)
      void doc.fonts.load(`${preferencesRef.current.size}px "Quinio Literata"`).then(() => {
        const range = warm.current
        if (!controller.signal.aborted && !pendingNavigation.current && range && doc.body.contains(range.startContainer)) {
          displayRange(doc, range)
        }
      }).catch(() => {})
    }).catch(() => { /* The system serif remains available offline and on font errors. */ })
    return () => { controller.abort(); release?.() }
  }, [])

  function baseLocator(doc: Document) {
    const fraction = clamp(chapterProgress(doc))
    return locatorAt(index, fraction)
  }

  function remember(doc: Document) {
    warm.current = viewportRange(doc)
    return warm.current
  }

  async function saveLocation(next: Locator, end = false) {
    const total = next.locations?.totalProgression ?? 0
    setProgress(total)
    await callbacks.current.onProgress(JSON.stringify(next), total, end)
  }

  async function report(doc: Document, refine = false) {
    const token = ++captureSequence.current
    const range = viewportRange(doc)
    const base = baseLocator(doc)
    const viewport = range ? await captureRange(doc, base, range, range.toString(), true) : undefined
    if (token !== captureSequence.current || frame.current?.contentDocument !== doc || pendingNavigation.current) return
    const next = viewport ?? base
    latest.current = next
    const end = index === navigationIndex.last && (pageCount(doc) === 1 || chapterProgress(doc) >= 1)
    if (refine && !viewport && !end) return
    try { await saveLocation(next, end) }
    catch { setNotice(callbacks.current.t('Could not save reading position')) }
  }

  function explore(target: Destination) {
    if (target.index < 0 || target.index >= epub.spine.length) {
      setNotice(t('Passage location unavailable'))
      return
    }
    if (active && !pendingNavigation.current) {
      // Preserve the original point across successive search results.
      if (!(target.find && destination.find && history.current.length)) {
        const base = baseLocator(active.doc)
        if (history.current.length >= 50) history.current.shift()
        history.current.push(base)
        void bookmarkPosition().then(exact => {
          const slot = history.current.indexOf(base)
          if (slot !== -1 && exact) history.current[slot] = exact
        }).catch(() => {})
      }
    }
    go(target)
  }

  function go(target: Destination) {
    setFinished(false)
    if (target.index < 0 || target.index >= epub.spine.length) return
    capture.cancel()
    captureSequence.current++
    pendingNavigation.current = true
    intentional.current = false
    setSelected(null)
    externalTrigger.current = null
    setExternal(null)
    setNotice('')
    if (target.index === index && mountFailure) setRetry(value => value + 1)
    setDestination(target)
  }

  // Validate a new chapter before replacing the durable position. Commit before
  // paint so an immediate close need not wait for asynchronous DOM refinement.
  useLayoutEffect(() => {
    if (!active || active.index !== index || mountFailure) return
    const target = destination
    if (!target.keepProgress) {
      const provisional = target.locator ?? locatorAt(target.index, clamp(target.fraction ?? 0))
      const location = target.fragment
        ? {...provisional, locations: {...provisional.locations, fragments: [target.fragment]}}
        : provisional
      void saveLocation(location, target.index === navigationIndex.last && pageCount(active.doc) === 1).catch(() => setNotice(callbacks.current.t('Could not save reading position')))
    }
  }, [active, destination, index, mountFailure])

  async function openHighlight(item: ReaderHighlight) {
    const saved = parseLocator(item.locator)
    const target = saved ? resource(saved.href) : -1
    setOpenedPassage(item)
    if (target < 0 || !saved) {
      setPanel('passages')
      setNotice(t('Passage location unavailable'))
      return
    }
    // A changed or mismatched edition should leave the current page in place.
    const token = ++captureSequence.current
    const validation = document.implementation.createHTMLDocument('')
    let release: (() => void) | undefined
    try {
      release = mountChapter(validation, epub, epub.spine[target].href, false)
      const exact = await resolveRange(validation, saved, item.text)
      if (token !== captureSequence.current) return
      if (exact) explore({ index: target, locator: saved, highlight: item, keepProgress: true })
      else {
        setPanel('passages')
        setNotice(t('Passage location unavailable'))
      }
    } catch {
      if (token === captureSequence.current) {
        setPanel('passages')
        setNotice(t('Passage location unavailable'))
      }
    } finally {
      release?.()
    }
  }

  useEffect(() => {
    if (jumpTo) void openHighlight(jumpTo)
  }, [jumpTo])

  useEffect(() => {
    if (!active || active.index !== index) return
    const { doc } = active
    let cancelled = false
    const restore = async () => {
      pendingNavigation.current = true
      intentional.current = false
      paint(doc, 'quire-active', [])
      const target = destination.locator
      const exact = target && await resolveRange(doc, target, destination.highlight?.text)
      if (cancelled) return
      // What a reflow keeps on screen: the passage navigated to, else the top of the page.
      let shown: Range | undefined
      if (destination.highlight && !exact) {
        setNotice(callbacks.current.t('Passage location unavailable'))
        setPanel('passages')
      } else if (exact) {
        displayRange(doc, exact)
        shown = exact
        if (destination.highlight) paint(doc, 'quire-active', [exact])
      } else if (destination.block !== undefined) {
        const element = referenceBlocks(doc)[destination.block]
        if (element) {
          showElement(doc, element)
          shown = startOf(doc, element)
        } else setNotice(callbacks.current.t('Reference unavailable'))
      } else if (destination.find) {
        const { text, chunks } = searchableText(doc.body)
        const match = findMatches(text, destination.find.query, destination.find.occurrence + 1)[destination.find.occurrence]
        const range = match && matchRange(doc, chunks, match)
        if (range) {
          displayRange(doc, range)
          shown = range
          paint(doc, 'quire-active', [range])
        }
      } else {
        const element = jumpFragment(doc, destination.fragment)
        if (element) shown = startOf(doc, element)
        else if (!(target && restoreLegacy(doc, target))) {
          const fraction = clamp(target?.locations?.progression ?? destination.fraction ?? 0)
          if (scrolling(doc) && doc.scrollingElement) {
            doc.scrollingElement.scrollTop = fraction * (doc.scrollingElement.scrollHeight - doc.scrollingElement.clientHeight)
          } else showPage(doc, Math.round(fraction * (pageCount(doc) - 1)))
          if (target) setNotice(callbacks.current.t('Restored approximate position'))
        }
      }
      if (destination.find && !shown) setNotice(callbacks.current.t('Passage location unavailable'))
      if (shown && (destination.highlight || destination.find) && !relinking && window.matchMedia?.('(max-width: 670px)').matches) {
        setPanel(null)
        reader.current?.focus({preventScroll: true})
      }
      warm.current = shown ?? viewportRange(doc)
      pendingNavigation.current = false
      // In WebKit a fresh iframe font can resolve before its metrics actually
      // repaginate the chapter. Confirm the landing on the next painted layout.
      if (shown) {
        await doc.fonts?.ready
        await new Promise(resolve => requestAnimationFrame(resolve))
        if (cancelled || pendingNavigation.current || warm.current !== shown || !doc.body.contains(shown.startContainer)) return
        displayRange(doc, shown)
      }
      if (!destination.keepProgress) void report(doc, true)
    }
    const request = requestAnimationFrame(() => void restore())
    return () => { cancelled = true; cancelAnimationFrame(request) }
  }, [active, destination])

  useEffect(() => {
    if (!active) return
    let cancelled = false
    const { doc, index: chapter } = active
    const items = passages.byChapter.get(chapter) ?? []
    void Promise.all(items.map(async ({item, saved}) => {
      return { colour: item.colour, range: await resolveRange(doc, saved, item.text) }
    })).then(resolved => {
      if (cancelled) return
      for (const item of colours) {
        paint(doc, 'quire-' + item.toLowerCase(), resolved
          .filter(value => value.colour === item && value.range).map(value => value.range!))
      }
    })
    return () => {
      cancelled = true
      for (const item of colours) paint(doc, 'quire-' + item.toLowerCase(), [])
    }
  }, [active, passages])

  function page(direction: number) {
    const doc = active?.doc
    if (!doc || pendingNavigation.current) return
    setFinished(false)
    const current = currentPage(doc)
    const pages = pageCount(doc)
    const record = () => direction > 0
      ? recordTurn(() => wordsInView(doc, pages), navigationIndex.isLinear(index) ? 1 / (navigationIndex.count * pages) : 0)
      : recordTurn()
    if ((direction > 0 && current >= pages - 1) || (direction < 0 && current <= 0)) {
      const next = adjacent(index, direction)
      if (next >= 0 && next < epub.spine.length) {
        record()
        go({index: next, fraction: direction > 0 ? 0 : 1})
      }
      else if (direction > 0 && index === navigationIndex.last) {
        if (!finished) record()
        const completion = locatorAt(index, 1)
        latest.current = completion
        setQuiet(false)
        setFinished(true)
        saveLocation(completion, true)
          .catch(() => setNotice(callbacks.current.t('Could not save reading position')))
      }
      return
    }
    record()
    setNotice('')
    intentional.current = true
    showPage(doc, current + direction)
    remember(doc)
    // Persist on the turn itself: a reload may precede the scroll refinement.
    const provisional = baseLocator(doc)
    latest.current = provisional
    void saveLocation(provisional, index === navigationIndex.last && chapterProgress(doc) >= 1).catch(() => setNotice(callbacks.current.t('Could not save reading position')))
  }

  function turnFromEdge(direction: number) {
    page(rtl ? -direction : direction)
  }

  function dropSelection() {
    active?.doc.getSelection()?.removeAllRanges()
    setSelected(null)
  }

  function dismissSelection() {
    dropSelection()
    frame.current?.focus()
  }

  function clickGutter(direction: number) {
    if (selected) {
      dropSelection()
      return
    }
    turnFromEdge(direction)
  }

  function closePanel() {
    setEditing(null)
    setPanel(null)
    if (panelTrigger.current?.isConnected) panelTrigger.current.focus()
    else reader.current?.focus({preventScroll: true})
  }

  function toggleQuiet() {
    if (selected || external || panel || mountFailure) return
    reader.current?.focus({preventScroll: true})
    setQuiet(!quiet)
  }

  function keyAction(event: globalThis.KeyboardEvent | KeyboardEvent) {
    if (event.defaultPrevented || ('isComposing' in event ? event.isComposing : event.nativeEvent.isComposing)) return
    const target = event.target as Element | null
    if (guide && event.altKey && (event.key === 'ArrowDown' || event.key === 'ArrowUp')) {
      event.preventDefault()
      setGuideLine(value => Math.max(2, Math.min(98, value + (event.key === 'ArrowDown' ? 3 : -3))))
      return
    }
    if (event.altKey || event.ctrlKey || event.metaKey) return
    if (event.key === 'Escape' && (panel || external)) {
      event.preventDefault()
      if (external) dismissExternal()
      else closePanel()
      setOpenedPassage(null)
      return
    }
    if (event.key === 'Escape' && selected) {
      event.preventDefault()
      dismissSelection()
      return
    }
    if (event.key === 'Escape' && finished) {
      event.preventDefault()
      setFinished(false)
      reader.current?.focus({preventScroll: true})
      return
    }
    if (event.key === 'Escape' && (guide || quiet)) {
      event.preventDefault()
      if (guide) setGuide(false)
      else toggleQuiet()
      return
    }
    if (target?.closest?.('input,textarea,select,a,summary,audio,video,[contenteditable]')) return
    if (!external && !selected && !panel && !event.repeat) {
      const shortcut = ({'?':'help', c:'contents', a:'type', b:'pause', '/':'find'} as Record<string, Panel>)[event.shiftKey ? event.key : event.key.toLowerCase()]
      if (shortcut) {
        event.preventDefault()
        setQuiet(false)
        panelTrigger.current = reader.current?.querySelector<HTMLButtonElement>('[data-panel="' + shortcut + '"]') ?? null
        setPanel(shortcut)
        return
      }
      if (event.key === 'F' && event.shiftKey && document.fullscreenEnabled) {
        event.preventDefault()
        void fullscreen()
        return
      }
    }
    if (event.key.toLowerCase() === 'f' && !event.shiftKey && !panel && !external && !selected) {
      event.preventDefault()
      toggleQuiet()
      return
    }
    const button = target?.closest?.('button')
    // A focused button answers to Space itself; in a panel the other keys scroll.
    if (external || (button && (event.key === ' ' || button.closest('.qr-panel, .qr-overlay')))) return
    if (event.shiftKey && event.key !== ' ') return
    const keys: Record<string, number> = {PageDown: 1, PageUp: -1, ArrowRight: rtl ? -1 : 1, ArrowLeft: rtl ? 1 : -1, ArrowDown: 1, ArrowUp: -1, ' ': event.shiftKey ? -1 : 1}
    if (event.key in keys) {
      const sideways = event.key === 'ArrowLeft' || event.key === 'ArrowRight'
      if (scrollsInside(target, sideways ? (event.key === 'ArrowLeft' ? -1 : 1) : 0, sideways ? 0 : keys[event.key])) return
      if (active?.doc.documentElement.dataset.zoom) return
      event.preventDefault()
      page(keys[event.key])
    }
  }

  useEffect(() => {
    if (!active) return
    const { doc } = active
    let resizeFrame = 0
    let width = doc.documentElement.clientWidth
    let height = doc.documentElement.clientHeight
    let touch: { x: number; y: number; target: EventTarget | null; nested: Array<[Element, number]> } | undefined
    const deliberate = () => { intentional.current = true }
    const scroll = () => {
      // Focus moves and find-in-page can scroll part way: settle on a whole page.
      if (!aligned(doc)) {
        const focused = doc.activeElement
        if (focused && focused !== doc.body && doc.body.contains(focused)) {
          showElement(doc, focused)
          remember(doc)
        } else showPage(doc, currentPage(doc)) // A resize puts the remembered passage back itself.
      }
      if (pendingNavigation.current || !intentional.current) return
      if (scrolling(doc)) {
        remember(doc)
        recordTurn()
      }
      const token = captureSequence.current
      // Measured now: a reader who leaves mid-scroll takes the page away before the refinement.
      const reached = scrolling(doc) ? baseLocator(doc) : undefined
      const end = !!reached && index === navigationIndex.last && chapterProgress(doc) >= 1
      capture.schedule(() => {
        if (!intentional.current || token !== captureSequence.current) return
        intentional.current = false
        void report(doc)
      }, reached && (() => {
        void saveLocation(reached, end).catch(() => setNotice(callbacks.current.t('Could not save reading position')))
      }))
    }
    // A font swap can repaginate the iframe without resizing its viewport.
    // Wait for the new layout and use the latest passage if a user turned meanwhile.
    const reanchor = () => {
      cancelAnimationFrame(resizeFrame)
      resizeFrame = requestAnimationFrame(() => {
        const range = warm.current
        if (!pendingNavigation.current && range && doc.body.contains(range.startContainer)) displayRange(doc, range)
        setLayout(count => count + 1)
      })
    }
    const resize = () => {
      const newWidth = doc.documentElement.clientWidth
      const newHeight = doc.documentElement.clientHeight
      if (width === newWidth && height === newHeight) return
      width = newWidth
      height = newHeight
      if (pendingNavigation.current) return
      intentional.current = false
      capture.cancel()
      reanchor()
    }
    const selectionChanged = () => {
      const selection = doc.getSelection()
      const quote = selection?.toString() ?? ''
      if (selection && !selection.isCollapsed && selection.rangeCount === 1 && quote.trim()) {
        const range = selection.getRangeAt(0).cloneRange()
        const box = range.getBoundingClientRect()
        const low = box.top > doc.documentElement.clientHeight - box.bottom
        // Adjusting a selection keeps the comment being written about it.
        if (!selectedRef.current) setComment('')
        setSelected({ range, quote, low })
      } else {
        // Keep the captured range when the toolbar takes focus away from the iframe.
        if (doc.hasFocus()) setSelected(null)
      }
    }
    let dismissing = false
    const press = () => {
      // A click that only puts a selection away is not a page turn.
      dismissing = !!doc.getSelection()?.toString()
      deliberate()
    }
    const edgeTurn = (event: MouseEvent) =>
      event.button !== 0 ||
        event.ctrlKey || event.metaKey || event.shiftKey || event.altKey ||
        (event.target as Element | null)?.closest?.('a[href], button, input, select, textarea, summary, audio, video')
        ? 0 : pageTap(event.clientX, doc.documentElement.clientWidth, taps.current, rtl)
    const mouseDown = (event: MouseEvent) => {
      // Quick clicks on an edge keep turning pages: without this the second one selects a word.
      if (event.detail > 1 && edgeTurn(event)) event.preventDefault()
    }
    const clickPage = (event: MouseEvent) => {
      const turn = edgeTurn(event)
      if (dismissing || doc.getSelection()?.toString() || doc.documentElement.dataset.zoom) return
      if (!turn) {
        if (quietRef.current && event.clientX >= doc.documentElement.clientWidth / 3 &&
            event.clientX <= doc.documentElement.clientWidth * 2 / 3) setQuiet(false)
        return
      }
      page(turn)
    }
    const link = (event: MouseEvent) => {
      const item = (event.target as Element | null)?.closest?.('[data-quire-link]')
      if (!item) {
        clickPage(event)
        return
      }
      event.preventDefault()
      const href = item.getAttribute('data-quire-link')!
      if (item.hasAttribute('data-quire-external')) {
        externalTrigger.current = item as HTMLElement
        reader.current?.focus({preventScroll: true})
        setExternal(href)
        return
      }
      const target = resource(href)
      if (target < 0) {
        setNotice(callbacks.current.t('Reference unavailable'))
        return
      }
      const base = baseLocator(doc)
      const range = viewportRange(doc)
      const fragment = href.includes('#') ? href.substring(href.indexOf('#') + 1) : undefined
      go({ index: target, fragment })
      history.current.push(latest.current?.href === base.href ? latest.current : base)
      if (range) {
        const entry = history.current.length - 1
        void captureRange(doc, base, range, range.toString(), true).then(position => {
          if (position && history.current.length > entry && history.current[entry]?.href === base.href) {
            history.current[entry] = position
          }
        })
      }
    }
    const startTouch = (event: TouchEvent) => {
      const first = event.touches[0]
      touch = undefined
      if (event.touches.length === 1 && first && !doc.documentElement.dataset.zoom) {
        const nested: Array<[Element, number]> = []
        for (let node = event.target as Element | null; node && node !== doc.body; node = node.parentElement) {
          if (node.scrollWidth > node.clientWidth) nested.push([node, node.scrollLeft])
        }
        touch = {x: first.clientX, y: first.clientY, target: event.target, nested}
      }
      deliberate()
    }
    const endTouch = (event: TouchEvent) => {
      const first = event.changedTouches[0]
      if (touch && first && !doc.getSelection()?.toString()) {
        const deltaX = first.clientX - touch.x
        const deltaY = first.clientY - touch.y
        if (Math.abs(deltaX) > 65 && Math.abs(deltaY) < 35 &&
          !touch.nested.some(([node, start]) => node.scrollLeft !== start) &&
          !scrollsInside(touch.target, -deltaX, -deltaY)) {
          turnFromEdge(deltaX < 0 ? 1 : -1)
        }
      }
      touch = undefined
    }
    const cancelTouch = () => { touch = undefined }
    const wheel = (event: WheelEvent) => {
      // One wheel or trackpad gesture turns one page, however many events it sends.
      if (event.ctrlKey || doc.documentElement.dataset.zoom) return
      const {x, y} = wheelPixels(event, doc)
      if (scrollsInside(event.target, x, y)) return
      if (scrolling(doc)) { deliberate(); return }
      const swipe = wheelTurn.current(x, y, event.timeStamp)
      if (!swipe) return
      if (swipe.sideways) turnFromEdge(swipe.turn)
      else page(swipe.turn)
    }
    const key = (event: globalThis.KeyboardEvent) => handleReaderKey.current(event)
    doc.addEventListener('scroll', scroll, { passive: true })
    doc.addEventListener('wheel', wheel, { passive: true })
    doc.addEventListener('pointerdown', press, { passive: true })
    doc.addEventListener('touchstart', startTouch, { passive: true })
    doc.addEventListener('touchend', endTouch, { passive: true })
    doc.addEventListener('touchcancel', cancelTouch)
    doc.addEventListener('selectionchange', selectionChanged)
    doc.addEventListener('click', link)
    doc.addEventListener('mousedown', mouseDown)
    doc.addEventListener('keydown', key)
    doc.defaultView?.addEventListener('resize', resize)
    doc.fonts?.addEventListener('loadingdone', reanchor)
    return () => {
      capture.flush()
      cancelAnimationFrame(resizeFrame)
      doc.removeEventListener('scroll', scroll)
      doc.removeEventListener('wheel', wheel)
      doc.removeEventListener('pointerdown', press)
      doc.removeEventListener('touchstart', startTouch)
      doc.removeEventListener('touchend', endTouch)
      doc.removeEventListener('touchcancel', cancelTouch)
      doc.removeEventListener('selectionchange', selectionChanged)
      doc.removeEventListener('click', link)
      doc.removeEventListener('mousedown', mouseDown)
      doc.removeEventListener('keydown', key)
      doc.defaultView?.removeEventListener('resize', resize)
      doc.fonts?.removeEventListener('loadingdone', reanchor)
    }
  }, [active, epub, index])

  useEffect(() => {
    const flush = () => capture.flush()
    window.addEventListener('pagehide', flush)
    return () => { window.removeEventListener('pagehide', flush); capture.flush() }
  }, [capture])

  useEffect(() => {
    setResult(-1)
    setResultPage(0)
    setSearchMore(false)
    setSearchSkipped(0)
    if (!query.trim()) {
      setBatch({query, boundary, results: []})
      setSearchPending(false)
      return
    }
    setSearchPending(true)
    const results: typeof searchResults = []
    let chapter = 0
    let skipped = 0
    let scheduled: number
    let shown = 0
    let shownAt = -Infinity
    function scan() {
      const item = epub.spine[chapter]
      if (!item || (boundary && chapter > boundary.index) || results.length > searchLimit) {
        setBatch({query, boundary, results: results.slice(0, searchLimit)})
        setSearchMore(results.length > searchLimit)
        setSearchSkipped(skipped)
        setSearchPending(false)
        return
      }
      try {
        results.push(...search.chapter(chapter, query, 1 + searchLimit - results.length, boundary))
      } catch { skipped++ }
      if (results.length > shown && performance.now() - shownAt >= 250) {
        shown = results.length
        shownAt = performance.now()
        const partial = {query, boundary, results: results.slice(0, searchLimit)}
        // Continuing past the limit scans again from the start: keep the longer list meanwhile.
        setBatch(previous => previous.query === query && previous.boundary === boundary
          && previous.results.length >= partial.results.length ? previous : partial)
      }
      chapter++
      scheduled = window.setTimeout(scan, 0)
    }
    scheduled = window.setTimeout(scan, 200)
    return () => clearTimeout(scheduled)
  }, [epub, query, search, searchLimit, boundary])

  function openResult(next: number) {
    if (!searchResults[next]) return
    setResult(next)
    setResultPage(Math.floor(next / 50))
    const hit = searchResults[next]
    explore({index: hit.index, find: { query, occurrence: hit.occurrence }, keepProgress: true})
  }
  function find(direction: number) {
    if (searchPending || !searchResults.length) return
    const start = result < 0 ? (direction > 0 ? -1 : 0) : result
    const next = (start + direction + searchResults.length) % searchResults.length
    openResult(next)
  }

  function refreshAppearance() {
    const next = {...globalPreferences.current, ...editionOverride.current}
    preferencesRef.current = next
    const doc = active?.doc
    const range = doc && (warm.current ?? remember(doc))
    intentional.current = false
    if (style.current) applyStyles(style.current, next)
    if (range && doc?.body.contains(range.startContainer)) displayRange(doc, range)
    setPreferences(next)
  }

  function saveAppearance(local: boolean) {
    refreshAppearance()
    preferenceWrites.set(local ? 'reader-edition:' + bookId : 'reader',
      local ? editionOverride.current : globalPreferences.current)
  }

  function changePreferences(patch: Partial<ReaderPreferences>) {
    const local = !!editionOverride.current && !('layout' in patch || 'palette' in patch)
    if (local) editionOverride.current = {...editionOverride.current, ...patch}
    else globalPreferences.current = {...globalPreferences.current, ...patch}
    saveAppearance(local)
  }

  function applyPreset(preset: ReaderPreferences) {
    const {palette, layout, ...type} = preset
    if (editionOverride.current) {
      // Typography for this edition must never rewrite the library default.
      editionOverride.current = {...type, paragraphSpacing: type.paragraphSpacing, paragraphIndent: type.paragraphIndent}
      saveAppearance(true)
      changePreferences({palette, layout})
    } else {
      globalPreferences.current = preset
      saveAppearance(false)
    }
  }

  function toggleEdition(enabled: boolean) {
    editionOverride.current = enabled ? {} : null
    setEdition(enabled)
    saveAppearance(true)
  }

  function magnify(ratio: number) {
    if (!active) return
    const doc = active.doc
    if (ratio === 1) delete doc.documentElement.dataset.zoom
    else doc.documentElement.dataset.zoom = String(ratio)
    doc.dispatchEvent(new Event('quire-zoom'))
    setZoom(ratio)
    if (ratio > 1 && window.matchMedia?.('(max-width: 670px)').matches) closePanel()
  }

  useEffect(() => {
    const observer = new MutationObserver(() => {
      if (preferencesRef.current.palette === 'auto' && settingsReady) refreshAppearance()
    })
    observer.observe(document.documentElement, {attributes: true, attributeFilter: ['data-theme']})
    return () => observer.disconnect()
  }, [active, settingsReady])

  async function copyQuote(text: string) {
    try {
      await navigator.clipboard.writeText(`“${text}”\n— ${[author, title].filter(Boolean).join(', ')}`)
      setNotice(t('Quote copied'))
    } catch { setNotice(t('Could not copy quote')) }
  }

  async function addHighlight() {
    if (!selected || !active || busy) return
    setBusy(true)
    try {
      const { doc } = active
      const captured = await captureRange(doc, baseLocator(doc), selected.range, selected.quote)
      if (!captured) throw new Error('Selection changed')
      const input = {locator: JSON.stringify(captured), text: selected.quote, colour, comment: comment.trim() || null}
      await onCreateHighlight(input)
      if (!canSyncHighlight(input)) setNotice(t('Saved locally. This passage is too large to sync.'))
      doc.getSelection()?.removeAllRanges()
      setSelected(null)
      setComment('')
      frame.current?.focus()
    } catch { setNotice(t('Could not save passage')) }
    finally { setBusy(false) }
  }

  function endEdit(id: string) {
    setDrafts(previous => { const next = {...previous}; delete next[id]; return next })
    setEditing(null)
  }

  async function updatePassage(item: ReaderHighlight, remove = false) {
    if (busy) return
    setBusy(true)
    try {
      if (remove) {
        const restore = await onDeleteHighlight?.(item.id)
        setRestorePassage(() => restore || undefined)
        // The data layer clears history on deletion. Do not retain old notes in the panel.
        setCommentVersions(previous => { const next = {...previous}; delete next[item.id]; return next })
        setRelinkUndo(previous => { const next = {...previous}; delete next[item.id]; return next })
        if (openedPassage?.id === item.id) setOpenedPassage(null)
        setEditing(null)
      } else {
        await onEditHighlight?.(item.id, { colour, comment: (drafts[item.id] ?? item.comment ?? '').trim() || null })
        endEdit(item.id)
      }
    } catch { setNotice(t('Could not save passage')) }
    finally { setBusy(false) }
  }

  async function loadComments(id: string) {
    try {
      const versions = await readerStorage.commentHistory(id)
      setCommentVersions(rows => ({...rows, [id]: versions}))
    } catch {
      setCommentVersions(previous => { const next = {...previous}; delete next[id]; return next })
      setNotice(t('Could not load comment history'))
    }
  }

  async function bookmarkPosition() {
    if (!active) return
    const range = warm.current ?? viewportRange(active.doc)
    const base = baseLocator(active.doc)
    const exact = range ? await captureRange(active.doc, base, range, range.toString(), true) : undefined
    return exact ?? base
  }
  async function relinkPassage() {
    if (!relinking || !active || result < 0 || !onEditHighlight) return
    const hit = searchResults[result]
    if (active.index !== hit.index || pendingNavigation.current) return
    setBusy(true)
    try {
      const {text, chunks} = searchableText(active.doc.body)
      const match = findMatches(text, query, hit.occurrence + 1)[hit.occurrence]
      const range = match && matchRange(active.doc, chunks, match)
      const exact = range && await captureRange(active.doc, locatorAt(hit.index, chapterProgress(active.doc)), range, relinking.text)
      if (!exact) throw new Error('Passage unavailable')
      const undo = {...relinkUndo, [relinking.id]: relinking.locator}
      await onEditHighlight(relinking.id, {locator: JSON.stringify(exact)}, relinking.locator)
      setRelinkUndo(undo)
      setRelinking(null)
      setNotice(t('Passage relinked'))
    } catch { setNotice(t('Could not relink passage')) }
    finally { setBusy(false) }
  }
  async function undoRelink(item: ReaderHighlight) {
    const old = relinkUndo[item.id]
    if (!old || !onEditHighlight) return
    setBusy(true)
    try {
      await onEditHighlight(item.id, {locator: old}, null)
      const undo = {...relinkUndo}; delete undo[item.id]
      setRelinkUndo(undo)
    } catch { setNotice(t('Could not relink passage')) }
    finally { setBusy(false) }
  }

  async function updatePause(action: 'save' | 'note' | 'remove') {
    if (busy) return
    setBusy(true)
    try {
      let mark: PauseBookmark | null = null
      if (action === 'note' && pause) mark = {...pause, note: note.trim()}
      if (action === 'save' && active) {
        const { doc } = active
        // Opening this panel can reflow the spread. Keep the passage that led
        // to the current view, which may be on its facing page.
        const range = warm.current && doc.body.contains(warm.current.startContainer) ? warm.current : viewportRange(doc)
        const base = baseLocator(doc)
        const current = range ? await captureRange(doc, base, range, range.toString(), true) : undefined
        mark = {locator: JSON.stringify(current ?? base), note: note.trim(), passage: current?.text?.highlight?.trim().slice(0, 500) ?? ''}
      }
      await readerStorage.setBookmark(bookId, mark)
      setPause(mark ?? undefined)
      if (!mark) setNote('')
    } catch { setNotice(t('Could not save pause bookmark')) }
    finally { setBusy(false) }
  }

  function returnToPause() {
    const target = parseLocator(pause?.locator)
    if (!target) return
    const targetIndex = resource(target.href)
    if (targetIndex < 0) {
      setNotice(t('Pause location unavailable'))
      return
    }
    explore({index: targetIndex, locator: target})
    closePanel()
  }

  function backFromLink() {
    const target = history.current.pop()
    if (target) go({index: resource(target.href), locator: target})
  }

  function toggle(next: Panel, trigger: HTMLButtonElement) {
    setFinished(false)
    if (panel === next) {
      closePanel()
    } else {
      panelTrigger.current = trigger
      setPanel(next)
    }
    setEditing(null)
    setOpenedPassage(null)
  }

  async function fullscreen() {
    try {
      if (document.fullscreenElement === reader.current) await document.exitFullscreen()
      else await reader.current?.requestFullscreen()
    } catch { setNotice(t('Fullscreen unavailable')) }
  }

  const chapterSection = panel === 'contents'
    ? currentSection(navigationIndex.sections.get(index), active?.doc, warm.current)
    : undefined
  const searchTerm = tocSearch.trim().toLocaleLowerCase()
  function matchesToc(item: Epub['toc'][number]): boolean {
    return item.title.toLocaleLowerCase().includes(searchTerm) || item.children.some(matchesToc)
  }
  const toc = (items: Epub['toc']): React.ReactNode => <ol className="qr-toc">
    {items.filter(matchesToc).map((item, position) => {
      const target = resource(item.href)
      const nested = item.children.filter(matchesToc)
      return <li key={position}>
        <button type="button" aria-current={item === chapterSection ? 'location' : undefined} disabled={target < 0}
          onClick={() => { explore({index: target, fragment: item.href.split('#')[1]}); closePanel() }}>{item.title}</button>
        {nested.length ? <details key={searchTerm} open>
          <summary>{t('Subsections')} · {nested.length}</summary>{toc(nested)}
        </details> : null}
      </li>
    })}
  </ol>
  const colourName = (item: ReaderColour) => option(item) + (legend[item] ? ' · ' + legend[item] : '')
  const colourSelect = <select aria-label={t('Colour')} value={colour} onChange={event => setColour(event.target.value as ReaderColour)}>
    {colours.map(item => <option key={item} value={item}>{colourName(item)}</option>)}
  </select>
  const tools: [Panel, IconName, string][] = [
    ['contents', 'contents', 'Contents'], ['find', 'search', 'Find'], ['type', 'type', 'Appearance'],
    ['pause', 'pause', 'Pause & return'], ['passages', 'passages', 'Passages'],
  ]
  const time = toolsSettings.footer === 'Time remaining'
    ? readingTime(lengths, index, finished ? 1 : active ? currentPage(active.doc) / pageCount(active.doc) : 0, toolsSettings.pace, navigationIndex.isLinear) : undefined
  const footerText = toolsSettings.footer === 'Chapter' ? chapterName(index)
    : toolsSettings.footer === 'Page in chapter' && active ? (Math.floor(currentPage(active.doc)) + 1) + ' / ' + pageCount(active.doc)
    : toolsSettings.footer === 'None' ? '' : time ? t('Chapter') + ' ≈' + formatDuration(time.chapter * 60, lang) +
      (time.total != null ? ' · ' + t('Book') + ' ≈' + formatDuration(time.total * 60, lang) : '') : undefined
  const panelName = panel === 'help' ? 'More actions' : panel === 'contents' ? 'Contents' : panel === 'find' ? 'Find' : panel === 'type' ? 'Appearance'
    : panel === 'pause' ? 'Pause & return' : 'Passages'
  const fixed = active?.doc.documentElement.hasAttribute('data-quire-fixed')
  const palette = pagePalette(preferences)
  const hidden = quiet && !panel && !selected && !external && !mountFailure
  const leftLabel = t(rtl ? 'Next page' : 'Previous page')
  const rightLabel = t(rtl ? 'Previous page' : 'Next page')

  function adjacentAction(direction: number) {
    if (!mountFailure) { page(direction); return }
    const next = adjacent(index, direction)
    if (next >= 0) go({index: next, fraction: direction > 0 ? 0 : 1})
  }
  function footerButton(side: -1 | 1) {
    const direction = rtl ? -side : side
    const name = t(direction > 0 ? 'Next' : 'Previous')
    return <button type="button" className="qr-tool" aria-label={name} title={name}
      disabled={mountFailure && adjacent(index, direction) < 0}
      onClick={() => adjacentAction(direction)}><Icon name={side < 0 ? 'back' : 'next'} /></button>
  }

  return <section className={hidden ? 'qr-reader qr-quiet' : 'qr-reader'} ref={reader} tabIndex={-1} onKeyDown={keyAction}
    style={{'--qr-page': palette.background, '--qr-page-ink': palette.text} as CSSProperties} aria-label={t('Reader')}>
    <header className="qr-bar">
      <button type="button" className="qr-tool" aria-label={t('Close book')} title={t('Close book')} onClick={() => { capture.flush(); onBack() }}><Icon name="back" /></button>
      <h1>{title}</h1>
      <div className="qr-tools">
        {tools.map(([name, icon, label]) => <button key={name} data-panel={name} type="button" className="qr-tool" aria-label={t(label)} title={t(label)}
          aria-pressed={panel === name} onClick={event => toggle(name, event.currentTarget)}><Icon name={icon} /><span>{t(label)}</span></button>)}
        <button type="button" className="qr-tool" aria-keyshortcuts="f" aria-label={t('Hide controls')}
          disabled={!!panel || !!selected || !!external || mountFailure} title={t('Hide controls') + ' (F)'} onClick={toggleQuiet}>◫</button>
        {document.fullscreenEnabled && <button type="button" className="qr-tool" aria-label={t('Fullscreen')} title={t('Fullscreen')}
          onClick={() => void fullscreen()}><Icon name="expand" /></button>}
        <button type="button" className="qr-tool" aria-keyshortcuts="?" data-panel="help" title={t('More actions') + ' (?)'}
          aria-label={t('More actions')} aria-pressed={panel === 'help'} onClick={e => toggle('help', e.currentTarget)}><Icon name="more" /></button>
      </div>
    </header>
    <div className="qr-body">
      {hidden && <button className="qr-reveal" type="button" aria-keyshortcuts="f" onClick={toggleQuiet}>{t('Show controls')}</button>}
      {zoom > 1 && fixed && <button type="button" className="qr-fit" onClick={() => magnify(1)}>{t('Fit page')}</button>}
      {mountFailure && <div className="qr-failure" role="alert">
        <p>{t('Chapter unavailable')} · {index + 1}</p>
        <div className="qr-actions">
          <button type="button" disabled={adjacent(index, -1) < 0} onClick={() => adjacentAction(-1)}>{t('Previous chapter')}</button>
          <button type="button" onClick={() => setRetry(value => value + 1)}>{t('Retry')}</button>
          <button type="button" disabled={adjacent(index, 1) < 0} onClick={() => adjacentAction(1)}>{t('Skip chapter')}</button>
        </div>
      </div>}
      <div className="qr-pages" aria-hidden={mountFailure} inert={mountFailure || !!external}>
        <button type="button" className="qr-page-edge" aria-label={leftLabel} title={leftLabel}
          onClick={() => clickGutter(-1)}><Icon name="back" /></button>
        <iframe className={`qr-frame${!fixed && preferences.layout === 'auto' ? ' qr-frame-spread' : ''}`}
          title={title} ref={frame} sandbox={readerSandbox} srcDoc={chapterShell}
          onLoad={() => setLoaded(true)} referrerPolicy="no-referrer" />
        {guide && !fixed && !mountFailure && <span aria-hidden="true" className="qr-guide"
          style={{top: guideLine + '%', height: guideWidth + 'px', background: palette.link}} />}
        <button type="button" className="qr-page-edge" aria-label={rightLabel} title={rightLabel}
          onClick={() => clickGutter(1)}><Icon name="next" /></button>
      </div>
      {panel && <aside className="qr-panel" aria-label={t(panelName)}>
        <header><h2 tabIndex={-1} ref={panelHeading}>{t(panelName)}</h2><button type="button" aria-label={t('Close panel')} onClick={closePanel}>×</button></header>
        {panel === 'help' && <>
          <div className="qr-actions">
            <button type="button" onClick={() => {setMapOpen(true); setPanel('contents')}}>{t('Book map')}</button>
            <button type="button" onClick={() => {setBoundary(pastBoundary(index, active?.doc, warm.current)); setRelinking(null); setPanel('find')}}>{t('Past mentions')}</button>
            <button type="button" onClick={() => setPanel('pause')}>{t('Stopping places')}</button>
          </div>
          <h3>{t('Keyboard shortcuts')}</h3>
          <dl className="qr-shortcuts">
          {[['Previous page', rtl ? '→' : '←', '↑', 'PageUp', 'Shift + ' + t('Space')], ['Next page', rtl ? '←' : '→', '↓', 'PageDown', t('Space')],
            ['Contents','C'], ['Find','/'], ['Appearance','A'], ['Pause & return','B'], ['Hide controls','F'],
            ...(document.fullscreenEnabled ? [['Fullscreen','Shift + F']] : []), ['Keyboard shortcuts','?'], ['Close panel','Esc']].map(([label, ...keys]) =>
              <div key={label}><dt>{keys.map(key => <kbd key={key}>{key}</kbd>)}</dt><dd>{t(label)}</dd></div>)}
        </dl></>}
        {panel === 'contents' && <>
          <Reference epub={epub} t={t}
            current={() => active ? readingReference(epub, index, active.doc, warm.current) : ''}
            jump={(target, block) => { explore({index: target, block}); closePanel() }} />
          <button type="button" aria-pressed={mapOpen} onClick={() => setMapOpen(open => !open)}>{t('Book map')}</button>
          {!mapOpen && <label className="qr-fields">{t('Search contents')}<input type="search" value={tocSearch} onChange={e => setTocSearch(e.target.value)} /></label>}
          {!mapOpen && searchTerm && epub.toc.length > 0 && !epub.toc.some(matchesToc) && <p role="status">{t('No matches')}</p>}
          {mapOpen && <BookMap current={index} currentHref={chapterSection?.href} lengths={lengths} epub={epub} storage={readerStorage} bookId={bookId} t={t}
            nav={navigationIndex} highlights={passages.sorted}
            jump={(target, fragment, mark) => {
              if (mark?.highlight) void openHighlight(mark.highlight)
              else explore({index: target, fragment, locator: mark?.locator})
              closePanel()
            }} />}
        </>}
        {panel === 'contents' && !mapOpen && (epub.toc.length ? toc(epub.toc) : <ol className="qr-toc">
          {epub.spine.map((chapter, position) => (t('Chapter') + ' ' + (position + 1)).toLocaleLowerCase().includes(searchTerm) && <li key={chapter.href}>
            <button type="button" aria-current={position === index ? 'location' : undefined}
              onClick={() => { explore({index: position}); closePanel() }}>{t('Chapter')} {position + 1}</button>
          </li>)}
        </ol>)}
        {panel === 'find' && <form onSubmit={event => { event.preventDefault(); find(1) }}>
          <label>{t('Find in book')} <input type="search" ref={findInput} value={query} readOnly={!!relinking} onChange={event => { setQuery(event.target.value); setSearchLimit(1000) }} /></label>
          {!relinking && <label><input type="checkbox" checked={!!boundary} disabled={!active}
            onChange={event => {
              setSearchLimit(1000)
              setBoundary(event.target.checked ? pastBoundary(index, active?.doc, warm.current) : undefined)
            }} />{t('Past mentions')}</label>}
          {boundary && !relinking && <details open={termsOpen} onToggle={e => setTermsOpen(e.currentTarget.open)}>
            <summary>{t('Recurring names and terms')}</summary>
            {termsOpen && <PastTerms epub={epub} boundary={boundary} t={t} choose={term => {setQuery(term); setSearchLimit(1000)}} />}
          </details>}
          <p role="status">{searchPending ? t('Searching…') : !query.trim() ? '' :
            !searchResults.length ? t('No matches') : result < 0 ? t('Matches') + ' · ' + searchResults.length :
              (result + 1) + ' / ' + searchResults.length}</p>
          <div className="qr-actions">
            <button type="button" disabled={searchPending || !searchResults.length} onClick={() => find(-1)}>{t('Previous')}</button>
            <button type="submit" disabled={searchPending || !searchResults.length}>{t('Next')}</button>
          </div>
          {matchingBatch && searchSkipped > 0 && <p role="status">{t('Some chapters could not be searched')}: {searchSkipped}</p>}
          {matchingBatch && searchMore && <><p role="status">{t('Search limit reached. Continue to search the rest of the book.')}</p><button type="button" disabled={searchPending} onClick={() => setSearchLimit(value => value + 1000)}>{t('Find more results')}</button></>}
          <ol className="qr-search-results" start={resultPage * 50 + 1}>
            {searchResults.slice(resultPage * 50, (resultPage + 1) * 50).map((hit, offset) => <li key={`${hit.index}:${hit.occurrence}`}>
              {(offset === 0 || searchResults[resultPage * 50 + offset - 1].index !== hit.index) &&
                <h3>{chapterName(hit.index)} · {searchResults.filter(row => row.index === hit.index).length}</h3>}
              <button type="button" aria-current={result === resultPage * 50 + offset ? 'location' : undefined} onClick={() => openResult(resultPage * 50 + offset)}>
                {hit.context}
              </button>
            </li>)}
          </ol>
          <div className="qr-actions">
            {matchingBatch && resultPage > 0 && <button type="button" onClick={() => setResultPage(value => value - 1)}>{t('Previous results')}</button>}
            {(resultPage + 1) * 50 < searchResults.length && <button type="button" onClick={() => setResultPage(value => value + 1)}>{t('Next results')}</button>}
          </div>
          {relinking && <div className="qr-fields">
            <blockquote>{relinking.text}</blockquote>
            <button type="button" disabled={busy || result < 0} onClick={() => void relinkPassage()}>{t('Relink at this result')}</button>
            <button type="button" onClick={() => setRelinking(null)}>{t('Cancel relink')}</button>
          </div>}
        </form>}
        {settingsReady && panel === 'type' && <>
          <Appearance tools={toolsSettings} update={updateTools} apply={applyPreset} preferences={preferences} lang={lang} doc={active?.doc}
            edition={edition} setEdition={toggleEdition} change={changePreferences} zoom={zoom} setZoom={magnify} />
          {!fixed && <div className="qr-fields">
            <label className="qr-check"><input type="checkbox" checked={guide} onChange={event => setGuide(event.target.checked)} />{t('Reading guide')}</label>
            {guide && <>
              <label>{t('Guide position')} <input type="range" min="2" max="98" step="1" value={guideLine} onChange={event => setGuideLine(+event.target.value)} /></label>
              <label>{t('Guide thickness')} <input type="range" min="1" max="8" value={guideWidth} onChange={event => setGuideWidth(+event.target.value)} /></label>
              <p>{t('Move with Alt + ↑ or ↓. Escape turns the guide off.')}</p>
            </>}
          </div>}
        </>}
        {settingsReady && panel === 'pause' && <div className="qr-fields">
          {pause?.passage && <blockquote>{pause.passage}</blockquote>}
          <label>{t('Private note')} <textarea value={note} onChange={event => setNote(event.target.value)} maxLength={4000} /></label>
          <div className="qr-actions">
            <button type="button" disabled={busy || !active} onClick={() => void updatePause('save')}>{pause ? t('Replace at current position') : t('Save current position')}</button>
            {pause && <>
              <button type="button" onClick={returnToPause}>{t('Return to saved passage')}</button>
              <button type="button" disabled={busy} onClick={() => void updatePause('note')}>{t('Save note')}</button>
              <button type="button" disabled={busy} onClick={async () => {
                if (!(pause.note || note.trim()) || await ask(t('Remove this bookmark and its note?'),
                  {confirm: t('Remove bookmark'), cancel: t('Cancel'), destructive: true})) void updatePause('remove')
              }}>{t('Remove bookmark')}</button>
            </>}
          </div>
          <PauseSync storage={readerStorage} bookId={bookId} local={pause ?? null} request={pauseRequest} t={t}
            apply={async mark => { await readerStorage.setBookmark(bookId, mark); setPause(mark ?? undefined); setNote(current => current === (pause?.note ?? '') ? mark?.note ?? '' : current) }} />
          <ReadingBreak key={index} lang={lang} epub={epub} replica={readerStorage} bookId={bookId} locator={active ? baseLocator(active.doc) : undefined} t={t} />
          <NamedBookmarks storage={readerStorage} bookId={bookId} t={t} capture={active ? bookmarkPosition : undefined}
            jump={raw => { const target = parseLocator(raw); explore({index: target ? resource(target.href) : -1, locator: target}); closePanel() }} />
        </div>}
        {panel === 'passages'  && <div className="qr-passages">
          {openedPassage && <blockquote>{openedPassage.text}</blockquote>}
          {!highlights.length && <><p>{t('No saved passages')}</p>
            <p>{t('On pages with selectable text, select a passage and choose Save highlight.')}</p></>}
          {passages.sorted.map((item, i) => {
            const mark = colourOf(item), chapter = passages.chapterOf.get(item.id)
            return <article key={item.id} aria-label={targetName(t('Passages'), item.text, i)}>
            {oversized.has(item.id) && <p>{t('Saved locally. This passage is too large to sync.')}</p>}
            <blockquote>{item.text}</blockquote>
            <p className="qr-passage-mark" data-colour={mark}>{colourName(mark)}{chapter !== undefined && ' · ' + chapterName(chapter)}</p>
            {item.comment && <FormattedNote text={item.comment} />}
            {editing === item.id ? <div className="qr-fields">
              <label>{t('Colour')} {colourSelect}</label>
              <label>{t('Comment')} <textarea value={drafts[item.id] ?? item.comment ?? ''} onChange={event => setDrafts({...drafts, [item.id]: event.target.value})} maxLength={4000} /></label>
              <div className="qr-actions">
                <button type="button" disabled={busy} onClick={() => void updatePassage(item)}>{t('Save')}</button>
                <button type="button" onClick={() => endEdit(item.id)}>{t('Cancel')}</button>
              </div>
            </div> : <div className="qr-actions">
              <button type="button" aria-label={passages.sorted.length > 1 ? targetName(t('Go to passage'), item.text, i) : undefined} onClick={() => void openHighlight(item)}>{t('Go to passage')}</button>
              <button type="button" aria-label={passages.sorted.length > 1 ? targetName(t('Copy quote'), item.text, i) : undefined} onClick={() => void copyQuote(item.text)}>{t('Copy quote')}</button>
              {onEditHighlight && <button type="button" aria-label={passages.sorted.length > 1 ? targetName(t('Find candidates'), item.text, i) : undefined} onClick={() => { setRelinking(item); setBoundary(undefined); setQuery(item.text); setSearchLimit(1000); setPanel('find') }}>{t('Find candidates')}</button>}
              {onEditHighlight && relinkUndo[item.id] && <button type="button" disabled={busy} aria-label={passages.sorted.length > 1 ? targetName(t('Undo relink'), item.text, i) : undefined} onClick={() => void undoRelink(item)}>{t('Undo relink')}</button>}
              {onEditHighlight && <button type="button" aria-label={passages.sorted.length > 1 ? targetName(t('Edit'), item.text, i) : undefined} onClick={() => {
                setEditing(item.id)
                setColour(colourOf(item))
              }}>{t('Edit')}</button>}
              {onEditHighlight && <button type="button" aria-label={passages.sorted.length > 1 ? targetName(t('Previous comments (30 days)'), item.text, i) : undefined} onClick={() => void loadComments(item.id)}>{t('Previous comments (30 days)')}</button>}
              {onDeleteHighlight && <button type="button" className="danger" disabled={busy} aria-label={passages.sorted.length > 1 ? targetName(t('Delete'), item.text, i) : undefined} onClick={async () => {
                if (await ask(t('Delete this passage?'), {confirm: t('Delete'), cancel: t('Cancel'), destructive: true})) void updatePassage(item, true)
              }}>{t('Delete')}</button>}
            </div>}
            {commentVersions[item.id] && <div className="qr-fields">
              {!commentVersions[item.id].length && <p>{t('No previous comments')}</p>}
              {commentVersions[item.id].map(version => <div key={version.retained_at + ':' + version.updated_at}>
                <p>{version.comment}</p>
                <button type="button" disabled={busy} onClick={async () => {
                  setBusy(true)
                  try { await onEditHighlight?.(item.id, {comment: version.comment}); await loadComments(item.id) }
                  catch { setNotice(t('Could not save passage')) }
                  finally { setBusy(false) }
                }}>{t('Restore comment')}</button>
              </div>)}
              {commentVersions[item.id].length > 0 && <button type="button" onClick={async () => {
                if (!await ask(t('Clear the earlier comments on this passage?'),
                  {confirm: t('Clear comment history'), cancel: t('Cancel'), destructive: true})) return
                try { await readerStorage.clearCommentHistory(item.id); setCommentVersions(rows => ({...rows, [item.id]: []})) }
                catch { setNotice(t('Could not clear comment history')) }
              }}>{t('Clear comment history')}</button>}
            </div>}
          </article>})}
        </div>}
      </aside>}
    </div>
    {(finished || restorePassage || notice || external || (selected && editing === null)) &&
      <div className={`qr-overlay${selected?.low ? ' qr-above' : ''}${selected && editing === null ? ' qr-selection-overlay' : ''}`}>
      {finished && <div className="qr-notice">
        <strong role="status">{t('End of book')}</strong>
        <button type="button" className="primary" onClick={() => {capture.flush(); onBack()}}>{t('Done')}</button>
        <button type="button" onClick={() => {setFinished(false); setPanel('passages')}}>{t('Review passages')}</button>
        <a href="#/catalog/queue" onClick={() => capture.flush()}>{t('Reading queue')}</a>
        <button type="button" onClick={() => setFinished(false)}>{t('Dismiss')}</button>
        <div className="qr-reflection">
          <Reflection id={'book:' + bookId} title={title} storage={readerStorage} lang={lang} />
          <small>{profileLabels(lang)('local')}</small>
        </div>
      </div>}
      {restorePassage && <div className="qr-notice">
        <span role="status">{t('Passage deleted')}</span>
        <button type="button" disabled={busy} onClick={() => void undoDelete()}>{t('Undo')}</button>
        <button type="button" aria-label={t('Dismiss')} onClick={() => setRestorePassage(undefined)}>×</button>
      </div>}
      {notice && <p className="qr-notice" role="status">{notice} <button type="button" aria-label={t('Dismiss')} onClick={() => setNotice('')}>×</button></p>}
      {external && <div className="qr-notice" role="dialog" aria-label={t('Open external link') + ' · ' + new URL(external).hostname}>
        <a href={external} target="_blank" rel="noopener noreferrer"
          // After the browser has followed the link, not instead of it.
          onClick={() => window.setTimeout(dismissExternal)}>{t('Open external link')} · {new URL(external).hostname}</a>
        <button ref={externalCancel} type="button" onClick={dismissExternal}>{t('Cancel')}</button>
      </div>}
      {selected && editing === null && <form className="qr-selection" role="group" aria-label={t('Selected text')} onSubmit={event => {
        event.preventDefault()
        void addHighlight()
      }}>
        <SelectionLookup key={selected.quote.slice(0, 300)} quote={selected.quote} lang={lang} t={t}
          past={() => {
            setBoundary(pastBoundary(index, active?.doc, selected.range))
            // The search text has no readings printed above words, so the query has none either.
            const words = document.createElement('div')
            words.append(selected.range.cloneContents())
            setQuery(searchableText(words).text.trim().slice(0, 300))
            setSearchLimit(1000)
            setRelinking(null)
            dropSelection()
            setQuiet(false)
            setPanel('find')
          }} />
        <div className="qr-selection-actions">
          <div className="qr-selection-colour" data-colour={colour}>
            {colourSelect}
          </div>
          <button type="submit" className="primary" aria-label={t('Save highlight')} disabled={busy}>
            <span className="qr-selection-save-full">{t('Save highlight')}</span>
            <span className="qr-selection-save-short">{t('Save')}</span>
          </button>
          <button type="button" className="qr-selection-copy" aria-label={t('Copy quote')} title={t('Copy quote')}
            onClick={() => void copyQuote(selected.quote)}><Icon name="copy" /><span>{t('Copy quote')}</span></button>
          <button type="button" className="qr-selection-dismiss" aria-label={t('Dismiss')} title={t('Dismiss')} onClick={dismissSelection}><Icon name="close" /></button>
        </div>
        <label className="qr-selection-comment">
          {t('Comment')}
          <span className="qr-selection-field">
            <input value={comment} onChange={event => setComment(event.target.value)} maxLength={4000} enterKeyHint="done" />
            <kbd aria-hidden="true">↵</kbd>
          </span>
        </label>
      </form>}
    </div>}
    <footer className="qr-bar qr-footer">
      {history.current.length > 0 && <button type="button" className="qr-return" title={t('Back to previous position')} onClick={backFromLink}>{t('Back to previous position')}</button>}
      {footerButton(-1)}
      <BookPosition epub={epub} label={footerText} progress={progress} navigationIndex={navigationIndex} rtl={rtl} t={t}
        onSeek={(target, fraction) => explore({index: target, fraction})} />
      {footerButton(1)}
    </footer>
  </section>
}
