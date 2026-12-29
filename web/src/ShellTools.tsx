import { useEffect, useLayoutEffect, useRef, useState } from 'react'
import type { Highlight, Replica, ReplicaSnapshot, ShelfBook } from './data'
import { withDetails } from './details'
import { Icon } from './icons'
import { searchName, type Lists, type ShelfShortcut } from './ReadingLists'
import { authors } from './Shelf'
import { useModal } from './useModal'

type Route = { view: string; id: string }
type Translate = (key: string) => string
export function useStartPage(
  replica: Replica | null,
  route: Route,
  books: ShelfBook[],
  report: (msg: string) => void,
) {
  const [value, set] = useState('home')
  const launch = useRef(!location.hash)
  const currentBooks = useRef(books)
  currentBooks.current = books
  useEffect(() => {
    if (!replica) return
    let live = true
    void replica
      .getPreference<string>('start-page')
      .then((page) => {
        if (!live) return
        set(page || 'home')
        if (!launch.current || location.hash) return
        launch.current = false
        if (page === 'library') location.replace('#/library')
        if (page === 'last')
          void replica
            .getPreference<string>('last-reader')
            .then((key) => {
              if (live && !location.hash)
                location.replace(
                  key && currentBooks.current.some((b) => b.key === key && b.hasDownload)
                    ? '#/read/' + encodeURIComponent(key)
                    : '#/home',
                )
            })
            .catch(() => undefined)
      })
      .catch(() => undefined)
    return () => {
      live = false
    }
  }, [replica])
  useEffect(() => {
    if (route.view === 'read' && currentBooks.current.some((b) => b.key === route.id && b.hasDownload))
      void replica?.setPreference('last-reader', route.id).catch(() => undefined)
  }, [route, replica])
  return [
    value,
    (next: string) => {
      if (!replica) return
      void replica.setPreference('start-page', next).then(
        () => set(next),
        () => report('Storage is unavailable.'),
      )
    },
  ] as const
}

// Keep positions in the account's workspace only. A lazy page can take several frames to reach its full height.
export function useScrollMemory(route: Route) {
  const positions = useRef(new Map<string, number>())
  useLayoutEffect(() => {
    const key = route.view + '/' + route.id
    if (route.view === 'read') return
    const saved = positions.current.get(key) ?? 0
    let y = saved
    let restoring = true
    const scroll = () => {
      if (!restoring) y = window.scrollY
    }
    const restore = () => {
      window.scrollTo(0, saved)
      if (window.scrollY >= saved) stop()
    }
    const observer = new ResizeObserver(restore)
    const stop = () => {
      restoring = false
      observer.disconnect()
    }
    const timer = window.setTimeout(stop, 1500)
    observer.observe(document.body)
    const frame = requestAnimationFrame(restore)
    window.addEventListener('scroll', scroll)
    window.addEventListener('wheel', stop)
    window.addEventListener('pointerdown', stop)
    window.addEventListener('keydown', stop)
    return () => {
      stop()
      clearTimeout(timer)
      cancelAnimationFrame(frame)
      positions.current.set(key, y)
      window.removeEventListener('scroll', scroll)
      window.removeEventListener('wheel', stop)
      window.removeEventListener('pointerdown', stop)
      window.removeEventListener('keydown', stop)
    }
  }, [route])
}

