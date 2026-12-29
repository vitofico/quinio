import { act, cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react'
import { afterEach, describe, expect, it, vi } from 'vitest'
import type { ComponentProps } from 'react'
import type { Epub } from '../books/epub'
import type { Replica } from '../data'
import { ask } from '../ask'
import { organisationKey } from '../notebookOrganisation'
vi.mock('../ask', () => ({ask: vi.fn()}))
const recordTurn = vi.hoisted(() => vi.fn())
vi.mock('./useReadingSession', async original => ({
  ...await original<typeof import('./useReadingSession')>(), useReadingSession: () => recordTurn,
}))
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
  displayRange: vi.fn(),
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
  subscribe: () => () => {}, updateBookmark: vi.fn(async (_key: string, edit: (rows?: unknown) => unknown) => edit([])),
  setBookmark: vi.fn(async () => {}), readReadingRecording: vi.fn(async () => ({enabled: false})),
}) as unknown as Replica
afterEach(() => { cleanup(); page = 0 })
async function open(book = epub, store = storage(), more: Partial<ComponentProps<typeof import('./Reader')['default']>> = {}) {
  const {default: Reader} = await import('./Reader')
  const onProgress = vi.fn(), onBack = vi.fn()
  render(<Reader epub={book} readerStorage={store} bookId="edition" title="Test" onProgress={onProgress} onCreateHighlight={vi.fn()} onBack={onBack} {...more} />)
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

it('opens where the reader stops after moving the position with the keyboard, not every step on the way', async () => {
  const spine = Array.from({length:20}, (_,i) => ({...epub.spine[0],href:i+'.xhtml'}))
  const toc = [{href:'5.xhtml', title:'The river', children:[]}]
  const {onProgress} = await open({...epub,spine,toc})
  const seek = screen.getByRole('slider',{name:'Book position'})
  vi.useFakeTimers()
  try {
    for (const value of ['25','26','27']) {
      fireEvent.change(seek,{target:{value}})
      act(() => vi.advanceTimersByTime(300))
    }
    expect(seek.getAttribute('aria-valuetext')).toBe('The river · 27%')
    expect(onProgress).not.toHaveBeenCalled()
    act(() => vi.advanceTimersByTime(300))
    expect(onProgress).toHaveBeenCalledTimes(1)
    expect(onProgress).toHaveBeenLastCalledWith(expect.any(String), .27, false)
    fireEvent.change(seek,{target:{value:'60'}})
    fireEvent.keyDown(seek,{key:'Escape'})
    act(() => vi.advanceTimersByTime(600))
    expect(onProgress).toHaveBeenCalledTimes(1)
    fireEvent.change(seek,{target:{value:'60'}})
    fireEvent.keyDown(seek,{key:'Enter'})
    expect(onProgress).toHaveBeenLastCalledWith(expect.any(String), .6, false)
    fireEvent.change(seek,{target:{value:'80'}})
    fireEvent.blur(seek)
    expect(onProgress).toHaveBeenLastCalledWith(expect.any(String), .8, false)
  } finally { vi.useRealTimers() }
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

it('opens keyboard help and searches nested contents without seeking until a section is chosen', async () => {
  const spine = [...epub.spine, {...epub.spine[0],href:'next.xhtml'}]
  const toc = [{href:'one.xhtml', title:'Opening', children:[{href:'next.xhtml',title:'Journey',children:[]}]},
    {href:'next.xhtml#end', title:'Conclusion', children:[]}]
  const {onProgress} = await open({...epub,spine,toc})
  const reader = screen.getByRole('region',{name:'Reader'})
  fireEvent.keyDown(reader,{key:'?', shiftKey:true})
  expect(screen.getByRole('heading', {name:'Keyboard shortcuts'})).toBeDefined()
  expect(screen.getByText('Space').closest('div')!.textContent).toBe('→↓PageDownSpaceNext page')
  expect(screen.getByText('←').closest('div')!.textContent).toContain('Previous page')
  fireEvent.keyDown(reader,{key:'Escape'})
  fireEvent.keyDown(reader,{key:'c'})
  const input = screen.getByLabelText('Search contents')
  fireEvent.change(input,{target:{value:'jour'}})
  expect(screen.queryByText('Conclusion')).toBeNull()
  expect(screen.getByText('Opening').getAttribute('aria-current')).toBe('location')
  expect(onProgress).not.toHaveBeenCalled()
  fireEvent.change(input,{target:{value:'open'}})
  expect(screen.getByText('Opening')).toBeDefined()
  expect(screen.queryByText(/Subsections/)).toBeNull()
  fireEvent.change(input,{target:{value:'jour'}})
  expect(screen.getByText('Subsections · 1')).toBeDefined()
  fireEvent.click(screen.getByText('Journey'))
  await waitFor(() => expect(onProgress).toHaveBeenLastCalledWith(expect.any(String), .5, false))
  fireEvent.click(screen.getByRole('button',{name:'Back to previous position'}))
  await waitFor(() => expect(onProgress).toHaveBeenLastCalledWith(expect.any(String), 0, false))
})

it('allows a deliberate turn past the last page to review passages or choose a queued book', async () => {
  await open()
  for (let turn = 0; turn < 3; turn++) fireEvent.click(screen.getByRole('button', {name:'Next'}))
  expect(screen.getByText('End of book')).toBeDefined()
  expect(screen.getByRole('link',{name:'Reading queue'}).getAttribute('href')).toBe('#/catalog/queue')
  fireEvent.click(screen.getByText('Review passages'))
  expect(screen.getByText('No saved passages')).toBeDefined()
})

it('reschedules idle hiding on activity, keeps an open panel visible and restores controls on Escape', async () => {
  const store = storage()
  vi.mocked(store.getPreference).mockImplementation(key => Promise.resolve(key === 'reader-tools' ? {autoHide:true} : undefined))
  await open(epub, store)
  const reader = screen.getByRole('region',{name:'Reader'})
  vi.useFakeTimers()
  try {
    fireEvent.pointerMove(reader)
    act(() => vi.advanceTimersByTime(7000))
    fireEvent.pointerMove(reader)
    act(() => vi.advanceTimersByTime(2000))
    expect(reader.classList.contains('qr-quiet')).toBe(false)
    act(() => vi.advanceTimersByTime(6000))
    expect(reader.classList.contains('qr-quiet')).toBe(true)
    fireEvent.keyDown(reader,{key:'Escape'})
    expect(reader.classList.contains('qr-quiet')).toBe(false)
    fireEvent.click(screen.getByRole('button',{name:'Appearance'}))
    act(() => vi.advanceTimersByTime(9000))
    expect(reader.classList.contains('qr-quiet')).toBe(false)
  } finally { vi.useRealTimers() }
})

it('credits the last page and finishes at 100% before a non-linear appendix', async () => {
  const spine = [...epub.spine, {...epub.spine[0],href:'appendix.xhtml',linear:false as const}]
  const {onProgress} = await open({...epub,spine})
  const next = screen.getByRole('button', {name:'Next'})
  fireEvent.click(next)
  fireEvent.click(next)
  recordTurn.mockClear()
  fireEvent.click(next)
  expect(recordTurn).toHaveBeenCalledTimes(1)
  expect(onProgress).toHaveBeenLastCalledWith(expect.any(String), 1, true)
})

it('keeps a passage comment independent of the current selection and releases editing on close', async () => {
  const {default: Reader} = await import('./Reader')
  const highlights = [{id:'a',text:'Quote',colour:'YELLOW',comment:'draft',locator:'{}'}]
  render(<Reader epub={epub} readerStorage={storage()} bookId="edition" title="Test" onProgress={vi.fn()}
    highlights={highlights} onEditHighlight={vi.fn()} onCreateHighlight={vi.fn()} onBack={vi.fn()} />)
  fireEvent.load(screen.getByTitle('Test'))
  const doc = (screen.getByTitle('Test') as HTMLIFrameElement).contentDocument!
  await waitFor(() => expect(doc.body.textContent).toBe('Bonjour'))
  fireEvent.click(screen.getByRole('button',{name:'Passages'}))
  fireEvent.click(screen.getByRole('button',{name:'Edit'}))
  const draft = screen.getByLabelText('Comment') as HTMLTextAreaElement
  fireEvent.change(draft,{target:{value:'my draft'}})
  const range = doc.createRange()
  range.selectNodeContents(doc.body)
  vi.spyOn(range,'cloneRange').mockReturnValue(range)
  range.getBoundingClientRect = () => new DOMRect()
  vi.spyOn(doc,'getSelection').mockReturnValue({rangeCount:1,removeAllRanges:vi.fn(),isCollapsed:false,getRangeAt:()=>range,toString:()=>'Bonjour'} as unknown as Selection)
  fireEvent(doc, new doc.defaultView!.Event('selectionchange'))
  expect(draft.value).toBe('my draft')
  fireEvent.click(screen.getByRole('button',{name:'Close panel'}))
  expect(screen.getByRole('group',{name:'Selected text'})).toBeTruthy()
})

it('marks a second section after jumping within the same resource', async () => {
  const toc = ['one','two'].map(title=>({href:'one.xhtml#'+title,title,children:[]}))
  const text = () => '<html xmlns="http://www.w3.org/1999/xhtml"><body><p id="one">Bon</p><p id="two">jour</p></body></html>'
  await open({...epub,toc,text})
  const contents = () => fireEvent.click(screen.getByRole('button',{name:'Contents'}))
  contents()
  fireEvent.click(screen.getByRole('button',{name:'Book map'}))
  fireEvent.click(screen.getByText('two'))
  fireEvent.click(screen.getByText('Jump · two'))
  await act(async () => { await new Promise(resolve => setTimeout(resolve, 70)) })
  contents()
  expect(screen.getByText('two').getAttribute('aria-current')).toBe('location')
  expect(screen.getByText('one').getAttribute('aria-current')).toBeNull()
})

it('opens the contents at the current chapter and follows the current search result', async () => {
  const shown: string[] = []
  Element.prototype.scrollIntoView = function (options) {
    shown.push(this.textContent + ' ' + (options as ScrollIntoViewOptions).block)
  }
  try {
    const spine = Array.from({length:50}, (_,i) => ({...epub.spine[0],href:i+'.xhtml'}))
    const toc = spine.map((item,i) => ({href:item.href, title:'Part '+i, children:[]}))
    const {default: Reader} = await import('./Reader')
    render(<Reader epub={{...epub,spine,toc}} readerStorage={storage()} bookId="edition" title="Test" locator={'{"href":"40.xhtml"}'}
      onProgress={vi.fn()} onCreateHighlight={vi.fn()} onBack={vi.fn()} />)
    fireEvent.load(screen.getByTitle('Test'))
    fireEvent.click(screen.getByRole('button',{name:'Contents'}))
    expect(shown).toEqual(['Part 40 center'])
    fireEvent.click(screen.getByRole('button',{name:'Find'}))
    fireEvent.change(screen.getByLabelText('Find in book'),{target:{value:'Bonjour'}})
    await waitFor(() => expect(screen.getByText('Matches · 50')).toBeDefined(), {timeout: 4000})
    fireEvent.submit(screen.getByLabelText('Find in book'))
    expect(shown.at(-1)).toBe('Bonjour nearest')
  } finally { Reflect.deleteProperty(Element.prototype, 'scrollIntoView') }
}, 10000)

it('names a bookmark with Enter and asks before removing one', async () => {
  const store = storage()
  vi.mocked(store.getBookmark).mockImplementation(async key =>
    key === 'positions:edition' ? [{id:'a',name:'Ferry',locator:'{}'}] as never : undefined)
  await open(epub, store)
  fireEvent.click(screen.getByRole('button',{name:'Pause & return'}))
  const remove = await screen.findByRole('button',{name:/^Remove bookmark/})
  vi.mocked(ask).mockResolvedValueOnce(false)
  fireEvent.click(remove)
  await act(async () => {})
  expect(store.updateBookmark).not.toHaveBeenCalled()
  const name = screen.getByRole('textbox',{name:'Bookmark name'})
  fireEvent.change(name,{target:{value:'Harbour'}})
  fireEvent.submit(name)
  await waitFor(() => expect(store.updateBookmark).toHaveBeenCalledTimes(1))
  await screen.findByRole('button',{name:/Go to bookmark 1 · Harbour/})
  vi.mocked(ask).mockResolvedValueOnce(true)
  fireEvent.click(screen.getByRole('button',{name:/^Remove bookmark/}))
  await waitFor(() => expect(store.updateBookmark).toHaveBeenCalledTimes(2))
})

it('asks before a pause bookmark goes with its note, and only then', async () => {
  const store = storage()
  let note = 'Ask about the letter'
  vi.mocked(store.getBookmark).mockImplementation(async key => key === 'edition' ? {locator:'{}',passage:'',note} as never : undefined)
  vi.mocked(ask).mockReset().mockResolvedValue(false)
  await open(epub, store)
  fireEvent.click(screen.getByRole('button',{name:'Pause & return'}))
  fireEvent.click(screen.getByRole('button',{name:'Remove bookmark'}))
  await act(async () => {})
  expect(ask).toHaveBeenCalledTimes(1)
  expect(store.setBookmark).not.toHaveBeenCalled()
  cleanup()
  note = ''
  await open(epub, store)
  fireEvent.click(screen.getByRole('button',{name:'Pause & return'}))
  fireEvent.click(screen.getByRole('button',{name:'Remove bookmark'}))
  await waitFor(() => expect(store.setBookmark).toHaveBeenCalledWith('edition', null))
  expect(ask).toHaveBeenCalledTimes(1)
})

it('tells bookmarks that did not load from one that was not saved, and loads them again on request', async () => {
  const store = storage()
  let broken = true
  vi.mocked(store.getBookmark).mockImplementation(async key => {
    if (key !== 'positions:edition') return undefined
    if (broken) throw new Error('unavailable')
    return [{id:'a',name:'Ferry',locator:'{}'}] as never
  })
  await open(epub, store)
  fireEvent.click(screen.getByRole('button',{name:'Pause & return'}))
  await screen.findByText('Could not load bookmarks')
  expect(screen.queryByText('Could not save bookmark')).toBeNull()
  broken = false
  fireEvent.click(screen.getByRole('button',{name:'Retry'}))
  await screen.findByRole('button',{name:/Go to bookmark 1 · Ferry/})
  expect(screen.queryByText('Could not load bookmarks')).toBeNull()
})

const region = () => screen.getByRole('region', {name:'Reader'})
const chapterDoc = () => (screen.getByTitle('Test') as HTMLIFrameElement).contentDocument!
const chapterText = (body: string) => '<html xmlns="http://www.w3.org/1999/xhtml"><body>' + body + '</body></html>'
function select(doc: Document, quote: string) {
  const range = doc.createRange()
  range.selectNodeContents(doc.body)
  vi.spyOn(range,'cloneRange').mockReturnValue(range)
  range.getBoundingClientRect = () => new DOMRect()
  vi.spyOn(doc,'getSelection').mockReturnValue({rangeCount:1,removeAllRanges:vi.fn(),isCollapsed:!quote,getRangeAt:()=>range,toString:()=>quote} as unknown as Selection)
  fireEvent(doc, new doc.defaultView!.Event('selectionchange'))
}

it('names search results by their chapter title and shows them while the rest is searched', async () => {
  const spine = ['one.xhtml','two.xhtml','three.xhtml'].map(href => ({...epub.spine[0],href}))
  const toc = [{href:'one.xhtml',title:'The river',children:[]}]
  const text = vi.fn(epub.text)
  await open({...epub,spine,toc,text})
  fireEvent.click(screen.getByRole('button',{name:'Find'}))
  const results = document.querySelector('.qr-search-results')!
  vi.useFakeTimers()
  try {
    fireEvent.change(screen.getByLabelText('Find in book'),{target:{value:'Bonjour'}})
    for (let step = 0; step < 9 && !results.textContent; step++) act(() => { vi.advanceTimersToNextTimer() })
    expect(results.textContent).toBe('The river · 1Bonjour')
    expect(text).not.toHaveBeenCalledWith('three.xhtml')
    fireEvent.click(screen.getByRole('button',{name:'Bonjour'}))
    expect(screen.getByRole('button',{name:'Bonjour'}).getAttribute('aria-current')).toBe('location')
    act(() => vi.advanceTimersByTime(1000))
  } finally { vi.useRealTimers() }
  expect(screen.getByText('1 / 3')).toBeDefined()
  expect(screen.getAllByRole('heading',{level:3}).map(item => item.textContent)).toEqual(['The river · 1','Chapter 2 · 1','Chapter 3 · 1'])
})

it('shows what each saved passage was marked as and where it sits', async () => {
  const store = storage()
  vi.mocked(store.getPreference).mockImplementation(async key => key === organisationKey
    ? {legend:{YELLOW:'Quote'}} as never : undefined)
  const spine = [...epub.spine, {...epub.spine[0],href:'two.xhtml'}]
  await open({...epub,spine,toc:[{href:'two.xhtml',title:'The river',children:[]}]}, store,
    {highlights:[{id:'a',text:'Words',colour:'YELLOW',locator:'{"href":"two.xhtml"}'},{id:'b',text:'Lost',colour:'PINK',locator:'{}'}]})
  fireEvent.click(screen.getByRole('button',{name:'Passages'}))
  expect(screen.getByText('Yellow · Quote · The river').dataset.colour).toBe('YELLOW')
  expect(screen.getByText('Pink')).toBeDefined()
})

it('never claims there are no earlier comments before it knows, and asks before clearing them', async () => {
  const store = storage()
  const version = {comment:'An earlier thought',retained_at:1,updated_at:'x'}
  const commentHistory = vi.fn().mockRejectedValueOnce(new Error('unavailable')).mockResolvedValue([version])
  const clearCommentHistory = vi.fn(async () => {})
  Object.assign(store, {commentHistory, clearCommentHistory})
  vi.mocked(ask).mockReset().mockResolvedValueOnce(false).mockResolvedValueOnce(true)
  await open(epub, store, {highlights:[{id:'a',text:'Words',colour:'YELLOW',locator:'{}'}], onEditHighlight:vi.fn()})
  fireEvent.click(screen.getByRole('button',{name:'Passages'}))
  const earlier = screen.getByRole('button',{name:'Previous comments (30 days)'})
  fireEvent.click(earlier)
  expect(screen.queryByText('No previous comments')).toBeNull()
  await screen.findByText('Could not load comment history')
  expect(screen.queryByText('No previous comments')).toBeNull()
  fireEvent.click(earlier)
  fireEvent.click(await screen.findByRole('button',{name:'Restore comment'}))
  await waitFor(() => expect(commentHistory).toHaveBeenCalledTimes(3))
  await act(async () => {})
  expect(screen.getByText('An earlier thought')).toBeDefined()
  const clear = screen.getByRole('button',{name:'Clear comment history'})
  fireEvent.click(clear)
  await act(async () => {})
  expect(clearCommentHistory).not.toHaveBeenCalled()
  fireEvent.click(clear)
  await screen.findByText('No previous comments')
  expect(clearCommentHistory).toHaveBeenCalledTimes(1)
  expect(screen.queryByRole('button',{name:'Clear comment history'})).toBeNull()
})

it('keeps an unsaved passage comment when the panel closes, until it is cancelled', async () => {
  await open(epub, storage(), {highlights:[{id:'a',text:'Words',colour:'YELLOW',comment:'old',locator:'{}'}], onEditHighlight:vi.fn()})
  const passages = screen.getByRole('button',{name:'Passages'})
  const draft = () => screen.getByLabelText('Comment') as HTMLTextAreaElement
  fireEvent.click(passages)
  fireEvent.click(screen.getByRole('button',{name:'Edit'}))
  fireEvent.change(draft(),{target:{value:'a long thought'}})
  fireEvent.keyDown(draft(),{key:'Escape'})
  expect(screen.queryByLabelText('Comment')).toBeNull()
  fireEvent.click(passages)
  fireEvent.click(screen.getByRole('button',{name:'Edit'}))
  expect(draft().value).toBe('a long thought')
  fireEvent.click(screen.getByRole('button',{name:'Cancel'}))
  fireEvent.click(screen.getByRole('button',{name:'Edit'}))
  expect(draft().value).toBe('old')
})

it('gives the page back after an external link is followed, and says when an internal one leads nowhere', async () => {
  await open({...epub, text: () => chapterText('<a href="https://example.org/">Bon</a><a href="gone.xhtml">jour</a>')} as Epub)
  const [outside, missing] = [...chapterDoc().querySelectorAll('a')]
  const pages = document.querySelector('.qr-pages')!
  const click = (item: Element) => fireEvent(item, new (chapterDoc().defaultView as unknown as typeof globalThis).MouseEvent('click',{bubbles:true,cancelable:true}))
  click(outside)
  expect(pages.hasAttribute('inert')).toBe(true)
  const link = screen.getByRole('link',{name:/Open external link/})
  link.addEventListener('click', event => event.preventDefault())
  fireEvent.click(link)
  await waitFor(() => expect(screen.queryByRole('link',{name:/Open external link/})).toBeNull())
  expect(pages.hasAttribute('inert')).toBe(false)
  click(missing)
  expect(screen.getByText('Reference unavailable')).toBeDefined()
  // The next page is not read around a message about the last one.
  fireEvent.click(screen.getByRole('button',{name:'Next'}))
  expect(screen.queryByText('Reference unavailable')).toBeNull()
})

it('says when a named bookmark points outside this edition', async () => {
  const store = storage()
  vi.mocked(store.getBookmark).mockImplementation(async key =>
    key === 'positions:edition' ? [{id:'a',name:'Ferry',locator:'{"href":"gone.xhtml"}'}] as never : undefined)
  await open(epub, store)
  fireEvent.click(screen.getByRole('button',{name:'Pause & return'}))
  fireEvent.click(await screen.findByRole('button',{name:/^Go to bookmark/}))
  expect(screen.getByText('Passage location unavailable')).toBeDefined()
})

it('keeps the comment while its selection is adjusted, and puts both away on Escape', async () => {
  await open()
  const doc = chapterDoc()
  const comment = () => screen.getByLabelText(/^Comment/) as HTMLInputElement
  select(doc, 'Bon')
  fireEvent.change(comment(),{target:{value:'my thought'}})
  select(doc, 'Bonjour')
  expect(comment().value).toBe('my thought')
  fireEvent.keyDown(region(),{key:'Escape'})
  expect(screen.queryByRole('group',{name:'Selected text'})).toBeNull()
  expect(region().classList.contains('qr-quiet')).toBe(false)
  select(doc, 'Bon')
  expect(comment().value).toBe('')
})

it('opens panels by key with Caps Lock on, and turns pages while a toolbar button has focus', async () => {
  const {onProgress} = await open()
  fireEvent.keyDown(region(),{key:'C'})
  expect(screen.getByRole('heading',{name:'Contents'})).toBeDefined()
  const close = screen.getByRole('button',{name:'Close panel'})
  fireEvent.keyDown(close,{key:'ArrowRight'})
  expect(onProgress).not.toHaveBeenCalled()
  fireEvent.click(close)
  const next = screen.getByRole('button',{name:'Next'})
  fireEvent.keyDown(next,{key:' '})
  expect(onProgress).not.toHaveBeenCalled()
  fireEvent.keyDown(next,{key:'ArrowRight'})
  expect(onProgress).toHaveBeenLastCalledWith(expect.any(String), .5, false)
})

it('saves how far a scroll got when the reader leaves before it settles', async () => {
  const store = storage()
  vi.mocked(store.getPreference).mockImplementation(async key => key === 'reader' ? {layout:'scroll'} as never : undefined)
  const {onProgress} = await open(epub, store)
  const doc = chapterDoc()
  fireEvent.touchStart(doc.body, {touches:[]})
  page = 1
  fireEvent.scroll(doc)
  expect(onProgress).not.toHaveBeenCalled()
  cleanup()
  expect(onProgress).toHaveBeenLastCalledWith(expect.any(String), .5, false)
})

it('stores a choice at once and then only where a slider stops, also on leaving', async () => {
  const store = Object.assign(storage(), {setPreference: vi.fn(async () => {})})
  await open(epub, store)
  fireEvent.click(screen.getByRole('button',{name:'Appearance'}))
  const size = screen.getByRole('slider',{name:'Text size'})
  vi.useFakeTimers()
  try {
    for (let value = 20; value <= 30; value++) fireEvent.change(size,{target:{value}})
    expect(chapterDoc().head.textContent).toContain('font-size: 30px')
    expect(store.setPreference).toHaveBeenCalledTimes(1)
    expect(store.setPreference).toHaveBeenLastCalledWith('reader', expect.objectContaining({size:20}))
    act(() => vi.advanceTimersByTime(300))
    expect(store.setPreference).toHaveBeenCalledTimes(2)
    expect(store.setPreference).toHaveBeenLastCalledWith('reader', expect.objectContaining({size:30}))
    fireEvent.change(size,{target:{value:24}})
    fireEvent.change(size,{target:{value:22}})
    cleanup()
    expect(store.setPreference).toHaveBeenCalledTimes(4)
    expect(store.setPreference).toHaveBeenLastCalledWith('reader', expect.objectContaining({size:22}))
  } finally { vi.useRealTimers() }
})
