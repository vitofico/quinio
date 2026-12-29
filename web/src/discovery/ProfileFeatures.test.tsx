import 'fake-indexeddb/auto'
import { act, cleanup, fireEvent, render, renderHook, screen, waitFor } from '@testing-library/react'
import { afterEach, expect, it, vi } from 'vitest'
import { openReplica, type Highlight, type Replica, type ShelfBook } from '../data'
import { empty } from '../useReplica'
import { DiscoveryPanel } from './DiscoveryPanel'
import { ReadingCalendar } from './ReadingCalendar'
import { readingStatistics } from './readingStatistics'
import { YearReview } from './YearReview'
import { ReadingStatisticsPanel } from './ReadingStatisticsPanel'
import { Reflection } from './Reflection'
import { TasteProfile } from './TasteUi'
import { profileLabels } from './profileLabels'
import { useTaste } from './useTaste'
import type { RatingPrompt } from './useRatingPrompt'

const replicas: Replica[] = []
async function account() {
  const store = await openReplica(crypto.randomUUID())
  replicas.push(store)
  return store
}
afterEach(() => {
  cleanup()
  for (const replica of replicas.splice(0)) replica.close()
})

it('provides standalone discovery without mounting stats or invoking an API', () => {
  const request = vi.fn()
  render(<DiscoveryPanel page="discover" books={[]} request={request} />)
  expect(screen.getByLabelText('ISBN')).toBeTruthy()
  expect(screen.queryByText('Statistics')).toBeNull()
  expect(request).not.toHaveBeenCalled()
})

it('counts active sessions once per local day across hour boundaries and drills into books', () => {
  const base = {bookId:'a', title:'My book', startedAt:Date.UTC(2026, 0, 31, 21, 58), utcOffsetMinutes:60}
  const {calendar} = readingStatistics([
    {...base,id:'a', seconds:3900},
    {...base,id:'b', seconds:60},
  ])
  const open = vi.fn()
  render(<ReadingCalendar calendar={calendar} locale="en" open={open} ids={new Set(['a'])} duration={n => n+'s'} />)
  fireEvent.click(screen.getByText('Reading calendar'))
  expect(screen.getByRole('button',{name:'February 1, 2026 · 180s'})).toBeTruthy()
  fireEvent.click(screen.getByRole('button',{name:'Sessions'}))
  expect(screen.getByRole('button',{name:'February 1, 2026 · Sessions · 1'})).toBeTruthy()
  fireEvent.click(screen.getByRole('button',{name:'Previous month'}))
  expect(screen.getByRole('button',{name:'January 31, 2026 · Sessions · 2'})).toBeTruthy()
  fireEvent.click(screen.getByRole('button',{name:'My book'}))
  expect(open).toHaveBeenCalledWith('a')
})

it('explains why a source was picked, diversifies, and respects durable account-scoped exclusions', async () => {
  const first = await account(), second = await account()
  const origin: ShelfBook = {key:'one',title:'Loved',author:'Eve',subjects:['Science'],hasDownload:true,localOnly:true,synced:false}
  const snapshot = {...empty, books:[origin, {...origin,key:'two',title:'Familiar book'},
    {...origin,key:'three',title:'New writer',author:'Kai'}]}
  const hook = renderHook(store => useTaste(store,snapshot), {initialProps:first})
  await waitFor(() => expect(hook.result.current.exclude).toBeDefined())
  await act(() => hook.result.current.rate('one',5))
  expect(hook.result.current.suggestions).toEqual(['two','three'])
  const view = render(<TasteProfile recommendations lang="en" books={snapshot.books} taste={hook.result.current}
    open={vi.fn()} prompt={{} as RatingPrompt} syncAvailable={false} />)
  expect(screen.getByText(/Same author as/).textContent).toContain('Loved')
  expect(screen.getByText(/Shared subject with/).textContent).toContain('science')
  fireEvent.click(screen.getByText('More variety'))
  expect(view.container.querySelector('li button')?.textContent).toBe('New writer')
  await act(() => hook.result.current.exclude!('one',true))
  expect(hook.result.current.suggestions).toEqual([])
  expect(hook.result.current.ratings.get('one')).toBe(5)
  hook.rerender(second)
  await waitFor(() => expect(hook.result.current.excluded?.size).toBe(0))
  hook.rerender(first)
  await waitFor(() => expect(hook.result.current.excluded?.has('one')).toBe(true))
  await act(() => hook.result.current.exclude!('one',false))
  expect(hook.result.current.suggestions).toEqual(['two','three'])
})

