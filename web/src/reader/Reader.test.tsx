import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react'
import { afterEach, describe, expect, it, vi } from 'vitest'
import type { Epub } from '../books/epub'
import type { Replica } from '../data'
let page = 0
vi.mock('./fonts', () => ({loadReaderFonts: () => Promise.reject(new Error('offline'))}))
vi.mock('./anchors', async original => ({
  ...await original<typeof import('./anchors')>(),
  pageCount: () => 3,
  currentPage: () => page,
  chapterProgress: () => page / 2,
  showPage: (_doc: Document, next: number) => { page = next },
  viewportRange: (doc: Document) => {
    const range = doc.createRange(); range.selectNodeContents(doc.body); return range
  },
  captureRange: async (_doc: Document, locator: object) => locator,
  resolveRange: async () => undefined,
}))
const epub = {
  identity: {content_hash: 'edition', metadata_id: null, identity_hash_version: 1},
  metadata: {title: 'Test', language: 'fr'},
  spine: [{href: 'one.xhtml', mediaType: 'application/xhtml+xml'}], toc: [],
  text: () => '<html xmlns="http://www.w3.org/1999/xhtml"><body><p>Bonjour</p></body></html>',
  mediaType: () => undefined, bytes: () => undefined,
} as unknown as Epub
const storage = () => ({getPreference: vi.fn(async () => undefined), getBookmark: vi.fn(async () => undefined),
  setBookmark: vi.fn(async () => {}), readReadingRecording: vi.fn(async () => ({enabled: false})),
}) as unknown as Replica
afterEach(() => { cleanup(); page = 0 })
async function open(book = epub, store = storage()) {
  const {default: Reader} = await import('./Reader')
  const onProgress = vi.fn(), onBack = vi.fn()
  render(<Reader epub={book} readerStorage={store} bookId="edition" title="Test" onProgress={onProgress} onCreateHighlight={vi.fn()} onBack={onBack} />)
  fireEvent.load(screen.getByTitle('Test'))
  await waitFor(() => expect((screen.getByTitle('Test') as HTMLIFrameElement).contentDocument?.body.textContent).toBe('Bonjour'))
  await new Promise(resolve => setTimeout(resolve, 40))
  return {onProgress, onBack, store}
}
describe('reader durable navigation', () => {
  it('persists successive page turns before immediate close, without relying on scroll events', async () => {
    const {onProgress, onBack} = await open()
    fireEvent.click(screen.getByRole('button', {name: /^Next$/}))
    fireEvent.click(screen.getByRole('button', {name: /^Next$/}))
    fireEvent.click(screen.getByRole('button', {name: 'Close book'}))
    expect(onBack).toHaveBeenCalledTimes(1)
    expect(onProgress).toHaveBeenLastCalledWith(expect.any(String), 1)
    const saved = JSON.parse(onProgress.mock.calls.at(-1)![0])
    expect(saved).toMatchObject({href: 'one.xhtml', locations: {progression: 1}})
  })
  it('uses declared RTL page progression for physical arrow navigation', async () => {
    const {onProgress} = await open({...epub, pageProgression: 'rtl'})
    fireEvent.keyDown(screen.getByRole('region', {name: 'Reader'}), {key: 'ArrowLeft'})
    expect(onProgress).toHaveBeenLastCalledWith(expect.any(String), .5)
    expect(screen.getByRole('button', {name: 'Next page'}).title).toBe('Next page')
  })
})
