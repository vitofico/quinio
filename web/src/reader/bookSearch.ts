import type { Epub } from '../books/epub'
import { chapterSearchText } from './publication'
import { findMatches } from './search'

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
    chapter(index: number, query: string, limit: number): BookMatch[] {
      const content = text(index)
      return findMatches(content, query, limit).map((hit, occurrence) => ({
        index, occurrence,
        context: content.slice(Math.max(0, hit.start - 65), hit.end + 95).replace(/\s+/g, ' ').trim(),
      }))
    },
    clear() { texts.clear(); size = 0 },
  }
}
