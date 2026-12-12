import { act, cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react'
import { afterEach, describe, expect, it, vi } from 'vitest'
import type { Epub } from '../books/epub'
import type { Replica } from '../data'
let page = 0
vi.mock('./fonts', () => ({loadReaderFonts: vi.fn(() => Promise.reject(new Error('offline')))}))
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
    expect(onProgress).toHaveBeenLastCalledWith(expect.any(String), 1, true)
    const saved = JSON.parse(onProgress.mock.calls.at(-1)![0])
    expect(saved).toMatchObject({href: 'one.xhtml', locations: {progression: 1}})
  })
  it('uses declared RTL page progression for physical arrow navigation', async () => {
    const {onProgress} = await open({...epub, pageProgression: 'rtl'})
    fireEvent.keyDown(screen.getByRole('region', {name: 'Reader'}), {key: 'ArrowLeft'})
    expect(onProgress).toHaveBeenLastCalledWith(expect.any(String), .5, false)
    expect(screen.getByRole('button', {name: 'Next page'}).title).toBe('Next page')
  })
})

it('does not complete a long last chapter on entry even when overall progress is 98 percent', async () => {
  const spine = Array.from({length:50}, (_,i) => ({...epub.spine[0],href:i+'.xhtml'}))
  const {onProgress} = await open({...epub,spine})
  fireEvent.change(screen.getByRole('slider',{name:'Book position'}),{target:{value:'98'}})
  await waitFor(() => expect(onProgress).toHaveBeenLastCalledWith(expect.any(String), .98, false))
  await waitFor(() => expect(onProgress.mock.calls.length).toBeGreaterThan(1))
  expect(onProgress.mock.calls.every(row => row[2] === false)).toBe(true)
  fireEvent.click(screen.getByRole('button',{name:'Next'}))
  fireEvent.click(screen.getByRole('button',{name:'Next'}))
  expect(onProgress).toHaveBeenLastCalledWith(expect.any(String), 1, true)
})

it('only commits a seek at release, leaving a cancelled preview untouched', async () => {
  const spine = Array.from({length:20}, (_,i) => ({...epub.spine[0],href:i+'.xhtml'}))
  const {onProgress} = await open({...epub,spine})
  const seek = screen.getByRole('slider',{name:'Book position'})
  fireEvent.pointerDown(seek,{pointerId:1})
  fireEvent.change(seek,{target:{value:'10'}})
  fireEvent.change(seek,{target:{value:'20'}})
  expect(onProgress).not.toHaveBeenCalled()
  fireEvent.pointerCancel(seek,{pointerId:1})
  expect((seek as HTMLInputElement).value).toBe('0')
  fireEvent.pointerDown(seek,{pointerId:2})
  fireEvent.change(seek,{target:{value:'25'}})
  fireEvent.change(seek,{target:{value:'50'}})
  expect(onProgress).not.toHaveBeenCalled()
  fireEvent.pointerUp(seek,{pointerId:2})
  expect(onProgress).toHaveBeenLastCalledWith(expect.any(String), .5, false)
})

it('previews five nested sections without a progress write until Jump', async () => {
  const spine = Array.from({length:100}, (_,i) => ({...epub.spine[0],href:i+'.xhtml'}))
  const section = (i:number) => ({href:spine[i].href,title:'Section '+i,children:[]})
  const {onProgress} = await open({...epub,spine,toc:[{...section(0),children:[1,2,3,4,5].map(section)}]})
  fireEvent.click(screen.getByRole('button',{name:'Contents'}))
  fireEvent.click(screen.getByRole('button',{name:'Book map'}))
  for (let i=1;i<=5;i++) fireEvent.click(screen.getByText('Section '+i))
  fireEvent.click(screen.getByRole('button',{name:'Close panel'}))
  expect(onProgress).not.toHaveBeenCalled()
  fireEvent.click(screen.getByRole('button',{name:'Contents'}))
  fireEvent.click(screen.getByText('Section 3'))
  fireEvent.click(screen.getByText('Jump · Section 3'))
  expect(onProgress).toHaveBeenLastCalledWith(expect.any(String), .03, false)
})

it('keeps restored global and edition styles when the cached fonts arrive before React commits', async () => {
  const {loadReaderFonts} = await import('./fonts')
  let finishFonts!: () => void, finishStorage!: () => void
  vi.mocked(loadReaderFonts).mockImplementationOnce(() => new Promise(resolve => {
    finishFonts = () => resolve({css:'/* cached face */', release:vi.fn()})
  }))
  const store = storage()
  vi.mocked(store.getPreference).mockImplementation(key => key === 'reader'
    ? new Promise(resolve => {finishStorage = () => resolve({size:23, palette:'midnight'})})
    : Promise.resolve({paragraphSpacing:2}))
  const {onProgress} = await open(epub, store)
  const doc = (screen.getByTitle('Test') as HTMLIFrameElement).contentDocument!
  await act(async () => {
    finishStorage()
    await Promise.resolve()
    await Promise.resolve()
    finishFonts()
  })
  const styles = doc.head.textContent
  expect(styles).toContain('cached face')
  expect(styles).toContain('font-size: 23px')
  expect(styles).toContain('background: #161c2b')
  expect(styles).toContain('margin-block: 2em')
  expect(onProgress).not.toHaveBeenCalled()
})
