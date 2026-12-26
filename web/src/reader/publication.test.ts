import { describe, expect, it, vi } from 'vitest'
import type { Epub } from '../books/epub'
import { mountChapter, chapterSearchText } from './publication'
const book = (content: string) => ({metadata: {language: 'fr'}, text: () => content}) as unknown as Epub
const html = (attributes = '', body = '') => `<html xmlns="http://www.w3.org/1999/xhtml" ${attributes}><body ${body}><p>Bonjour <span lang="de">Guten Tag</span></p></body></html>`
describe('publication language', () => {
  it('falls back to package language and preserves mixed-language text', () => {
    const doc = document.implementation.createHTMLDocument('')
    const release = mountChapter(doc, book(html()), 'chapter', false)
    expect(doc.body.lang).toBe('fr')
    expect(doc.querySelector('span')?.getAttribute('lang')).toBe('de')
    release()
  })
  it('prefers explicit body and root declarations over the package', () => {
    for (const [source, expected] of [[html('lang="it"'), 'it'], [html('lang="it"', 'lang="es"'), 'es'], [html('xml:lang="it"'), 'it']]) {
      const doc = document.implementation.createHTMLDocument('')
      mountChapter(doc, book(source), 'chapter', false)
      expect(doc.body.lang).toBe(expected)
    }
  })
})

it('keeps SVG targets, embedded raster images and inert object fallback searchable', () => {
  const doc = document.implementation.createHTMLDocument('')
  const source = book(`<html xmlns="http://www.w3.org/1999/xhtml"><body>
    <img src="diagram.svg#one"/><img src="diagram.svg#two"/>
    <img src="data:image/gif;base64,R0lGODlhAQABAIAAAAAAAP///ywAAAAAAQABAAACAUwAOw=="/>
    <object data="other.html"><p>Fallback</p></object></body></html>`)
  source.mediaType = () => 'image/svg+xml'
  source.bytes = () => new Uint8Array([1])
  const revoke = vi.fn()
  vi.stubGlobal('URL', class extends URL {
    static createObjectURL = vi.fn().mockReturnValueOnce('blob:svg').mockReturnValueOnce('blob:gif')
    static revokeObjectURL = revoke
  })
  try {
    const release = mountChapter(doc, source, 'one.xhtml')
    expect([...doc.images].map(img => img.getAttribute('src'))).toEqual(['blob:svg#one','blob:svg#two','blob:gif'])
    expect(doc.querySelector('object')).toBeNull()
    expect(doc.body.textContent).toContain('Fallback')
    expect(chapterSearchText(source,'one.xhtml')).toContain('Fallback')
    release()
    expect(revoke).toHaveBeenCalledTimes(2)
  } finally { vi.unstubAllGlobals() }
})