it('filters annual reviews by completion year, omits deleted passages and isolates browser reflections', async () => {
  const first = await account(), second = await account()
  const completed = {id:'a',title:'Volume I',status:'finished',subjects:['Physics'],completedAt:'2026-03-05T12:00:00Z'}
  const books = [completed, {...completed,id:'b',title:'Volume II',completedAt:'2025-03-05T12:00:00Z'}]
  const mark: Highlight = {id:'mark',document:{content_hash:'a'},locator:'',text:'Excerpt',book_title:'Volume I',
    colour:'GREEN',created_at:Date.UTC(2026,2,2),updated_at:Date.UTC(2026,2,2)}
  const props = {books, highlights:[mark,{...mark,id:'deleted',text:'Gone',deleted_at:123}], lang:'en', t:(s:string)=>s}
  const view = render(<YearReview {...props} storage={first} />)
  expect(screen.getByText('Excerpt')).toBeTruthy()
  expect(screen.queryByText('Gone')).toBeNull()
  expect(screen.getByText(/Science · 1/)).toBeTruthy()
  fireEvent.click(screen.getByText('Reading journal · Volume I'))
  const journal = await screen.findByRole('textbox')
  fireEvent.change(journal,{target:{value:'My thought'}})
  fireEvent.click(screen.getByText('Save'))
  await screen.findByText('Saved')
  view.rerender(<YearReview {...props} storage={second} />)
  expect((await screen.findByRole('textbox') as HTMLTextAreaElement).value).toBe('')
  view.rerender(<YearReview {...props} storage={first} />)
  expect((await screen.findByRole('textbox') as HTMLTextAreaElement).value).toBe('My thought')
  fireEvent.change(screen.getByLabelText('Year'), {target:{value:'2025'}})
  expect(screen.getByText('Reading journal · Volume II')).toBeTruthy()
  expect(screen.queryByText('Excerpt')).toBeNull()
})

it('uses localized profile labels', () => {
  expect(['en','es','it','fr','de'].map(lang => profileLabels(lang)('year'))).toEqual(['Year','Año','Anno','Année','Jahr'])
})

it('keeps session reflections editable independently of sessions and supports erasure', async () => {
  const storage = await account()
  const sessions = [{id:'s',bookId:'a',title:'Saved book',startedAt:Date.UTC(2026,1,1,12),utcOffsetMinutes:0,seconds:60}]
  const {calendar} = readingStatistics(sessions)
  const view = render(<ReadingCalendar calendar={calendar} locale="en" duration={n => n+'s'} journal={{storage,sessions}} />)
  fireEvent.click(screen.getByText('Reading calendar'))
  fireEvent.click(screen.getByText('Reading journal'))
  fireEvent.click(screen.getByText(/Reading journal · Saved book/))
  fireEvent.change(await screen.findByRole('textbox'),{target:{value:'My reflection'}})
  fireEvent.click(screen.getByText('Save'))
  await screen.findByText('Saved')
  view.rerender(<YearReview books={[]} lang="en" t={s=>s} storage={storage} />)
  fireEvent.click(await screen.findByText('All reflections · 1'))
  fireEvent.click(screen.getByText(/My reflection/))
  const textarea = await screen.findByRole('textbox')
  expect((textarea as HTMLTextAreaElement).value).toBe('My reflection')
  fireEvent.change(textarea, {target:{value:''}})
  fireEvent.click(screen.getByText('Save'))
  await waitFor(() => expect(screen.queryByText('All reflections · 1')).toBeNull())
  expect((await storage.getPreference<Map<string,string>>('journal-entries'))?.size).toBe(0)
})

