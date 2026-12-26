import { describe, expect, it, vi } from 'vitest'
import type { Epub } from '../books/epub'
import { currentSection, indexPassages, navigation } from './navigation'
import { readingReference, referenceBlocks, resolveReference } from './Reference'
import { bookSearch, pastBoundary } from './bookSearch'
import { editBookmarks } from './NamedBookmarks'
import { wheelPixels } from './wheelGesture'
import { chapterProgress, pageCount, showPage } from './anchors'
import { chapterStyles, defaults, editionType, pagePalette, palettes, sanitizePreferences, shownValue } from './preferences'
import { themeFamilies } from '../settings/theme'

const body = '<h1>Test</h1><p>First Anna</p><p hidden="">Private</p><blockquote><p id="later">Again Anna and a spoiler</p></blockquote>'
const book = () => ({
  identity: {content_hash: 'abcdeffedcba1234567890'},
  metadata: {}, toc: [],
  spine: [{href:'Section%201.xhtml'}, {href:'notes.xhtml', linear:false}, {href:'B'}, {href:'Section 1.xhtml'}],
  text: vi.fn(() => '<html xmlns="http://www.w3.org/1999/xhtml"><body>' + body + '</body></html>'),
}) as unknown as Epub

describe('reader navigation', () => {
  it('resolves equivalent resources once, preserves jumps and skips linear=no in both directions', () => {
    const epub = book(), nav = navigation(epub)
    expect(nav.resource('./Section 1.xhtml#later')).toBe(0)
    expect(nav.resource('notes.xhtml')).toBe(1)
    expect(nav.adjacent(0, 1)).toBe(2)
    expect(nav.adjacent(2, -1)).toBe(0)
    expect(nav.adjacent(3, 1)).toBe(-1)
    for (const chapter of epub.spine) chapter.linear = false
    expect(navigation(epub).adjacent(0, 1)).toBe(1)
  })
  it('groups marks in a single pass, preserving offsets and parking broken locators last', () => {
    const epub = book()
    epub.spine = Array.from({length:300}, (_, i) => ({href:String(i), mediaType:'text/html'}))
    const resource = vi.fn(navigation(epub).resource)
    const marks = Array.from({length:1000}, (_, i) => {
      const href = String(i % 300)
      return {id:String(i), text:'passage', colour:'YELLOW', locator:JSON.stringify({href, locations:{quireDomRange:{
        version:3, href, quote:'passage', rangeText:'passage', start:{path:[0], offset:1000-i},
      }}})}
    })
    marks[0].locator = 'broken'
    const {sorted,byChapter} = indexPassages(resource, marks)
    expect(resource).toHaveBeenCalledTimes(999)
    expect(sorted.at(-1)?.id).toBe('0')
    expect(sorted[0].id).toBe('900')
    expect(byChapter.get(0)?.length).toBe(3)
  })
  it('uses the preceding heading only when a current range can identify it', () => {
    const doc = document.implementation.createHTMLDocument('')
    doc.body.innerHTML = '<p id="a">One</p><p id="b">Two</p><p id="c">Three</p>'
    const sections = ['a','b','c'].map(x => ({title:x,href:'B#'+x,children:[]}))
    const range = doc.createRange()
    expect(currentSection(sections, doc)).toBeUndefined()
    for (const section of sections) {
      range.selectNodeContents(doc.getElementById(section.title)!.firstChild!)
      expect(currentSection(sections, doc, range)).toBe(section)
    }
  })
  it('indexes readable object fallback while keeping future context out of past mentions', () => {
    const epub = book()
    epub.text = vi.fn(() => '<html xmlns="http://www.w3.org/1999/xhtml"><body><object>Anna</object>' + body + '</body></html>')
    const doc = document.implementation.createHTMLDocument('')
    doc.body.innerHTML = body
    const range = doc.createRange()
    range.selectNodeContents(doc.getElementById('later')!.firstChild!)
    const boundary = pastBoundary(0, doc, range)
    const search = bookSearch(epub)
    expect(search.chapter(0,'Anna',20,boundary)).toEqual([{index:0,occurrence:0,context:'Test First Anna'}])
    expect(search.chapter(1,'Anna',20,boundary)).toEqual([])
    expect(search.chapter(0,'Anna',20,pastBoundary(0, doc))).toEqual([])
    expect(epub.text).not.toHaveBeenCalled()
    expect(search.chapter(0,'Anna',20)).toHaveLength(3)
    expect(search.chapter(0,'Private',20)).toEqual([])
  })
  it('numbers leaf blocks only and rejects another edition or auxiliary section', () => {
    const epub = book(), doc = document.implementation.createHTMLDocument('')
    doc.body.innerHTML = body
    expect(referenceBlocks(doc)).toHaveLength(3)
    const range = doc.createRange()
    range.selectNodeContents(doc.getElementById('later')!.firstChild!)
    const ref = readingReference(epub,2,doc,range)
    expect(ref).toBe('Q1-abcdeffedcba-2-3')
    expect(readingReference(epub,1,doc,range)).toBe('')
    expect(resolveReference(epub,ref)).toEqual({index:2,block:2})
    expect(resolveReference(epub,ref.replace('abc','fff'))).toBe('other')
    expect(resolveReference(epub,ref+'0')).toBeUndefined()
  })
  it('merges bookmark additions and never revives a deleted ID', () => {
    const a = {name:'a',id:'1',locator:'one'}
    const b = {name:'b',id:'2',locator:'two'}
    const added = editBookmarks(editBookmarks(undefined, {add:a}), {add:b})
    expect(added).toEqual([a,b])
    const deleted = editBookmarks(added, {remove:'1'})
    expect(editBookmarks(deleted, {rename:'2',name:'new'})).toEqual([{...b,name:'new'}])
    expect(() => editBookmarks(deleted, {rename:'1',name:'stale'})).toThrow()
  })
  it('normalizes mouse line and page deltas without inflating pixel nudges', () => {
    const doc = document.implementation.createHTMLDocument('')
    Object.defineProperty(doc.documentElement, 'clientHeight',{value:600})
    const wheel = (deltaMode:number,deltaY:number) => wheelPixels(new WheelEvent('wheel',{deltaMode,deltaY}), doc).y
    expect(wheel(0,3)).toBe(3)
    expect(wheel(1,3)).toBeGreaterThan(20)
    expect(wheel(2,-1)).toBe(-600)
  })
  it('calculates vertical progress based on the actual scroll extent', () => {
    const doc = document.implementation.createHTMLDocument('')
    doc.documentElement.setAttribute('data-quire-scroll','')
    const scroller = {clientHeight:100,scrollHeight:300,scrollTop:0}
    Object.defineProperty(doc,'scrollingElement',{value:scroller})
    expect(pageCount(doc)).toBe(4)
    showPage(doc,1); expect(chapterProgress(doc)).toBe(.45)
    showPage(doc,3); expect(chapterProgress(doc)).toBe(1)
  })
})

