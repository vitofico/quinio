export interface Locator {
  href: string
  type?: string
  title?: string
  locations?: {
    progression?: number
    totalProgression?: number
    cssSelector?: unknown
    fragments?: unknown
    quireDomRange?: unknown
    [key: string]: unknown
  }
  text?: { highlight?: string; before?: string; after?: string }
}

interface Endpoint { path: number[]; nodeType: number; offset: number }
interface Anchor {
  version: number
  href: string
  documentHash: string
  start: Endpoint
  end: Endpoint
  quote: string
  rangeText: string
}

export function parseLocator(raw?: string | null): Locator | undefined {
  if (!raw) return
  try {
    const locator = JSON.parse(raw)
    if (typeof locator?.href === 'string' && locator.href) return locator
  } catch { /* Older clients can supply an opaque locator. */ }
}

function ignored(node: Node): boolean {
  if (node.nodeType !== 1) return false
  const element = node as Element
  return ['SCRIPT', 'STYLE', 'NOSCRIPT'].includes(element.tagName.toUpperCase())
    || element.id === 'readium-virtual-page'
    || (element.hasAttribute('data-group') && element.id.startsWith('r2-decoration-'))
}

function characterData(node: Node): node is Text {
  return node.nodeType === 3 || node.nodeType === 4
}

function children(node: Node): Node[] {
  return Array.from(node.childNodes).filter(child =>
    characterData(child) || (child.nodeType === 1 && !ignored(child)))
}

/** On a stand-in the renderer puts in place of an element: the name of that element. */
export const standInAttribute = 'data-quire-stand-in'

type ContentTree = [number, string] | [1, string | null, string, ContentTree[]]

function tree(node: Node): ContentTree {
  if (characterData(node)) return [node.nodeType, node.data]
  const element = node as Element
  // An element shown as its fallback text still counts as itself, so saved passages keep their place.
  return [1, element.namespaceURI, element.getAttribute(standInAttribute) ?? element.localName, children(element).map(tree)]
}

const hashes = new WeakMap<HTMLElement, Promise<string>>()

export function documentHash(doc: Document): Promise<string> {
  // The renderer attaches a new immutable publication body for every chapter.
  let hash = hashes.get(doc.body)
  if (!hash) {
    hash = crypto.subtle.digest('SHA-256', new TextEncoder().encode(JSON.stringify(tree(doc.body))))
      .then(bytes => Array.from(new Uint8Array(bytes), byte => byte.toString(16).padStart(2, '0')).join(''))
    hashes.set(doc.body, hash)
  }
  return hash
}

function endpoint(body: HTMLElement, node: Node, offset: number): Endpoint {
  const path: number[] = []
  for (let current = node; current !== body;) {
    const parent = current.parentNode
    if (!parent) throw new Error('Missing parent')
    const index = children(parent).indexOf(current)
    if (index < 0) throw new Error('Unsupported endpoint')
    path.unshift(index)
    current = parent
  }
  const contentOffset = node.nodeType === 1
    ? Array.from(node.childNodes).slice(0, offset).filter(child => characterData(child) || (child.nodeType === 1 && !ignored(child))).length
    : offset
  return { path, nodeType: node.nodeType, offset: contentOffset }
}

function resolvePoint(body: HTMLElement, point: Endpoint): [Node, number] {
  if (!Array.isArray(point?.path) || !Number.isSafeInteger(point.offset) || point.offset < 0) throw new Error('Invalid endpoint')
  let node: Node = body
  for (const index of point.path) {
    const child = children(node)[index]
    if (!Number.isSafeInteger(index) || index < 0 || !child) throw new Error('Invalid path')
    node = child
  }
  const nodes = children(node)
  if (node.nodeType !== point.nodeType || point.offset > (characterData(node) ? node.length : nodes.length)) {
    throw new Error('Invalid offset')
  }
  if (characterData(node)) return [node, point.offset]
  const all = Array.from(node.childNodes) as Node[]
  if (point.offset < nodes.length) return [node, all.indexOf(nodes[point.offset])]
  return [node, nodes.length ? all.indexOf(nodes[nodes.length - 1]) + 1 : 0]
}

