import type { Epub } from '../books/epub'
import { chapterSearchText } from './publication'
import { findMatches, searchableText } from './search'

export interface SearchBoundary { index: number; prefix: string }

/** Capture only text before the verified point, never a suffix from a later page. */
export function pastBoundary(index: number, doc?: Document, range?: Range): SearchBoundary {
  if (!doc || !range || !doc.body.contains(range.startContainer)) return {index, prefix: ''}
  const {text, chunks} = searchableText(doc.body)
  const from = range.startContainer
  // A range can start in text the search leaves out, such as a reading above a word.
  const start = chunks.find(chunk => chunk.node === from ||
    (from.nodeType === 3 && from.compareDocumentPosition(chunk.node) & Node.DOCUMENT_POSITION_FOLLOWING))
  return {index, prefix: start ? text.slice(0, start.start + (start.node === from ? range.startOffset : 0)) : ''}
}

export interface BookMatch { index: number; occurrence: number; context: string }
/** One cache per open edition, bounded by characters. Oversized chapters are never retained. */
export function bookSearch(epub: Epub, budget = 2_000_000) {
  const texts = new Map<number, string>()
  let size = 0
  function text(index: number) {
    const found = texts.get(index)
    if (found !== undefined) return found
    const value = chapterSearchText(epub, epub.spine[index].href)
    if (value.length <= budget) {
      while (size + value.length > budget && texts.size) {
        const oldest = texts.keys().next().value!
        size -= texts.get(oldest)!.length
        texts.delete(oldest)
      }
      texts.set(index, value)
      size += value.length
    }
    return value
  }
  return {
    chapter(index: number, query: string, limit: number, boundary?: SearchBoundary): BookMatch[] {
      if (boundary && index > boundary.index) return []
      const content = boundary && index === boundary.index ? boundary.prefix : text(index)
      return findMatches(content, query, limit).map((hit, occurrence) => ({
        index, occurrence,
        context: content.slice(Math.max(0, hit.start - 65), hit.end + 95).replace(/\s+/g, ' ').trim(),
      }))
    },
    clear() { texts.clear(); size = 0 },
  }
}
