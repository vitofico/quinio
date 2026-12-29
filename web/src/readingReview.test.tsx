import {cleanup, fireEvent, render, screen, waitFor} from '@testing-library/react'
import {afterEach, expect, it, vi} from 'vitest'
import type {Epub} from './books/epub'
import type {Progress} from './data'
import {checkChapter} from './ReadingLists'
import {estimateMinutes} from './reader/ReadingBreak'
import {ReadingHistoryRemoval} from './discovery/ReadingHistoryRemoval'
import {MultiCatalogSearch, type SearchCatalog} from './books/MultiCatalogSearch'
import {ask} from './ask'

vi.mock('./ask', () => ({ask: vi.fn()}))
afterEach(cleanup)

it('keeps pages independently retriable and cuts off circular next links', async () => {
  const page = (n: string, next: string | null) => ({url:n, next, publications: [{title:n, authors:[], epubHref:n}]})
  const client = (name:string) => ({
    feed: vi.fn().mockResolvedValueOnce({search:'terms'}).mockRejectedValueOnce(Error('busy'))
      .mockResolvedValue({...page(name+'2', name+'1'), publications:[...page(name+'1', null).publications, ...page(name+'2', null).publications]}),
    search: vi.fn().mockResolvedValue(page(name+'1',name+'2')),
  })
  const a = client('A'), b = client('B')
  const sources = [{id:'a', name:'A', client:a}, {id:'b', name:'B', client:b}] as unknown as SearchCatalog[]
  render(<MultiCatalogSearch sources={sources} t={x=>x} onAcquire={vi.fn()} onRead={vi.fn()} />)
  fireEvent.click(screen.getAllByText('Search selected catalogs')[0])
  for (const box of screen.getAllByRole('checkbox')) fireEvent.click(box)
  fireEvent.change(screen.getByRole('searchbox'), {target:{value:'book'}})
  fireEvent.click(screen.getByRole('button', {name:'Search selected catalogs'}))
  fireEvent.click((await screen.findAllByText('Load more'))[0])
  fireEvent.click(await screen.findByText('Retry this source'))
  await screen.findByText('A2')
  expect(screen.getAllByText('A1')).toHaveLength(1)
  expect(screen.getAllByText('Load more')).toHaveLength(1)
  expect(b.feed).toHaveBeenCalledTimes(1)
})

it('keeps exceptions on every page of the original date range and confirms the exact count', async () => {
  const remove = vi.fn(async () => {})
  const sessions = Array.from({length:205}, (_, i) => ({
    id:String(i+1), bookId:'book', title:'Title', startedAt: Date.now(), utcOffsetMinutes:0, seconds:31,
  }))
  render(<ReadingHistoryRemoval t={x=>x} account sessions={sessions} remove={remove} />)
  fireEvent.click(screen.getByText('Delete selected reading history'))
  fireEvent.click(screen.getByText('Select matching sessions'))
  fireEvent.click(screen.getByText('Next'))
  fireEvent.click(screen.getAllByRole('checkbox')[0])
  fireEvent.click(screen.getByText('Next'))
  fireEvent.click(screen.getAllByRole('checkbox')[4])
  vi.mocked(ask).mockResolvedValueOnce(false).mockResolvedValueOnce(true)
  fireEvent.click(screen.getByText('Delete selected sessions'))
  expect(remove).not.toHaveBeenCalled()
  expect(vi.mocked(ask).mock.calls[0][0]).toContain('203')
  fireEvent.click(screen.getByText('Delete selected sessions'))
  await waitFor(() => expect(remove).toHaveBeenCalledWith(sessions.map(s=>s.id).filter(id=>id!=='101' && id!=='205')))
})

it('lists a session by its length and start as people read them', () => {
  render(<ReadingHistoryRemoval t={x=>x} account={false} remove={vi.fn()} sessions={[
    {id:'1', bookId:'book', title:'Title', startedAt: Date.UTC(2026, 2, 5, 20, 7, 9), utcOffsetMinutes:60, seconds:3725.4}]} />)
  const row = document.querySelector('li')!.textContent!.replace(/\s/g, ' ')
  expect(row).toBe('Title · Mar 5, 2026, 9:07 PM · 1 hr 2 min')
})

it('never changes progress during the offline resource check', () => {
  const epub = {identity:{content_hash:'a'}, spine:[{href:'a.xhtml'}], mediaType:()=> 'application/xhtml+xml',
    bytes:()=>new Uint8Array([0]), text:()=>'<html><body>OK</body></html>'} as unknown as Epub
  const p = Object.freeze({locator:'{"href":"a.xhtml"}', document:{content_hash:'a'}}) as Progress
  expect(checkChapter(epub,p)).toBeUndefined()
  expect(checkChapter(epub, {...p,locator:'unknown'})).toBe('Check saved position')
  expect(checkChapter({...epub, text:()=>'<html>'},p)).toBe('Unreadable chapter')
})

it('withholds time estimates for sparse samples, image-only pages and weak holdout coverage', () => {
  const rows = Array.from({length:15}, (_,i) => ({id:String(i),bookId:'a',title:'a',seconds:60,words:100,startedAt:i,utcOffsetMinutes:0}))
  expect(estimateMinutes(rows, 300)).toEqual([3,3])
  expect(estimateMinutes(rows.slice(1), 300)).toBeUndefined()
  expect(estimateMinutes(rows, 0)).toBeUndefined()
  expect(estimateMinutes(rows.map((row,i)=>i>11 ? {...row,words:1} : row), 300)).toBeUndefined()
})

