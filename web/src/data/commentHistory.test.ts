// @vitest-environment node
import 'fake-indexeddb/auto'
import { afterEach, expect, it, vi } from 'vitest'
import { openReplica, type Highlight, type Replica, type SyncTransport } from './index'
const base: Highlight = {id:'id',document:{content_hash:'edition'},locator:'{}',text:'Quote',book_title:'Book',colour:'YELLOW',comment:'original',created_at:1,updated_at:1}
const open: Replica[] = []
async function replica(transport?: SyncTransport) {
  const value = await openReplica(crypto.randomUUID(), transport)
  open.push(value); return value
}
afterEach(() => { open.splice(0).forEach(item => item.close()); vi.useRealTimers() })
it('retains edited comments locally, bounds history and clears it on a tombstone', async () => {
  const store = await replica()
  await store.putHighlight(base)
  for (let i=0; i<8; i++) await store.putHighlight({...base,comment:'version '+i,updated_at:i+2})
  const history = await store.commentHistory(base.id)
  expect(history).toHaveLength(5)
  expect(history[0].comment).toBe('version 6')
  const other = await replica()
  expect(await other.commentHistory(base.id)).toEqual([])
  await store.putHighlight({...base,deleted_at:20,updated_at:20})
  expect(await store.commentHistory(base.id)).toEqual([])
})
it('retains the comment rejected by a server acknowledgement', async () => {
  const winner = {...base,comment:'other device',updated_at:10}
  const store = await replica(async (path, init) => {
    if (path === '/sync/v1/highlights' && init?.method === 'POST') return Response.json({results:[{item:winner}]})
    if (path.startsWith('/sync/v1/highlights?')) return Response.json({items:[winner],next_cursor:'1',has_more:false})
    return Response.json({items:[]})
  })
  await store.putHighlight({...base,comment:'offline thought'})
  await store.sync()
  expect((await store.snapshot()).highlights[0].comment).toBe('other device')
  expect((await store.commentHistory(base.id)).map(row=>row.comment)).toContain('offline thought')
})
it('expires history after thirty days and supports immediate erasure', async () => {
  vi.useFakeTimers({toFake:['Date']})
  const store = await replica()
  await store.putHighlight(base)
  await store.putHighlight({...base,comment:'changed',updated_at:2})
  expect(await store.commentHistory(base.id)).toHaveLength(1)
  vi.setSystemTime(Date.now()+31*24*60*60*1000)
  expect(await store.commentHistory(base.id)).toEqual([])
  await store.putHighlight({...base,comment:'another',updated_at:3})
  await store.clearCommentHistory(base.id)
  expect(await store.commentHistory(base.id)).toEqual([])
})
it('removes all book-owned local position and undo state when removing the book', async () => {
  const store = await replica()
  await store.putBook({key:'edition',title:'Book'},new Blob(['epub']))
  const keys=['edition','positions:edition','relinks:edition','pause-sync:edition']
  for(const key of keys) await store.setBookmark(key,{private:'note'})
  await store.removeDownload('edition')
  for(const key of keys) expect(await store.getBookmark(key)).toEqual({private:'note'})
  await store.removeBook('edition')
  for(const key of keys) expect(await store.getBookmark(key)).toBeUndefined()
})

it('does not resurrect a cleared history during expiry cleanup', async () => {
  vi.useFakeTimers({toFake:['Date']})
  const store = await replica()
  await store.putHighlight(base)
  await store.putHighlight({...base,comment:'recent',updated_at:2})
  vi.setSystemTime(Date.now()+29*86400000)
  await store.putHighlight({...base,comment:'current',updated_at:3})
  vi.setSystemTime(Date.now()+2*86400000)
  await Promise.all([store.commentHistory(base.id),store.clearCommentHistory(base.id)])
  expect(await store.commentHistory(base.id)).toEqual([])
})
