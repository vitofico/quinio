// @vitest-environment node
import 'fake-indexeddb/auto'
import {afterEach, expect, it, vi} from 'vitest'
import {openReplica, type Replica} from '../data'
import {enableRatingSync, mergeRatings, rateBook, readRatings, syncRatings, type Rating} from './ratings'

const stores: Replica[] = []
async function open(name = crypto.randomUUID()) {
  const store = await openReplica(name)
  stores.push(store)
  return store
}
afterEach(() => {
  for (const store of stores.splice(0)) store.close()
})
const signal = new AbortController().signal
const row = {book_key:'edition', stars:3, updated_at:100}

function shelf(store: Replica, keys: string[]) {
  const books = keys.map(key => ({key, title:key, hasDownload:true, synced:true, localOnly:false, editionConflict:false}))
  vi.spyOn(store,'snapshot').mockImplementation(async () =>
    ({books, progress:[], highlights:[], pending:0, readyToSync:false}))
  return books
}

it('persists offline ratings per replica, with local edits atomic even at the same timestamp', async () => {
  const name = crypto.randomUUID()
  const a = await open(name), b = await open(name), guest = await open()
  const request = vi.fn()
  await Promise.all([rateBook(a,'edition',5,100),rateBook(b,'other',1,100)])
  await rateBook(b,'edition',null,100)
  expect((await syncRatings(a, request, signal)).rows).toContainEqual({...row, stars:null, updated_at:101})
  expect((await readRatings(a)).rows).toHaveLength(2)
  expect((await readRatings(guest)).rows).toEqual([])
  expect(request).not.toHaveBeenCalled()
  await expect(rateBook(a, ' ', 5)).rejects.toThrow()
  await expect(rateBook(a, 'x'.repeat(257), 2)).rejects.toThrow()
  await expect(rateBook(a, 'edition', 1.1)).rejects.toThrow()
})

it('resolves synchronized ties deterministically including deletions', () => {
  const initial = {enabled:true, rows:[row], pending:['edition']}
  const higher = {...row, stars:5}, clear = {...row, stars:null}
  expect(mergeRatings(initial,[higher,row]).rows).toEqual([higher])
  expect(mergeRatings(initial,[clear,higher,row]).rows).toEqual([clear])
  expect(mergeRatings(initial,[clear,{...row, updated_at:101}]).rows[0].stars).toBe(3)
  expect(mergeRatings(initial,[{...clear,updated_at:99}]).pending).toEqual(['edition'])
})

it('uploads only explicit manual ratings in bounded batches and uses an empty batch to pull', async () => {
  const store = await open()
  shelf(store, ['edition', ...Array.from({length:101},(_,i) => String(i))])
  for (let i=0; i<101; i++) await rateBook(store,String(i),5,100)
  await enableRatingSync(store,true)
  const sizes: number[] = [], remote: Rating[] = []
  const request = async (path: string, init?:RequestInit) => {
    expect(path).toBe('/library/v1/book-ratings')
    expect(init?.method).toBe('POST')
    const body = JSON.parse(String(init?.body))
    expect(Object.keys(body)).toEqual(['ratings'])
    for (const item of body.ratings) expect(Object.keys(item).sort()).toEqual(['book_key','stars','updated_at'])
    sizes.push(body.ratings.length)
    remote.push(...body.ratings)
    return Response.json({ratings:remote})
  }
  expect((await syncRatings(store, request, signal)).pending).toEqual([])
  remote.push(row)
  expect((await syncRatings(store, request, signal)).rows).toContainEqual(row)
  expect(sizes).toEqual([100,1,0])
})

it('keeps new edits and rejected pushes pending and ignores late replies after opting out', async () => {
  const store = await open()
  await enableRatingSync(store,true)
  shelf(store,['edition'])
  await rateBook(store,'edition',3,100)
  await expect(syncRatings(store, async () => Response.json({ratings:[]}), signal)).rejects.toThrow()
  expect((await readRatings(store)).pending).toEqual(['edition'])
  const edited = await syncRatings(store, async () => {
    await rateBook(store,'edition',4,101)
    return Response.json({ratings:[row]})
  },signal)
  expect(edited.pending).toEqual(['edition'])
  expect(edited.rows[0].stars).toBe(4)
  const off = await syncRatings(store, async () => {
    await enableRatingSync(store,false)
    return Response.json({ratings:[{...row,updated_at:103}]})
  },signal)
  expect(off.enabled).toBe(false)
  expect(off.rows).toEqual(edited.rows)
})

it('never pushes or merges a private, conflicting or unadmitted edition and rechecks after the request', async () => {
  const store = await open()
  const books = shelf(store, ['private','conflict','waiting','changed','allowed'])
  books[0].localOnly = true
  books[1].editionConflict = true
  books[2].synced = false
  for (const book of books) await rateBook(store, book.key, 3, 10)
  await enableRatingSync(store,true)
  const pushes: string[][] = []
  const api = async (_:string, init?:RequestInit) => {
    const body: {ratings:Rating[]} = JSON.parse(String(init?.body))
    pushes.push(body.ratings.map(item => item.book_key))
    books[3].localOnly = true
    return Response.json({ratings:books.map(book => ({book_key:book.key,stars:5,updated_at:20}))})
  }
  const first = await syncRatings(store,api,signal)
  expect(pushes).toEqual([['changed','allowed']])
  expect(first.rows.map(item => item.stars)).toEqual([3,3,3,3,5])
  expect(first.pending).toEqual(['private','conflict','waiting','changed'])
  books[2].synced = true
  const next = await syncRatings(store,api,signal)
  expect(pushes[1]).toEqual(['waiting'])
  expect(next.pending).toEqual(['private','conflict','changed'])
})

it('syncs a pending clear after removal only for an acknowledged rating', async () => {
  const store = await open()
  const books = shelf(store,['edition'])
  await enableRatingSync(store,true)
  await syncRatings(store,async () => Response.json({ratings:[row]}),signal)
  await rateBook(store,'edition',null,101)
  await rateBook(store,'private',null,101)
  books.length = 0
  const cleared = await syncRatings(store,async (_,init) => {
    const body = JSON.parse(String(init?.body))
    expect(body.ratings).toEqual([{...row,stars:null,updated_at:101}])
    return Response.json(body)
  },signal)
  expect(cleared.pending).toEqual(['private'])
})