it('brings an unsaved reflection back to its own library, and saves it only when asked', async () => {
  const storage = await account(), other = await account()
  const reflection = (store: Replica) => <Reflection id="book:a" title="Volume I" storage={store} lang="en" />
  const text = async () => (await screen.findByRole('textbox') as HTMLTextAreaElement).value
  const view = render(reflection(storage))
  fireEvent.click(screen.getByText(/Volume I/))
  fireEvent.change(await screen.findByRole('textbox'), {target:{value:'Half a thought'}})
  view.unmount()
  const elsewhere = render(reflection(other))
  expect(screen.queryByRole('textbox')).toBeNull()
  elsewhere.unmount()
  const back = render(reflection(storage))
  expect(await text()).toBe('Half a thought')
  expect(await storage.getPreference('journal-entries')).toBeUndefined()
  // Another tab saved the entry meanwhile: the draft does not silently replace it.
  await storage.setPreference('journal-entries', new Map([['book:a', 'From another tab']]))
  fireEvent.click(screen.getByText('Save'))
  await screen.findByText('From another tab')
  fireEvent.click(screen.getByText('Keep mine'))
  await screen.findByText('Saved')
  expect(await storage.getPreference('journal-entries')).toEqual(new Map([['book:a', 'Half a thought']]))
  expect(document.activeElement).toBe(screen.getByRole('textbox'))
  // The other way round: the text of the other tab wins, and can be edited on.
  await storage.setPreference('journal-entries', new Map([['book:a', 'Changed again']]))
  fireEvent.change(screen.getByRole('textbox'), {target:{value:'Mine'}})
  fireEvent.click(screen.getByText('Save'))
  fireEvent.click(await screen.findByText('Use the other one'))
  expect(await text()).toBe('Changed again')
  expect(screen.queryByRole('alert')).toBeNull()
  back.unmount()
  render(reflection(storage))
  expect(screen.queryByRole('textbox')).toBeNull()
})

it('names the session each reflection in the archive was written about', async () => {
  const storage = await account()
  const {generation} = await storage.updateReadingRecording({enabled:true})
  const session = {bookId:'a',utcOffsetMinutes:0,seconds:60}
  await storage.saveReadingSession({...session,id:'here',title:'Read here',startedAt:Date.UTC(2026,1,1,12)}, generation)
  await storage.setPreference('journal-entries', new Map([['session:here','One'],['session:phone','Two'],['session:gone','Three']]))
  render(<YearReview books={[]} lang="en" t={s=>s} storage={storage}
    sessions={[{...session,id:'phone',title:'Read on the phone',startedAt:Date.UTC(2026,1,2,12)}]} />)
  await screen.findByText('All reflections · 3')
  expect([...document.querySelectorAll('.journal-entry summary')].map(s => s.textContent!.replace(/\s/g, ' '))).toEqual([
    'Reading journal · Read here · Feb 1, 2026, 12:00 PM “One”',
    'Reading journal · Read on the phone · Feb 2, 2026, 12:00 PM “Two”',
    'Reading journal · Session not found “Three”',
  ])
})

it('shows the ten most read books until the reader asks for all of them', async () => {
  const storage = await account()
  const {generation} = await storage.updateReadingRecording({enabled:true})
  for (let i = 0; i < 40; i++) {
    await storage.saveReadingSession({id:'s' + i,bookId:'b' + i,title:'Book ' + i,startedAt:Date.now() - 3_600_000,utcOffsetMinutes:0,seconds:60 + i}, generation)
  }
  render(<ReadingStatisticsPanel storage={storage} t={s=>s} />)
  const section = (await screen.findByText('Time by book')).closest('details')!
  expect(section.querySelectorAll('dt')).toHaveLength(10)
  expect(section.querySelector('dt')!.textContent).toBe('Book 39')
  fireEvent.click(screen.getByRole('button', {name:'Show all 40'}))
  expect(section.querySelectorAll('dt')).toHaveLength(40)
})
