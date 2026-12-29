import { describe, expect, it, vi } from 'vitest'
import type { Epub } from '../books/epub'
import { documentHash } from './anchors'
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

it('plays packaged sound and film, and shows the fallback text of what is missing', async () => {
  const source = book(`<html xmlns="http://www.w3.org/1999/xhtml"><body>
    <audio id="own" src="song.mp3"><p>No sound</p></audio>
    <video id="nested"><source src="https://example.org/film.webm"/><source src="film.mp4"/><p>No film</p></video>
    <audio id="remote" src="https://example.org/song.mp3"><p>Listen online</p></audio>
    <audio id="script" src="page.html"><p>Not a sound</p></audio></body></html>`)
  const types: Record<string, string> = {'song.mp3': 'audio/mpeg', 'film.mp4': 'video/mp4', 'page.html': 'text/html'}
  source.mediaType = path => types[path]
  source.bytes = path => types[path] ? new Uint8Array([1]) : undefined
  const revoke = vi.fn()
  vi.stubGlobal('URL', class extends URL {
    static createObjectURL = vi.fn((blob: Blob) => 'blob:' + blob.type)
    static revokeObjectURL = revoke
  })
  try {
    const doc = document.implementation.createHTMLDocument('')
    const release = mountChapter(doc, source, 'one.xhtml')
    const own = doc.getElementById('own')!, nested = doc.getElementById('nested')!
    expect([own.localName, own.getAttribute('src'), own.hasAttribute('controls')]).toEqual(['audio', 'blob:audio/mpeg', true])
    expect([nested.localName, nested.hasAttribute('src'), nested.hasAttribute('controls')]).toEqual(['video', false, true])
    expect([...nested.querySelectorAll('source')].map(item => item.getAttribute('src'))).toEqual([null, 'blob:video/mp4'])
    for (const id of ['remote', 'script']) {
      expect(doc.getElementById(id)!.localName).toBe('span')
      expect(doc.getElementById(id)!.querySelector('p')).not.toBeNull()
    }
    // Passages are checked against a copy without assets, and were saved before players worked.
    const copy = document.implementation.createHTMLDocument('')
    mountChapter(copy, source, 'one.xhtml', false)
    expect(copy.querySelectorAll('audio, video')).toHaveLength(4)
    expect(await documentHash(doc)).toBe(await documentHash(copy))
    release()
    expect(revoke).toHaveBeenCalledTimes(2)
  } finally { vi.unstubAllGlobals() }
})
