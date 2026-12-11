// @vitest-environment node
import 'fake-indexeddb/auto'
import { afterEach, expect, it, vi } from 'vitest'
import { openReplica, type Highlight, type Replica, type SyncTransport } from './index'
import { progressAcknowledgements, pushPlan } from './replay'
import type { Queued } from './wire'
const base: Highlight={id:'one',document:{content_hash:'edition'},locator:'{}',text:'Quote',book_title:'Book',colour:'YELLOW',comment:'note',created_at:1,updated_at:1}
const open:Replica[]=[]
async function replica(transport?:SyncTransport,namespace=crypto.randomUUID()){
 const store=await openReplica(namespace,transport);open.push(store);return store
}
afterEach(()=>{open.splice(0).forEach(item=>item.close());vi.restoreAllMocks()})
const empty=(path:string)=>Response.json(path.startsWith('/sync/v1/highlights?')?{items:[],next_cursor:'0',has_more:false}:{items:[]})
it('batches 205 independent highlight edits into three requests and accepts reordered acknowledgements',async()=>{
 let pushes=0
 const store=await replica(async(path,init)=>{
  if(path==='/sync/v1/highlights'&&init?.method==='POST'){
   pushes++;const {items}=JSON.parse(String(init.body));return Response.json({results:items.toReversed().map((item:Highlight)=>({item}))})
  }
  return empty(path)
 })
 for(let i=0;i<205;i++)await store.putHighlight({...base,id:''+i})
 await store.sync()
 expect(pushes).toBe(3)
 expect((await store.snapshot()).pending).toBe(0)
})
it('does not drop any queued edits after an incomplete batch acknowledgement',async()=>{
 const store=await replica(async(path,init)=>{
  if(path==='/sync/v1/highlights'&&init?.method==='POST'){
   const {items}=JSON.parse(String(init.body));return Response.json({results:[{item:items[0]}]})
  }
  return empty(path)
 })
 await store.putHighlight(base);await store.putHighlight({...base,id:'two'})
 await expect(store.sync()).rejects.toThrow('Incomplete highlight acknowledgement')
 expect((await store.snapshot()).pending).toBe(2)
})
it('does not reread unchanged notebook stores after a locator change, including across tabs',async()=>{
 const namespace=crypto.randomUUID(),store=await replica(undefined,namespace),other=await replica(undefined,namespace)
 await store.putHighlight(base);await store.snapshot()
 const getAll=vi.spyOn(IDBObjectStore.prototype,'getAll')
 await other.putProgress({document:base.document,locator:'next',percent:.3,client_updated_at:'2026-12-11T00:00:00Z'})
 const state=await store.snapshot()
 expect(state.progress[0].locator).toBe('next')
 expect(getAll.mock.instances.filter(instance=>(instance as IDBObjectStore).name==='localHighlights')).toHaveLength(0)
 await other.putHighlight({...base,comment:'edited'})
 expect((await store.snapshot()).highlights[0].comment).toBe('edited')
 expect(getAll.mock.instances.filter(instance=>(instance as IDBObjectStore).name==='localHighlights')).toHaveLength(1)
})
it('keeps bounded batch sizes and checks each progress identity before any acknowledgement',()=>{
 const progress:Queued={kind:'progress',key:'progress:edition',id:'change',timestamp:'now',value:{document:base.document,locator:'{}',percent:.3,client_updated_at:'2026-12-11T00:00:00Z'}}
 expect(pushPlan([progress],1).reading).toHaveLength(1)
 expect(()=>progressAcknowledgements([progress],{results:[]})).toThrow('Incomplete')
 expect(()=>progressAcknowledgements([progress],{results:[{document:{content_hash:'other'},status:'accepted',server_client_updated_at:'2026-12-11T00:00:00Z'}]})).toThrow('Unexpected')
})
it('uses a durable delta cursor only after rows commit, and repairs after any push',async()=>{
 const requested:string[]=[]
 let cursor=1
 const store=await replica(async(path,init)=>{
  requested.push(path)
  if(path.startsWith('/sync/v1/progress?'))return Response.json({items:[],next_cursor:'v1:'+cursor++})
  if(path==='/sync/v1/progress'&&init?.method==='POST'){
   const {items}=JSON.parse(String(init.body));return Response.json({results:items.map((item:{document:object;client_updated_at:string})=>({document:item.document,status:'stale',server_client_updated_at:item.client_updated_at}))})
  }
  return empty(path)
 })
 await store.sync();await store.sync()
 expect(requested.filter(path=>path.startsWith('/sync/v1/progress?'))).toEqual([
  '/sync/v1/progress?since=1970-01-01T00:00:00.000Z&cursor=start',
  '/sync/v1/progress?since=1970-01-01T00:00:00.000Z&cursor=v1%3A1',
 ])
 await store.putProgress({document:base.document,locator:'{}',percent:.3,client_updated_at:'2026-12-11T00:00:00Z'})
 await store.sync()
 expect(requested.filter(path=>path.startsWith('/sync/v1/progress?')).at(-1)).toContain('cursor=start')
})
