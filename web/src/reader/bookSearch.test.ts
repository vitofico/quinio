import { describe, expect, it, vi } from 'vitest'
import type { Epub } from '../books/epub'
import { bookSearch } from './bookSearch'
function book(chapters: string[]): Epub {
  return {spine: chapters.map((_, i) => ({href: '' + i, mediaType: 'application/xhtml+xml'})),
    text: vi.fn((href: string) => '<html xmlns="http://www.w3.org/1999/xhtml"><body><p>' + chapters[+href] + '</p></body></html>'),
  } as unknown as Epub
}
describe('bounded edition search', () => {
  it('reuses parsed chapter text for related queries and returns distinguishing context', () => {
    const epub = book(['before alpha after beta']), search = bookSearch(epub)
    expect(search.chapter(0, 'alpha', 1000)[0]).toMatchObject({index: 0, occurrence: 0, context: 'before alpha after beta'})
    expect(search.chapter(0, 'beta', 1000)).toHaveLength(1)
    expect(epub.text).toHaveBeenCalledTimes(1)
    search.clear()
    search.chapter(0, 'alpha', 1000)
    expect(epub.text).toHaveBeenCalledTimes(2)
  })
  it('allows the 1,001st match in a subsequent bounded batch', () => {
    const search = bookSearch(book(['word '.repeat(1100)]))
    expect(search.chapter(0, 'word', 1000)).toHaveLength(1000)
    expect(search.chapter(0, 'word', 2000)[1000].occurrence).toBe(1000)
  })
  it('evicts old text at its budget and does not share editions', () => {
    const epub = book(['word', 'next']), search = bookSearch(epub, 6)
    search.chapter(0, 'word', 10)
    search.chapter(1, 'next', 10)
    search.chapter(0, 'word', 10)
    expect(epub.text).toHaveBeenCalledTimes(3)
    expect(bookSearch(book(['changed'])).chapter(0, 'word', 10)).toHaveLength(0)
  })
})
