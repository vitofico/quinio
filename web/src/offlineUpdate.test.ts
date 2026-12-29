// @vitest-environment node
import { readFileSync } from 'node:fs'
import { runInNewContext } from 'node:vm'
import { expect, it, vi } from 'vitest'
it('installs an update without replacing open editors and retains one prior public build',async()=>{
 const events=new Map<string,(event:{waitUntil:(work:Promise<void>)=>void})=>void>()
 const skipWaiting=vi.fn(),navigate=vi.fn(),remove=vi.fn(async()=>true)
 const cache={put:vi.fn(async()=>{}),match:vi.fn(async()=>undefined)}
 const self={registration:{scope:'http://localhost/quire/'},location:{origin:'http://localhost'},
  addEventListener:(name:string,handler:never)=>events.set(name,handler),skipWaiting,
  clients:{claim:vi.fn(async()=>{}),matchAll:vi.fn(async()=>[{navigate}])}}
 const code=readFileSync(new URL('../scripts/service-worker.js',import.meta.url),'utf8')
  .replace('__BUILD_HASH__','new').replace('__PUBLIC_PATHS__','["/quire/index.html"]')
 runInNewContext(code,{self,URL,Request:class extends Request {constructor(path:string,init?:RequestInit){super(new URL(path,'http://localhost'),init)}},Response,caches:{open:async()=>cache,keys:async()=>['quire-public-shell-oldest','quire-public-shell-previous','quire-public-shell-new'],delete:remove},
  fetch:async()=>new Response('shell',{headers:{'X-Quire-Public-Asset':'1'}})})
 let work!:Promise<void>
 events.get('install')!({waitUntil:value=>{work=value}});await work
 expect(skipWaiting).not.toHaveBeenCalled()
 events.get('activate')!({waitUntil:value=>{work=value}});await work
 expect(navigate).not.toHaveBeenCalled()
 expect(remove.mock.calls).toEqual([['quire-public-shell-oldest']])
})

type Handler=(event:{waitUntil:(work:Promise<unknown>)=>void;respondWith:(answer:Promise<Response>)=>void;request:unknown})=>void
/** The worker of build "new" over these stored caches. */
function worker(paths:string[],stored:Record<string,Record<string,Response>>,fetch:(request:Request)=>Promise<Response>){
 const events=new Map<string,Handler>()
 const code=readFileSync(new URL('../scripts/service-worker.js',import.meta.url),'utf8')
  .replace('__BUILD_HASH__','new').replace('__PUBLIC_PATHS__',JSON.stringify(paths))
 const open=async(name:string)=>{
  const files=stored[name]??={}
  return {match:async(path:string)=>files[path]?.clone(),put:async(path:string,response:Response)=>{files[path]=response}}
 }
 runInNewContext(code,{self:{registration:{scope:'http://localhost/quire/'},location:{origin:'http://localhost'},
   addEventListener:(name:string,handler:Handler)=>events.set(name,handler)},
  URL,Response,setTimeout,fetch,caches:{open,keys:async()=>Object.keys(stored)},
  Request:class extends Request {constructor(path:string,init?:RequestInit){super(new URL(path,'http://localhost'),init)}}})
 return events
}
const asset=(text:string,mark='1')=>new Response(text,{headers:{'X-Quire-Public-Asset':mark}})

it('downloads only the files an update changed',async()=>{
 const font='/quire/assets/Lora-C1B0tkav.ttf',foreign='/quire/assets/Home-PCphsSEN.js',index='/quire/index.html'
 const stored={'quire-public-shell-old':{[font]:asset('font'),[foreign]:asset('not ours','0'),[index]:asset('old shell')},
  'someone-else':{[foreign]:asset('not ours')}} as Record<string,Record<string,Response>>
 const fetched:string[]=[]
 const events=worker([font,foreign,index],stored,async request=>{
  fetched.push(new URL(request.url).pathname);return asset('new')})
 let work!:Promise<unknown>
 events.get('install')!({waitUntil:(value:Promise<unknown>)=>{work=value}} as never);await work
 expect(fetched.sort()).toEqual([foreign,index].sort())
 const files=stored['quire-public-shell-new']
 expect(await files[font].text()).toBe('font')
 expect(files[font].headers.get('X-Quire-Public-Asset')).toBe('1')
 expect(await files[foreign].text()).toBe('new')
 expect(await files[index].text()).toBe('new')
})

it('opens the cached shell when the network stalls, and waits when there is none',async()=>{
 vi.useFakeTimers()
 try{
  for(const shell of [true,false]){
   let answer!:(response:Response)=>void
   const events=worker(['/quire/index.html'],{'quire-public-shell-new':shell?{'/quire/index.html':asset('shell')}:{}},
    ()=>new Promise(resolve=>{answer=resolve}))
   let response:Response|undefined
   events.get('fetch')!({request:{method:'GET',mode:'navigate',url:'http://localhost/quire/',headers:new Headers()},
    respondWith:(value:Promise<Response>)=>{void value.then(found=>{response=found})}} as never)
   await vi.advanceTimersByTimeAsync(3900)
   expect(response).toBeUndefined()
   await vi.advanceTimersByTimeAsync(200)
   if(!shell){
    expect(response).toBeUndefined()
    answer(new Response('from the network',{status:503}))
    await vi.advanceTimersByTimeAsync(0)
   }
   expect(await response!.text()).toBe(shell?'shell':'from the network')
  }
 }finally{vi.useRealTimers()}
})

it('names the build that is running, also after the server has a newer one',async()=>{
 const path='/quire/version.json'
 for(const kept of [true,false]){
  const events=worker([path],{'quire-public-shell-new':kept?{[path]:asset('running')}:{}},async()=>asset('released'))
  let answer:Promise<Response>|undefined
  events.get('fetch')!({request:{method:'GET',mode:'cors',url:'http://localhost'+path,headers:new Headers()},
   respondWith:(value:Promise<Response>)=>{answer=value}} as never)
  expect(await (await answer!).text()).toBe(kept?'running':'released')
 }
})
