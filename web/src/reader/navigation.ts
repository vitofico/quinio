import type { Epub, TocItem } from '../books/epub'
import { parseLocator, readAnchor, type Locator } from './anchors'
import type { ReaderHighlight } from './Reader'

function normalizedHref(href: string) {
  const path = href.split('#', 1)[0].replace(/^\/+|^\.\//g, '')
  try { return decodeURIComponent(path) } catch { return path }
}

/** Keep original resource indexes for locators, including for auxiliary content. */
export function navigation(epub: Epub) {
  const byHref = new Map<string, number>()
  const linear = new Set<number>()
  epub.spine.forEach((chapter, i) => {
    const key = normalizedHref(chapter.href)
    if (!byHref.has(key)) byHref.set(key, i)
    if (chapter.linear !== false) linear.add(i)
  })
  const resource = (href: string) => byHref.get(normalizedHref(href)) ?? -1
  const sections = new Map<number, TocItem[]>()
  function visit(items: TocItem[]) {
    for (const item of items) {
      const index = resource(item.href)
      const list = sections.get(index) ?? []
      list.push(item)
      sections.set(index, list)
      visit(item.children)
    }
  }
  visit(epub.toc)
  function adjacent(current: number, step: number) {
    for (let i = current + step; i >= 0 && i < epub.spine.length; i += step) {
      if (!linear.size || linear.has(i)) return i
    }
    return -1
  }
  const first = adjacent(-1, 1)
  const last = adjacent(epub.spine.length, -1)
  return { resource, adjacent, first, last, sections }
}

export function currentSection(items: TocItem[] = [], doc?: Document, range?: Range): TocItem | undefined {
  if (items.length <= 1) return items[0]
  const parent = items.find(item => !item.href.includes('#'))
  if (!doc || !range || !doc.body.contains(range.startContainer)) return parent
  let nearest: Element | undefined
  let current = parent
  for (const item of items) {
    const fragment = item.href.split('#')[1]
    if (!fragment) continue
    let element: Element | null
    try { element = doc.getElementById(decodeURIComponent(fragment)) } catch { continue }
    if (!element || range.comparePoint(element, 0) > 0) continue
    if (!nearest || (nearest.compareDocumentPosition(element) & Node.DOCUMENT_POSITION_FOLLOWING)) {
      nearest = element
      current = item
    }
  }
  return current
}

type Passage = {
  item: ReaderHighlight
  saved?: Locator
  chapter: number
  start?: NonNullable<ReturnType<typeof readAnchor>>['start']
}

function comparePassages(a: Passage, b: Passage) {
  const chapterDifference = a.chapter - b.chapter
  if (chapterDifference) return chapterDifference
  const x = a.start
  const y = b.start
  if (!Array.isArray(x?.path) || !Array.isArray(y?.path)) return 0
  for (let i = 0; i < Math.min(x.path.length, y.path.length); i++) {
    if (x.path[i] !== y.path[i]) return x.path[i] - y.path[i]
  }
  if (x.path.length < y.path.length) return x.offset <= y.path[x.path.length] ? -1 : 1
  if (x.path.length > y.path.length) return y.offset <= x.path[y.path.length] ? 1 : -1
  return x.offset - y.offset
}

export function indexPassages(resource: (href: string) => number, highlights: ReaderHighlight[]) {
  const byChapter = new Map<number, {item: ReaderHighlight; saved: Locator}[]>()
  const sorted = highlights.map(item => {
    const saved = parseLocator(item.locator)
    const index = saved ? resource(saved.href) : -1
    if (saved && index >= 0) {
      const group = byChapter.get(index) ?? []
      group.push({item, saved})
      byChapter.set(index, group)
    }
    return {item, chapter: index < 0 ? Infinity : index, start: readAnchor(saved)?.start}
  }).sort(comparePassages).map(entry => entry.item)
  return {byChapter, sorted}
}
