interface Match { start: number; end: number }
interface TextChunk { node: Text; start: number; end: number }

// Zero-width characters and soft hyphens only guide line breaking and shaping.
const invisible = '\\u00ad\\u200b-\\u200d\\u2060\\ufeff'
const dropped = new RegExp(`[\\u0300-\\u036f${invisible}]`, 'g')
const foldable = new RegExp(`[${invisible}]+|[\\0-\\x7f]\\p{M}+|[^\\0-\\x7f${invisible}]\\p{M}*`, 'gu')

/** Text without accents and invisible characters, and the way back to offsets in the original. */
function fold(text: string) {
  // Each row: from this folded offset on, the original is this far ahead.
  const shifts: [number, number][] = []
  let folded = 0, original = 0
  const plain = text.replace(foldable, (piece, at: number) => {
    // Only European accents: other marks, such as Japanese voicing, make a different letter.
    const base = piece.normalize('NFD').replace(dropped, '').normalize('NFC')
    folded += at - original + base.length
    original = at + piece.length
    if (base.length !== piece.length) shifts.push([folded, original - folded])
    return base
  })
  return {plain, offset(at: number) {
    let low = 0, high = shifts.length
    while (low < high) {
      const middle = (low + high) >> 1
      if (shifts[middle][0] <= at) low = middle + 1
      else high = middle
    }
    return at + (low ? shifts[low - 1][1] : 0)
  }}
}

// Books use the typographic forms, keyboards the straight ones.
const alike = ['-‐‑–—', '\'’‘ʼ', '"“”„«»']
const eitherForm = new RegExp(`[${alike.join('')}]`, 'g')

export function searchableText(body: HTMLElement, include?: (node: Element) => boolean): { text: string; chunks: TextChunk[] } {
  const chunks: TextChunk[] = []
  const pieces: string[] = []
  let offset = 0
  const block = new Set(['p', 'div', 'li', 'section', 'article', 'h1', 'h2', 'h3', 'h4', 'h5', 'h6', 'br', 'td', 'blockquote'])
  function walk(node: Node) {
    if (node.nodeType === 3 || node.nodeType === 4) {
      const text = node as Text
      chunks.push({node: text, start: offset, end: offset + text.length})
      pieces.push(text.data)
      offset += text.length
      return
    }
    if (node.nodeType !== 1) return
    if (include && !include(node as Element)) return
    if ((node as Element).hasAttribute('hidden')) return
    const tag = (node as Element).localName.toLowerCase()
    if (tag === 'script' || tag === 'style' || tag === 'noscript' || tag === 'template'
        // A reading printed above its word would split the word.
        || tag === 'rt' || tag === 'rp') return
    const separator = block.has(tag)
    if (separator) { pieces.push('\n'); offset++ }
    node.childNodes.forEach(walk)
    if (separator) { pieces.push('\n'); offset++ }
  }
  walk(body)
  return {text: pieces.join(''), chunks}
}

export function findMatches(text: string, query: string, limit: number): Match[] {
  const wanted = fold(query).plain.trim()
  if (!wanted) return []
  const {plain, offset} = fold(text)
  const escaped = wanted.split(/\s+/).map(word => word.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')
    .replace(eitherForm, char => `[${alike.find(forms => forms.includes(char))}]`)).join('\\s+')
  const pattern = new RegExp(escaped, 'giu')
  const result: Match[] = []
  for (const match of plain.matchAll(pattern)) {
    result.push({start: offset(match.index!), end: offset(match.index! + match[0].length)})
    if (result.length === limit) break
  }
  return result
}

export function matchRange(doc: Document, chunks: TextChunk[], match: Match): Range | undefined {
  const start = chunks.find(chunk => match.start >= chunk.start && match.start < chunk.end)
  const end = chunks.find(chunk => match.end > chunk.start && match.end <= chunk.end)
  if (!start || !end) return
  const range = doc.createRange()
  range.setStart(start.node, match.start - start.start)
  range.setEnd(end.node, match.end - end.start)
  return range
}