import {ReadingBreak} from './reader/ReadingBreak'
import {BookMap} from './reader/BookMap'
import {navigation} from './reader/navigation'
import {readingTime} from './reader/ReadingTools'
import type {Replica} from './data'
import {ReadingStatisticsPanel} from './discovery/ReadingStatisticsPanel'
import {mergeReadingActivity, type ReadingActivitySync} from './discovery/useReadingActivitySync'

it('checks the actual default chapter, equivalent locators, HTML fallback and live fonts', () => {
  let css = '/*url(old.ttf)*/'
  const epub = {identity:{content_hash:'a'}, spine:[{href:'aux',linear:false},{href:'Ch%201.xhtml'}],
    mediaType:()=> 'text/html',bytes:(key:string)=>key==='aux' ? [1] : [],
    text:(key:string)=>key==='style.css' ? css :
      '<html><head><link rel="stylesheet" href="style.css"></head><body>Hi<br>there</body></html>'} as unknown as Epub
  expect(checkChapter(epub)).toBe('Unreadable chapter')
  epub.bytes = key => ['style.css','Ch%201.xhtml'].includes(key) ? new Uint8Array([0]) : undefined
  expect(checkChapter(epub, {locator:'{"href":"Ch 1.xhtml"}',document:{content_hash:'a'}} as Progress)).toBeUndefined()
  css = '@font-face{src:url(missing.woff2?v=1)}'
  expect(checkChapter(epub)).toBe('Chapter available with missing resources')
})

it('estimates stopping places from rendered paragraphs and linear chapters only', async () => {
  const epub = {spine:[{href:'a'},{href:'b',linear:false},{href:'c',linear:false},{href:'d'}],toc:[],
    text:()=>'<html><body>'+'<p>word</p>'.repeat(100)+'</body></html>'} as unknown as Epub
  const nav = navigation(epub)
  expect(nav.progression(3,1)).toBe(1)
  expect(nav.chapterAt(1)).toBe(3)
  expect(readingTime([100,3000,3000,100],0,1,100,nav.isLinear)?.total).toBe(1)
  const history = Array.from({length:15}, (_,startedAt)=>({startedAt,bookId:'b',seconds:60,words:100}))
  const replica = {readingStatistics:async()=>[{enabled:true},history]} as unknown as Replica
  render(<ReadingBreak epub={epub} replica={replica} locator={{href:'a',locations:{progression:0}}} bookId="b" lang="en" t={s=>s}/>)
  fireEvent.click(screen.getByText('Stopping places'))
  fireEvent.click(screen.getByText('Estimate locally'))
  expect((await screen.findAllByRole('listitem')).map(x=>x.textContent)).toEqual(['End of chapter 1 · 1 min','End of chapter 4 · 2 min'])
  cleanup()
  const titled = {...epub, toc:[{href:'d',title:'The river',children:[]}]} as Epub
  render(<ReadingBreak epub={titled} replica={replica} locator={{href:'a',locations:{progression:0}}} bookId="b" lang="en" t={s=>s}/>)
  fireEvent.click(screen.getByText('Stopping places'))
  fireEvent.click(screen.getByText('Estimate locally'))
  expect((await screen.findAllByRole('listitem')).map(x=>x.textContent)).toEqual(['End of chapter 1 · 1 min','End of section · The river · 2 min'])
})

it('marks only the active fragment in the book map', async () => {
  const epub = {spine:[{href:'a'}],toc:['one','two'].map(title=>({href:'a#'+title,title,children:[]}))} as unknown as Epub
  const storage = {getBookmark:async()=>[]} as unknown as Replica
  render(<BookMap epub={epub} current={0} currentHref="a#two" storage={storage} nav={navigation(epub)}
    bookId="b" t={s=>s} highlights={[]} jump={vi.fn()} />)
  expect((await screen.findByText('two')).getAttribute('aria-current')).toBe('location')
  expect(screen.getByText('one').getAttribute('aria-current')).toBeNull()
})

it('compares synced word counts at wire precision and refreshes removals at the same cutoff', async () => {
  const row = {id:'a',bookId:'b',title:'UniqueBook',startedAt:Date.now()-60000,seconds:60,utcOffsetMinutes:0,words:301/3}
  const remote = {...row,words:100}
  expect(mergeReadingActivity([row],[remote],0)).toEqual([remote])
  let local = [row]
  const storage = {getPreference:async()=>false,readingStatistics:async()=>[{enabled:true},local]} as unknown as Replica
  const panel = () => <ReadingStatisticsPanel storage={storage} t={x=>x}
    sync={{snapshot:{enabled:true,cutoff:0,sessions:[...local]}} as ReadingActivitySync} />
  const {rerender} = render(panel())
  await waitFor(()=>expect(document.body.textContent).toContain('UniqueBook'))
  local = []
  rerender(panel())
  await waitFor(()=>expect(document.body.textContent).not.toContain('UniqueBook'))
})
