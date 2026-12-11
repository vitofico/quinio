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
