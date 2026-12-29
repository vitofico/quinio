import 'fake-indexeddb/auto'
import {act, cleanup, renderHook, waitFor} from '@testing-library/react'
import {afterEach, expect, it, vi} from 'vitest'
import {openReplica, type Replica, type ShelfBook} from '../data'
import {empty} from '../useReplica'
import {enableRatingSync, rateBook, readRatings} from './ratings'
import {tasteProfile, useTaste} from './useTaste'

const stores: Replica[] = []
async function open() {
  const store = await openReplica(crypto.randomUUID())
  stores.push(store)
  return store
}
afterEach(() => {
  cleanup()
  for (const store of stores.splice(0)) store.close()
  vi.restoreAllMocks()
})
const book: ShelfBook = {key:'edition',title:'Title',author:'A',subjects:['Science'],hasDownload:true,localOnly:false,synced:true}
const snapshot = {...empty, books:[book]}

it('keeps offline choices and excludes rated or unavailable books from recommendations', async () => {
  const store = await open()
  const next = {...book, key:'next', title:'Next'}
  const shelf = {...empty, books:[book,next,{...next,key:'remote',hasDownload:false}]}
  const api = vi.fn()
  const {result} = renderHook(() => useTaste(store,shelf,api))
  await waitFor(() => expect(result.current.ready).toBe(true))
  await act(() => result.current.rate('edition',4))
  expect(result.current.suggestions).toEqual(['next'])
  await act(() => result.current.rate('next',2))
  expect(result.current.suggestions).toEqual([])
  await act(() => result.current.rate('next',null))
  expect(result.current.suggestions).toEqual(['next'])
  expect(api).not.toHaveBeenCalled()
})

it('does not expose local votes or apply a late sync after changing accounts', async () => {
  const previous = await open(), next = await open()
  await rateBook(previous,'edition',5,10)
  await enableRatingSync(previous, true)
  vi.spyOn(previous,'snapshot').mockResolvedValue(snapshot)
  let reply!: (value: Response) => void
  const api = vi.fn(() => new Promise<Response>(resolve => {reply = resolve}))
  const {result,rerender} = renderHook(store => useTaste(store,snapshot,api), {initialProps:previous})
  await waitFor(() => expect(api).toHaveBeenCalledOnce())
  const staleRate = result.current.rate
  rerender(next)
  expect(result.current.ratings.size).toBe(0)
  await act(async () => {
    await staleRate('edition',1)
    reply(Response.json({ratings:[{book_key:'edition',stars:2,updated_at:15}]}))
  })
  await waitFor(() => expect(result.current.ready).toBe(true))
  expect(result.current.ratings.size).toBe(0)
  expect(result.current.enabled).toBe(false)
  expect((await readRatings(previous)).rows[0].stars).toBe(5)
  expect((await readRatings(next)).rows).toEqual([])
})

it('updates on recording and deletion without duplicating synced history', async () => {
  const store = await open()
  const {generation} = await store.updateReadingRecording({enabled:true})
  const session = {bookId:'edition',title:'Title',seconds:1200,startedAt:86400000,utcOffsetMinutes:0,id:'1'}
  const shared = [session]
  const {result} = renderHook(() => useTaste(store,snapshot,undefined,shared))
  await act(() => store.saveReadingSession(session,generation))
  await waitFor(() => expect(result.current.ready).toBe(true))
  expect(result.current.estimates.get(book.key)?.engagement).toBeNull()
  await act(() => store.saveReadingSession({...session,id:'2',startedAt:2*86400000,difficulty:'light'},generation))
  await waitFor(() => expect(result.current.estimates.get(book.key)?.engagement).not.toBeNull())
  expect(result.current.estimates.get(book.key)?.difficulty).toBe('light')
  await act(() => store.removeReadingSessions(['2']))
  await waitFor(() => expect(result.current.estimates.get(book.key)?.engagement).toBeNull())
  expect(tasteProfile(snapshot,[],new Map()).estimates.get(book.key)?.difficulty).toBe('advanced')
})

it('leaves the ratings and estimates as they are while nothing changes, and polls only with sync on', async () => {
  const polls: (() => void)[] = [], every = window.setInterval
  vi.spyOn(window,'setInterval').mockImplementation(((run: () => void, ms?: number) =>
    ms === 60_000 ? polls.push(run) : every(run, ms)) as typeof window.setInterval)
  const store = await open()
  await rateBook(store,'edition',4,10)
  vi.spyOn(store,'snapshot').mockResolvedValue(snapshot)
  const api = vi.fn(async () => Response.json({ratings:[{book_key:'edition',stars:4,updated_at:10}]}))
  const {result} = renderHook(() => useTaste(store,snapshot,api))
  await waitFor(() => expect(result.current.estimates.size).toBe(1))
  expect(polls).toHaveLength(0)

  await act(() => result.current.setEnabled(true))
  await waitFor(async () => expect((await readRatings(store)).pending).toEqual([]))
  await waitFor(() => expect(result.current.busy).toBe(false))
  const {ratings, estimates} = result.current, busy: boolean[] = []
  for (let minute = 1; minute <= 5; minute++) {
    const answered = api.mock.results.length
    await act(async () => polls.at(-1)!())
    await waitFor(() => expect(api).toHaveBeenCalledTimes(answered + 1))
    busy.push(result.current.busy)
    await act(() => new Promise(resolve => setTimeout(resolve, 20)))
  }
  expect(result.current.ratings).toBe(ratings)
  expect(result.current.estimates).toBe(estimates)
  expect(busy).not.toContain(true)
})
