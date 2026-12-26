import { useEffect, useMemo, useState } from 'react'
import type { Epub } from '../books/epub'
import type { Replica } from '../data'
import type { ReaderHighlight } from './Reader'
import type { NamedBookmark } from './NamedBookmarks'
import { parseLocator, type Locator } from './anchors'
import { chapterSearchText } from './publication'
import type { navigation } from './navigation'

type Mark = {name: string; locator: Locator; highlight?: ReaderHighlight}
interface Props {
  current: number
  currentHref?: string
  lengths?: number[]
  epub: Epub
  storage: Replica
  bookId: string
  t: (key: string) => string
  nav: ReturnType<typeof navigation>
  highlights: ReaderHighlight[]
  jump: (index: number, fragment?: string, mark?: Mark) => void
}

export function BookMap({current, currentHref, lengths, epub, storage, bookId, t, nav, highlights, jump}: Props) {
  const [bookmarks, setBookmarks] = useState<NamedBookmark[]>()
  const [failed, setFailed] = useState(false)
  const [preview, setPreview] = useState<{index: number; title: string; text: string; fragment?: string}>()
  useEffect(() => {
    let live = true
    void storage.getBookmark<NamedBookmark[]>('positions:' + bookId).then(value => {
      if (live) setBookmarks(value ?? [])
    }).catch(() => { if (live) setFailed(true) })
    return () => { live = false }
  }, [storage, bookId])
  const marks = useMemo(() => {
    const groups = new Map<number, Mark[]>()
    function add(name: string, raw: string, highlight?: ReaderHighlight) {
      const locator = parseLocator(raw)
      if (!locator) return
      const index = nav.resource(locator.href)
      if (index < 0) return
      const rows = groups.get(index) ?? []
      rows.push({name, locator, highlight})
      groups.set(index, rows)
    }
    for (const mark of bookmarks ?? []) add(mark.name, mark.locator)
    for (const item of highlights) add(item.text.slice(0, 60), item.locator, item)
    return groups
  }, [nav, bookmarks, highlights])
  function show(index: number, title: string, fragment?: string) {
    try {
      const text = chapterSearchText(epub, epub.spine[index].href, fragment).trim().slice(0, 240)
      setPreview({index, title, text, fragment})
    } catch { setPreview({index, title, text: t('Chapter unavailable'), fragment}) }
  }
  const longest = lengths?.reduce((max, n) => Math.max(max, n), 1) ?? 1
  // The preview owns only this excerpt. It never mounts or navigates the live chapter.
  return <section className="qr-map" aria-label={t('Book map')}>
    <p>{t('Choose a section to preview. Jump opens it.')}</p>
    {failed && <p role="alert">{t('Could not load reader settings')}</p>}
    <ol className="qr-toc">
      {epub.spine.map((chapter, i) => {
        const sections = nav.sections.get(i) ?? [{title: t('Chapter') + ' ' + (i + 1), href: chapter.href}]
        const selected = Math.max(0, sections.findIndex(entry => entry.href === currentHref))
        const rows = marks.get(i) ?? []
        const named = rows.filter(row => !row.highlight).length
        return <li key={i} className={current === i ? 'qr-map-here' : ''}>
          {lengths && lengths[i] > 0 && <div className="qr-map-length" aria-hidden="true">
            <span style={{width: 100 * lengths[i] / longest + '%'}} />
            {rows.map((row, mark) => <i key={mark} data-highlight={!!row.highlight}
              style={{left: Math.min(1, Math.max(0, row.locator.locations?.progression ?? 0)) * 100 * lengths[i] / longest + '%'}} />)}
          </div>}
          {sections.map((entry, n) => {
            const fragment = entry.href.split('#')[1]
            return <div key={n}>
              <button type="button" aria-current={current === i && n === selected ? 'location' : undefined} onClick={() => show(i, entry.title, fragment)}>{entry.title}
                {n === 0 && named > 0 && <small>{t('Named bookmarks')} · {named}</small>}
                {n === 0 && rows.length > named && <small>{t('Passages')} · {rows.length - named}</small>}
              </button>
              {preview?.index === i && preview.fragment === fragment && preview.title === entry.title && <div>
                <p role="status">{preview.text}</p>
                <button type="button" onClick={() => jump(i, fragment)}>{t('Jump')} · {entry.title}</button>
                {rows.map((row, number) => <button key={number} type="button" onClick={() => jump(i, undefined, row)}>
                  {t('Jump')} · {t(row.highlight ? 'Passages' : 'Named bookmarks')} {number + 1} · {row.name}
                </button>)}
              </div>}
            </div>
          })}
        </li>
      })}
    </ol>
  </section>
}
