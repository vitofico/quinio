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
