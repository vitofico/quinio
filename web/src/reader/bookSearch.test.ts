import { describe, expect, it, vi } from 'vitest'
import type { Epub } from '../books/epub'
import { bookSearch, pastBoundary } from './bookSearch'
import { findMatches, matchRange, searchableText } from './search'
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

describe('matching what a reader types to what a book prints', () => {
  const found = (text: string, query: string) => findMatches(text, query, 10).map(({start, end}) => text.slice(start, end))
  it('takes straight and typographic quotes, apostrophes and dashes for each other', () => {
    expect(findMatches('I don’t know', "don't", 10)).toEqual([{start: 2, end: 7}])
    expect(found("I don't know", 'don’t')).toEqual(["don't"])
    expect(found('He said “Hello” twice', '"Hello"')).toEqual(['“Hello”'])
    expect(found('a well‑known, well–known name', 'well-known')).toEqual(['well‑known', 'well–known'])
    expect(found('a wellxknown name', 'well-known')).toEqual([])
  })
  it('looks past soft hyphens and accents and still covers the whole printed word', () => {
    expect(found('so un\u00adbe\u00adliev\u00adable it was', 'unbelievable')).toEqual(['un\u00adbe\u00adliev\u00adable'])
    expect(found('un cafe\u0301 noir', 'café')).toEqual(['cafe\u0301'])
    expect(found('un café noir, un cafe\u0301 blanc', 'cafe')).toEqual(['café', 'cafe\u0301'])
    expect(found('un\u00adder the café, then tea', 'tea')).toEqual(['tea'])
  })
  it('keeps letters apart that only share a shape in other scripts', () => {
    expect(found('かき がき', 'がき')).toEqual(['がき'])
    expect(found('각 가', '가')).toEqual(['가'])
  })
  it('leaves out the readings printed above words', () => {
    const doc = document.implementation.createHTMLDocument('')
    doc.body.innerHTML = '<p>前 <ruby>漢<rp>(</rp><rt>かん</rt>字<rt>じ</rt></ruby> 後</p>'
    const {text, chunks} = searchableText(doc.body)
    const [match] = findMatches(text, '漢字', 10)
    const range = matchRange(doc, chunks, match)!
    expect([range.startContainer.textContent, range.endContainer.textContent]).toEqual(['漢', '字'])
    // A page can start inside a reading: what follows it is still unread.
    const reading = doc.createRange()
    reading.setStart(doc.querySelector('rt')!.firstChild!, 1)
    expect(pastBoundary(2, doc, reading)).toEqual({index: 2, prefix: text.slice(0, text.indexOf('字'))})
  })
})