function structuralText(range: Range): string {
  const parts: string[] = []
  function visit(node: Node) {
    if (ignored(node)) return
    if (characterData(node)) parts.push(node.data)
    else node.childNodes.forEach(visit)
  }
  visit(range.cloneContents())
  return parts.join('')
}

export function readAnchor(locator?: Locator): Anchor | undefined {
  try {
    const raw = locator?.locations?.quireDomRange
    const anchor = typeof raw === 'string' ? JSON.parse(raw) : raw as Anchor | undefined
    if (anchor?.version === 3 && anchor.href === locator?.href
        && typeof anchor.quote === 'string' && anchor.quote.trim()
        && typeof anchor.rangeText === 'string') return anchor
  } catch { /* Invalid structural locations are unavailable. */ }
}

export async function resolveRange(doc: Document, locator: Locator, expectedQuote?: string): Promise<Range | undefined> {
  const anchor = readAnchor(locator)
  if (!anchor || (expectedQuote !== undefined && expectedQuote !== anchor.quote)) return
  try {
    const body = doc.body
    if (anchor.documentHash !== await documentHash(doc) || doc.body !== body) return
    const range = doc.createRange()
    range.setStart(...resolvePoint(body, anchor.start))
    range.setEnd(...resolvePoint(body, anchor.end))
    if (!range.collapsed && structuralText(range) === anchor.rangeText) return range
  } catch { /* Avoid guessing among repeated passages or changed editions. */ }
}

function elementSelector(element: Element, body: HTMLElement): string {
  const path: string[] = []
  for (let current = element; current !== body; current = current.parentElement!) {
    const siblings = Array.from(current.parentElement!.children).filter(sibling => sibling.localName === current.localName)
    path.unshift(CSS.escape(current.localName) + ':nth-of-type(' + (siblings.indexOf(current) + 1) + ')')
  }
  return ['body', ...path].join(' > ')
}

// Walk only the bounded edge of the selection. Stop at omitted or hidden
// content rather than joining unrelated text or carrying it into an export.
function quoteEdge(body: HTMLElement, node: Node, offset: number, before: boolean) {
  if (!characterData(node)) return
  const walker = body.ownerDocument.createTreeWalker(body, NodeFilter.SHOW_TEXT | NodeFilter.SHOW_CDATA_SECTION)
  walker.currentNode = node
  let context = ''
  for (let i = 0; i < 128 && context.length < 128; i++) {
    const current = walker.currentNode as Text
    if (current.parentElement?.closest('[hidden], [aria-hidden="true"], script, style, noscript, template, details:not([open])')) break
    const limit = 128 - context.length
    if (before) {
      const end = current === node ? offset : current.length
      context = current.data.slice(Math.max(0, end - limit), end) + context
      if (!walker.previousNode()) break
    } else {
      const start = current === node ? offset : 0
      context += current.data.slice(start, start + limit)
      if (!walker.nextNode()) break
    }
  }
  const clipped = (before ? Array.from(context).slice(-64) : Array.from(context).slice(0, 64)).join('')
  return clipped && !/[\ud800-\udfff]/u.test(clipped) ? clipped : undefined
}