type Tools = {
  data: ReplicaSnapshot
  t: Translate
  view: string
  lang: string
  replica: Replica | null
  lists?: Lists
  collapsed: boolean
  toggle: () => void
  onShortcut: (value: ShelfShortcut) => void
  onCatalog: (value: string) => void
  details: (id: string) => void
  read: (id: string, h?: Highlight) => void
  choose: () => void
  /** The server turns PDFs into EPUBs, so the picker takes both. */
  pdf?: boolean
}
const normalize = (s: string) => s.normalize('NFKD').replace(/\p{M}/gu, '').toLowerCase()
export function searchLibrary(data: ReplicaSnapshot, query: string) {
  const wanted = normalize(query).trim()
  const terms = wanted.split(/\s+/)
  const matches = (value: string) => {
    const text = normalize(value)
    return terms.every((term) => text.includes(term))
  }
  // The book meant comes first: its title, then titles that start alike, titles and authors with the words, the rest.
  const ranked: ShelfBook[][] = [[], [], [], []]
  const notes: Highlight[] = []
  for (const raw of data.books) {
    const b = withDetails(raw)
    if (!matches([b.title, authors(b), b.series_name, b.isbn, ...(b.subjects || [])].join(' '))) continue
    const title = normalize(b.title).trim()
    ranked[title === wanted ? 0 : title.startsWith(wanted) ? 1 : matches(title + ' ' + authors(b)) ? 2 : 3].push(b)
  }
  for (const h of data.highlights) {
    if (!h.deleted_at && matches([h.text, h.comment, h.book_title, h.book_author].join(' '))) notes.push(h)
    if (notes.length === 6) break
  }
  return { books: ranked.flat().slice(0, 8), notes }
}
export function ShellTools(props: Tools) {
  const { t, view, replica, lists, onShortcut, collapsed, toggle } = props
  const [open, setOpen] = useState(false)
  useEffect(() => {
    const key = (e: KeyboardEvent) => {
      if (
        (e.ctrlKey || e.metaKey) &&
        !e.altKey &&
        e.key.toLowerCase() === 'k' &&
        !document.querySelector('dialog[open]')
      ) {
        e.preventDefault()
        setOpen(true)
      }
    }
    const close = () => setOpen(false)
    window.addEventListener('keydown', key)
    window.addEventListener('hashchange', close)
    return () => {
      window.removeEventListener('keydown', key)
      window.removeEventListener('hashchange', close)
    }
  }, [])
  return (
    <>
      <div className="shell-shortcuts">
        <a href="#/home" aria-current={view === 'home' ? 'page' : undefined} title={t('home.title')}>
          <Icon name="home" />
          <span>{t('home.title')}</span>
        </a>
        <a href="#/discover" aria-current={view === 'discover' ? 'page' : undefined} title={t('Discover')}>
          <Icon name="discover" />
          <span>{t('Discover')}</span>
        </a>
        <button onClick={() => setOpen(true)} aria-keyshortcuts="Control+k Meta+k" title={t('home.search')}>
          <Icon name="search" />
          <span>{t('Search')}</span>
          <kbd>⌘ / Ctrl K</kbd>
        </button>
      </div>
      {view === 'library' && replica && lists && !!(lists.collections.length + lists.searches.length) && (
        <div className="shell-lists">
          <strong>{t('shelf.lists')}</strong>
          {[...lists.collections, ...lists.searches].map((value, i) => (
            <button key={i} onClick={() => onShortcut({ owner: replica, value })}>
              <Icon name={'name' in value ? 'list' : 'search'} />
              {'name' in value ? value.name : searchName(value, t)}
            </button>
          ))}
        </div>
      )}
      <button
        className="rail-toggle"
        onClick={toggle}
        aria-expanded={!collapsed}
        title={t(collapsed ? 'home.expand' : 'home.collapse')}
        aria-label={t(collapsed ? 'home.expand' : 'home.collapse')}
      >
        <Icon name={collapsed ? 'next' : 'back'} />
      </button>
      {open && <Palette {...props} close={() => setOpen(false)} />}
    </>
  )
}