describe('reading appearance', () => {
  it('keeps auto distinct from explicit palettes across every theme', () => {
    const previous = document.documentElement.dataset.theme
    try {
      for (const theme of Object.values(themeFamilies)) {
        const prefs = sanitizePreferences({size: 24})
        document.documentElement.dataset.theme = theme.dark
        expect(pagePalette(prefs)).toBe(palettes.ink)
        expect(pagePalette({...prefs, palette: 'paper'})).toBe(palettes.paper)
        document.documentElement.dataset.theme = theme.light
        expect(pagePalette(prefs)).toBe(palettes.paper)
      }
    } finally { if (previous) document.documentElement.dataset.theme = previous; else delete document.documentElement.dataset.theme }
  })
  it('keeps overrides scoped to selected typography and formats the default spacing', () => {
    expect(editionType({size:22})).toEqual({size:22})
    expect(editionType(null)).toBeNull()
    expect(shownValue('spacing',1.65,'it')).toBe('1,65')
  })
  it('keeps every opaque highlight pair readable on all palettes', () => {
    function luminance(hex:string) {
      return (hex.match(/[a-f0-9]{2}/g) ?? []).map(pair => parseInt(pair,16)/255)
        .map(n => n <= .04045 ? n / 12.92 : ((n + .055)/1.055) ** 2.4)
        .reduce((sum,n,i)=>sum + [.2126,.7152,.0722][i] * n, 0)
    }
    for (const palette of Object.keys(palettes)) {
      const styles = chapterStyles(sanitizePreferences({ ...defaults, palette }))
      const foreground = styles.match(/::highlight\(quire-active\) \{ color: (#[a-f0-9]{6});/)![1]
      const fills = Array.from(styles.matchAll(/::highlight\(quire-\w+\) \{ background: (#[a-f0-9]{6});/g), match=>match[1])
      expect(fills).toHaveLength(4)
      for (const fill of fills) expect((luminance(fill)+.05)/(luminance(foreground)+.05)).toBeGreaterThanOrEqual(4.5)
    }
  })
})

it('captures up to 64 Unicode code points of safe highlight context and skips hidden neighbors', async () => {
  const {captureRange} = await import('./anchors')
  const doc = document.implementation.createHTMLDocument('')
  doc.body.innerHTML = '<p>' + '📖'.repeat(100) + '<em>word</em> ' + '文'.repeat(80) +
    '<span hidden="">omitted</span><em>word</em> again</p>'
  const marks = [...doc.querySelectorAll('em')]
  async function capture(element: Element) {
    const range = doc.createRange()
    range.selectNodeContents(element.firstChild!)
    return (await captureRange(doc, {href:'a.xhtml'}, range, 'word'))?.text
  }
  expect(await capture(marks[0])).toEqual({highlight:'word', before:'📖'.repeat(64), after:' ' + '文'.repeat(63)})
  expect(await capture(marks[1])).toEqual({highlight:'word', after:' again'})
})