export async function captureRange(doc: Document, locator: Locator, range: Range, quote: string, viewport = false): Promise<Locator | undefined> {
  if (range.collapsed || !quote.trim()) return
  try {
    const body = doc.body
    const start = endpoint(body, range.startContainer, range.startOffset)
    const end = endpoint(body, range.endContainer, range.endOffset)
    const rangeText = structuralText(range)
    const startElement = range.startContainer.nodeType === 1 ? range.startContainer as Element : range.startContainer.parentElement!
    const cssSelector = viewport ? elementSelector(startElement, body) : undefined
    let text: Locator['text'] = { highlight: quote }
    if (viewport) {
      const preceding = doc.createRange()
      preceding.selectNodeContents(startElement)
      preceding.setEnd(range.startContainer, range.startOffset)
      const start = preceding.toString().length
      const characters = startElement.textContent ?? ''
      const finish = Math.min(characters.length, start + 32)
      text = { highlight: characters.slice(start, finish),
        before: characters.slice(Math.max(0, start - 80), start),
        after: characters.slice(finish, finish + 80) }
    }
    if (!viewport && rangeText === quote) {
      const before = quoteEdge(body, range.startContainer, range.startOffset, true)
      const after = quoteEdge(body, range.endContainer, range.endOffset, false)
      if (before) text.before = before
      if (after) text.after = after
    }
    const documentHashValue = await documentHash(doc)
    if (body !== doc.body) return
    const anchor: Anchor = { version: 3, href: locator.href, documentHash: documentHashValue, start, end, quote, rangeText }
    const captured = {
      ...locator,
      locations: { ...locator.locations, ...(cssSelector ? { cssSelector } : {}), quireDomRange: JSON.stringify(anchor) },
      text,
    }
    if (!viewport && !await resolveRange(doc, captured)) return
    return captured
  } catch { /* The selection may include content outside the publication. */ }
}

// A turn moves one window width in the chapter's reading direction.
function pitch(doc: Document) {
  return doc.documentElement.getBoundingClientRect().width || 1
}

function columnsPerView(doc: Document) {
  return Number(doc.defaultView?.getComputedStyle(doc.documentElement).columnCount) || 1
}

function scrollDirection(doc: Document) {
  return doc.defaultView?.getComputedStyle(doc.documentElement).direction === 'rtl' ? -1 : 1
}

export function scrolling(doc: Document) {
  return doc.documentElement.hasAttribute('data-quire-scroll') && !doc.documentElement.hasAttribute('data-quire-fixed')
}

function scrollExtent(scroller: Element) {
  return Math.max(0, scroller.scrollHeight - scroller.clientHeight)
}

function scrollStep(scroller: Element) {
  return Math.max(1, Math.floor(scroller.clientHeight * 0.9))
}

export function pageCount(doc: Document): number {
  const scroller = doc.scrollingElement
  if (!scroller) return 1
  if (doc.documentElement.hasAttribute('data-quire-fixed')) return 1
  if (scrolling(doc)) return Math.ceil(scrollExtent(scroller) / scrollStep(scroller)) + 1
  const columns = columnsPerView(doc)
  const total = Math.round(scroller.scrollWidth / pitch(doc) * columns)
  // Two-column mode adds a trailing blank column for odd-length chapters.
  return Math.max(1, Math.floor(total / columns))
}

export function currentPage(doc: Document): number {
  const scroller = doc.scrollingElement
  if (scroller && scrolling(doc)) {
    const top = Math.max(0, scroller.scrollTop)
    if (top + 1 >= scrollExtent(scroller)) return pageCount(doc) - 1
    return top / scrollStep(scroller)
  }
  const page = Math.round((doc.scrollingElement?.scrollLeft ?? 0) * scrollDirection(doc) / pitch(doc))
  return Math.min(pageCount(doc) - 1, Math.max(0, page))
}

export function aligned(doc: Document): boolean {
  if (scrolling(doc) || doc.documentElement.hasAttribute('data-quire-fixed')) return true
  const offset = (doc.scrollingElement?.scrollLeft ?? 0) * scrollDirection(doc)
  return Math.abs(offset - currentPage(doc) * pitch(doc)) < 1
}

export function showPage(doc: Document, page: number) {
  const scroller = doc.scrollingElement
  if (scroller && scrolling(doc)) {
    scroller.scrollTop = Math.max(0, Math.min(scrollExtent(scroller), page * scrollStep(scroller)))
    return
  }
  if (scroller) scroller.scrollLeft = Math.min(pageCount(doc) - 1, Math.max(0, page)) * pitch(doc) * scrollDirection(doc)
}