function Palette({ t, data, choose, pdf, read, details, onCatalog, close }: Tools & { close: () => void }) {
  const dialog = useModal()
  const [value, set] = useState('')
  const query = value.trim()
  const { books, notes } = query ? searchLibrary(data, query) : { books: [], notes: [] }
  const act = (fn: () => void) => {
    dialog.current?.close()
    close()
    fn()
  }
  const links = [
    ['home', 'home.title'],
    ['library', 'Library'],
    ['highlights', 'Notebook'],
    ['catalog/queue', 'Reading queue'],
    ['discover', 'Discover'],
    ['profile', 'Profile'],
    ['settings', 'Settings'],
  ]
  return (
    <dialog
      className="palette"
      ref={dialog}
      onCancel={close}
      aria-label={t('home.search')}
      onClick={(event) => {
        if (event.target === dialog.current) close()
      }}
      onKeyDown={(event) => {
        if (event.nativeEvent.isComposing || !['ArrowDown', 'ArrowUp', 'Enter'].includes(event.key)) return
        const rows = [...dialog.current!.querySelectorAll<HTMLElement>('input, .palette-results button')]
        const index = rows.indexOf(event.target as HTMLElement)
        if (index < 0) return
        if (event.key === 'Enter') {
          if (index === 0 && query) {
            event.preventDefault()
            const command = links.find(([, label]) => normalize(t(label)) === normalize(query))
            if (command)
              act(() => {
                location.hash = '#/' + command[0]
              })
            else rows[1]?.click()
          }
          return
        }
        event.preventDefault()
        rows[(index + (event.key === 'ArrowDown' ? 1 : -1) + rows.length) % rows.length].focus()
      }}
    >
      <div>
        <div className="palette-bar">
          <Icon name="search" />
          <input
            type="search"
            autoComplete="off"
            placeholder={t('home.search')}
            aria-label={t('home.search')}
            value={value}
            onChange={(event) => set(event.target.value)}
          />
          <button aria-label={t('Dismiss')} onClick={close}>
            <Icon name="close" />
          </button>
        </div>
        <div className="palette-results">
          {books.map((b) => (
            <button key={b.key} onClick={() => act(() => details(b.key))}>
              <Icon name="library" />
              <span>
                {b.title}
                <small>
                  {authors(b)} · {b.series_name || b.language}
                </small>
              </span>
            </button>
          ))}
          {notes.map((h) => (
            <button
              key={h.id}
              onClick={() =>
                act(() => {
                  const key = h.document.content_hash
                  if (data.books.some((b) => b.key === key && b.hasDownload)) read(key, h)
                  else location.hash = '#/highlights/' + encodeURIComponent(key)
                })
              }
            >
              <Icon name="highlights" />
              <span>
                {h.book_title || t('Untitled book')}
                <small>{h.comment || h.text}</small>
              </span>
            </button>
          ))}
          {query && !books.length && !notes.length && <p role="status">{t('home.none')}</p>}
          {!query && (
            <button onClick={() => act(choose)}>
              <Icon name="upload" />
              {t(pdf ? 'Import EPUB or PDF' : 'Import EPUB')}
            </button>
          )}
          {links
            .filter(([, label]) => normalize(t(label)).includes(normalize(query)))
            .map(([path, label]) => (
              <button
                key={path}
                onClick={() =>
                  act(() => {
                    location.hash = '#/' + path
                  })
                }
              >
                <Icon name="next" />
                {t(label)}
              </button>
            ))}
          {query && (
            <button onClick={() => act(() => onCatalog(query))}>
              <Icon name="catalog" />
              {t('Search catalog')} · {query}
            </button>
          )}
        </div>
      </div>
    </dialog>
  )
}

export function SyncSummary({
  status,
  data,
  offline,
  busy,
  lang,
  t,
}: {
  status: { last?: number; failed: boolean }
  data: ReplicaSnapshot
  offline: boolean
  busy: boolean
  lang: string
  t: Translate
}) {
  const conflicts = data.books.filter((b) => b.editionConflict)
  return (
    <section className="sync-summary" aria-live="polite">
      <strong>
        {t(
          offline
            ? 'Offline'
            : busy
              ? 'Syncing…'
              : status.failed
                ? 'home.syncFailed'
                : data.pending
                  ? 'home.pending'
                  : status.last
                    ? 'Up to date'
                    : 'Signed in',
        )}
      </strong>
      {status.last && (
        <p>
          {t('home.synced')} · {new Date(status.last).toLocaleString(lang)}
        </p>
      )}
      {(offline || status.failed) && (
        <p>
          {t('Check your connection and retry. Your saved books and unsent changes stay on this device.')}
        </p>
      )}
      {conflicts.map((b) => (
        <a key={b.key} href={'#/book/' + encodeURIComponent(b.key)}>
          {t('Resolve edition conflicts')} · {b.title}
        </a>
      ))}
    </section>
  )
}
