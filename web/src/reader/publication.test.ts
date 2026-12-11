import { describe, expect, it } from 'vitest'
import type { Epub } from '../books/epub'
import { mountChapter } from './publication'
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