export function chapterProgress(doc: Document): number {
  const scroller = doc.scrollingElement
  if (scroller && scrolling(doc)) {
    const extent = scrollExtent(scroller)
    return extent ? Math.max(0, Math.min(1, scroller.scrollTop / extent)) : 0
  }
  const pages = pageCount(doc)
  return pages > 1 ? currentPage(doc) / (pages - 1) : 0
}

function showRect(doc: Document, rect: DOMRect | undefined) {
  // Measured from the chapter start, so a page left misaligned by a resize still lands right.
  if (!rect || !doc.scrollingElement) return
  if (scrolling(doc)) {
    doc.scrollingElement.scrollTop += rect.top - 12
    return
  }
  const width = pitch(doc)
  const direction = scrollDirection(doc)
  const edge = direction === 1 ? rect.left : width - rect.right
  const offset = doc.scrollingElement.scrollLeft * direction + edge
  showPage(doc, Math.floor((offset + 1) / width))
}

export function displayRange(doc: Document, range: Range) {
  showRect(doc, Array.from(range.getClientRects()).find(item => item.width && item.height))
}

/** The first visible character at or after an element, to keep it in view when the page reflows. */
export function startOf(doc: Document, element: Element): Range | undefined {
  const walker = doc.createTreeWalker(doc.body, NodeFilter.SHOW_TEXT)
  walker.currentNode = element
  for (let node = walker.nextNode(); node; node = walker.nextNode()) {
    const text = node as Text
    const offset = text.data.search(/\S/)
    if (offset < 0) continue
    const range = doc.createRange()
    range.setStart(text, offset)
    range.setEnd(text, offset + (text.data.codePointAt(offset)! > 0xffff ? 2 : 1))
    return range
  }
}

export function showElement(doc: Document, element: Element) {
  // An empty named anchor has no width, but it still has a position.
  showRect(doc, element.getClientRects()[0] ?? element.getBoundingClientRect())
}

export function viewportRange(doc: Document): Range | undefined {
  const width = doc.documentElement.clientWidth
  const height = doc.documentElement.clientHeight
  const body = doc.body
  const bodyStyle = doc.defaultView?.getComputedStyle(body)
  const padding = parseFloat(bodyStyle?.paddingLeft ?? '0')
  const columns = columnsPerView(doc)
  const columnWidth = width / columns
  const direction = scrollDirection(doc)
  const caretAt = (doc as Document & {
    caretPositionFromPoint?(x: number, y: number): {offsetNode: Node; offset: number} | null
  }).caretPositionFromPoint
  // Look across the first page before considering the facing page, even if the
  // first page starts with a figure or more whitespace.
  for (let i = 0; i < columns; i++) {
    const left = (direction === 1 ? i : columns - i - 1) * columnWidth
    const right = left + columnWidth
    const xs = [left + padding + 4, left + columnWidth / 2, right - padding - 4]
    if (bodyStyle?.direction === 'rtl') xs.reverse()
    for (let y = 2; y < height; y += 13) {
      for (const x of xs) {
        const position = caretAt?.call(doc, x, y)
        const caret = position ? undefined : doc.caretRangeFromPoint?.(x, y)
        const node = position?.offsetNode ?? caret?.startContainer
        if (!node || !body.contains(node) || !characterData(node)) continue
        const offset = position?.offset ?? caret!.startOffset
        for (let char = Math.max(0, offset - 1); char < Math.min(node.length, offset + 8); char++) {
          const point = node.data.codePointAt(char)!
          if (point >= 0xdc00 && point <= 0xdfff) continue
          const range = doc.createRange()
          range.setStart(node, char)
          range.setEnd(node, char + (point > 0xffff ? 2 : 1))
          const rect = range.getBoundingClientRect()
          if (range.toString().trim() && rect.width && rect.height && rect.bottom > 0 && rect.top < height
              && rect.right > left && rect.left < right) return range
        }
      }
    }
  }
}
