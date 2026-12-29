import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react'
import { afterEach, expect, it, vi } from 'vitest'
import type { Replica } from '../data'
import { PauseSync } from './PauseSync'
import { pauseDecision, writePause } from './pauseSharing'
const local={locator:'{"href":"chapter"}',note:'A question',passage:'Quote'}
const storage=() => ({getBookmark:vi.fn(async()=>undefined),setBookmark:vi.fn(async()=>{})}) as unknown as Replica
afterEach(cleanup)
it('never contacts the server until sharing is explicitly enabled', async()=>{
 const request=vi.fn(async()=>Response.json({revision:0,bookmark:null}))
 render(<PauseSync storage={storage()} bookId="edition" local={local} request={request} apply={vi.fn()} t={key=>key} />)
 await waitFor(()=>expect((screen.getByRole('checkbox') as HTMLInputElement).disabled).toBe(false))
 expect(request).not.toHaveBeenCalled()
})
it('requires a choice for competing notes and leaves the local note intact', async()=>{
 const remote={...local,note:'Other device'}
 const request=vi.fn(async()=>Response.json({revision:2,bookmark:remote})),apply=vi.fn()
 render(<PauseSync storage={storage()} bookId="edition" local={local} request={request} apply={apply} t={key=>key} />)
 await waitFor(()=>expect((screen.getByRole('checkbox') as HTMLInputElement).disabled).toBe(false))
 fireEvent.click(screen.getByRole('checkbox'))
 await screen.findByText('Pause notes differ. Choose which version to use.')
 expect(apply).not.toHaveBeenCalled()
 expect(request).toHaveBeenCalledTimes(1)
 expect(screen.getByText('Other device')).toBeTruthy()
})
it('tells two pauses without a note apart by their place and passage', async()=>{
 const at=(totalProgression:number,passage:string)=>({locator:JSON.stringify({href:'chapter',locations:{totalProgression}}),note:'',passage})
 const request=vi.fn(async()=>Response.json({revision:2,bookmark:at(.42,'It was a cold day')}))
 render(<PauseSync storage={storage()} bookId="edition" local={at(.1,'')} request={request} apply={vi.fn()} t={key=>key} />)
 await waitFor(()=>expect((screen.getByRole('checkbox') as HTMLInputElement).disabled).toBe(false))
 fireEvent.click(screen.getByRole('checkbox'))
 await screen.findByText('Pause notes differ. Choose which version to use.')
 expect(screen.getAllByText('No pause note')).toHaveLength(2)
 expect(screen.getByText('Book position · 10%')).toBeTruthy()
 expect(screen.getByText('Book position · 42%')).toBeTruthy()
 expect(screen.getByText('It was a cold day')).toBeTruthy()
})
it('reconciles independent edits against a common baseline and preserves deletion conflicts',()=>{
 expect(pauseDecision(null,local,null)).toBe('upload')
 expect(pauseDecision(null,null,local)).toBe('download')
 expect(pauseDecision(local,{...local,note:'changed'},null)).toBe('conflict')
 expect(pauseDecision(local,null,local)).toBe('upload')
 expect(pauseDecision(local,local,null)).toBe('download')
})
it('uses CAS and exposes conflicts without retrying an overwrite',async()=>{
 const request=vi.fn(async(_path: string, _init?: RequestInit)=>Response.json({detail:'pause_conflict',current:{revision:2,bookmark:null}},{status:409}))
 const result=await writePause(request,'edition',local,1)
 expect(JSON.parse(String(request.mock.calls[0]?.[1]?.body))).toEqual({bookmark:local,expected_revision:1})
 expect(result).toEqual({conflict:true,state:{revision:2,bookmark:null}})
 expect(request).toHaveBeenCalledTimes(1)
})
it('cannot reenable sharing when consent is revoked during a delayed conflict resolution',async()=>{
 let finish!:(response:Response)=>void
 const pending=new Promise<Response>(resolve=>{finish=resolve})
 const request=vi.fn(async(_path:string,init?:RequestInit)=>init?.method==='PUT'?pending:Response.json({revision:2,bookmark:{...local,note:'Remote'}}))
 const store=storage()
 render(<PauseSync storage={store} bookId="edition" local={local} request={request} apply={vi.fn()} t={key=>key} />)
 await waitFor(()=>expect((screen.getByRole('checkbox') as HTMLInputElement).disabled).toBe(false))
 fireEvent.click(screen.getByRole('checkbox'))
 await screen.findByText('Pause notes differ. Choose which version to use.')
 fireEvent.click(screen.getByRole('button',{name:'Keep local pause'}))
 await waitFor(()=>expect(request).toHaveBeenCalledTimes(2))
 fireEvent.click(screen.getByRole('checkbox'))
 finish(Response.json({revision:3,bookmark:local}))
 await waitFor(()=>expect((screen.getByRole('checkbox') as HTMLInputElement).checked).toBe(false))
 expect((store.setBookmark as ReturnType<typeof vi.fn>).mock.calls.at(-1)?.[1].enabled).toBe(false)
})
it('does not advance the baseline when applying the server note locally fails',async()=>{
 const store=storage(),request=vi.fn(async()=>Response.json({revision:2,bookmark:{...local,note:'Remote'}}))
 render(<PauseSync storage={store} bookId="edition" local={local} request={request} apply={vi.fn(async()=>{throw new Error('disk full')})} t={key=>key} />)
 await waitFor(()=>expect((screen.getByRole('checkbox') as HTMLInputElement).disabled).toBe(false))
 fireEvent.click(screen.getByRole('checkbox'))
 await screen.findByText('Pause notes differ. Choose which version to use.')
 fireEvent.click(screen.getByRole('button',{name:'Use server pause'}))
 await screen.findByText('Could not sync pause note. Your local note is safe.')
 expect((store.setBookmark as ReturnType<typeof vi.fn>).mock.calls.at(-1)?.[1].baseline).toBeNull()
})
it('can disable existing consent without network access',async()=>{
 const store = storage()
 vi.mocked(store.getBookmark).mockResolvedValue({enabled:true, revision:3, baseline:local})
 render(<PauseSync storage={store} bookId="edition" local={local} apply={vi.fn()} t={key=>key} />)
 await waitFor(()=>expect((screen.getByRole('checkbox') as HTMLInputElement).checked).toBe(true))
 fireEvent.click(screen.getByRole('checkbox'))
 expect(store.setBookmark).toHaveBeenCalledWith('pause-sync:edition', {enabled:false,revision:3,baseline:local})
})
