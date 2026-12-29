import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react'
import { afterEach, expect, it, vi } from 'vitest'
import { MultiCatalogSearch, type SearchCatalog } from './MultiCatalogSearch'

afterEach(cleanup)
it('sends terms only to chosen catalogs, preserves partial results and retries only a failed source', async () => {
  function source(id: string, fails: boolean): SearchCatalog {
    const search = vi.fn(async () => {
      if (fails) { fails = false; throw new Error('Offline') }
      return {publications: [{id, title: 'Edition ' + id, authors: ['Writer'], epubHref: '/' + id, language: id}]}
    })
    return {id, name: id, client: {feed: vi.fn(async () => ({search: {href: '/search{?query}'}})), search} as unknown as SearchCatalog['client']}
  }
  const a = source('a', false), b = source('b', true), c = source('c', false)
  render(<MultiCatalogSearch sources={[a, b, c]} t={s => s} onAcquire={async () => 'key'} onRead={() => {}} />)
  fireEvent.click(screen.getByText('Search selected catalogs', {selector: 'summary'}))
  fireEvent.click(screen.getByRole('checkbox', {name: 'a'})); fireEvent.click(screen.getByRole('checkbox', {name: 'b'}))
  fireEvent.change(screen.getByRole('searchbox'), {target: {value: 'Private terms'}})
  fireEvent.click(screen.getByRole('button', {name: 'Search selected catalogs'}))
  await screen.findByText('Edition a')
  await screen.findByText('Offline')
  expect(c.client.feed).not.toHaveBeenCalled()
  expect(a.client.search).toHaveBeenCalledWith({href: '/search{?query}'}, 'Private terms', expect.any(AbortSignal))
  fireEvent.click(screen.getByRole('button', {name: 'Retry this source'}))
  await screen.findByText('Edition b')
  expect(a.client.search).toHaveBeenCalledTimes(1)
  expect(b.client.search).toHaveBeenCalledTimes(2)
  await waitFor(() => expect(screen.queryByText('Offline')).toBeNull())
})

it('takes the cover of the catalog along with a downloaded book, or goes on without it', async () => {
  const epub = new Blob(['epub']), art = new Blob(['art'])
  const book = (id: string) => ({id, title: 'Edition ' + id, authors: ['Writer'], epubHref: '/' + id, coverHref: '/cover/' + id})
  const source = {id: 'a', name: 'a', client: {feed: async () => ({search: {href: '/search{?query}'}}),
    search: async () => ({publications: [book('x'), book('y')]}), acquire: async () => epub,
    cover: async (href: string) => { if (href === '/cover/y') throw new Error('No cover'); return art },
  } as unknown as SearchCatalog['client']}
  const onAcquire = vi.fn(async () => 'key')
  render(<MultiCatalogSearch sources={[source]} t={s => s} onAcquire={onAcquire} onRead={() => {}} />)
  fireEvent.click(screen.getByText('Search selected catalogs', {selector: 'summary'}))
  fireEvent.click(screen.getByRole('checkbox', {name: 'a'}))
  fireEvent.change(screen.getByRole('searchbox'), {target: {value: 'Edition'}})
  fireEvent.click(screen.getByRole('button', {name: 'Search selected catalogs'}))
  for (const button of await screen.findAllByRole('button', {name: 'Download EPUB'})) fireEvent.click(button)
  await waitFor(() => expect(onAcquire).toHaveBeenCalledTimes(2))
  expect(onAcquire).toHaveBeenCalledWith(epub, book('x'), source, art)
  expect(onAcquire).toHaveBeenCalledWith(epub, book('y'), source, undefined)
})

it('asks a catalog where it searches once, and again only when that no longer works', async () => {
  const feed = vi.fn(async () => ({search: {href: '/old{?query}'}}))
  const search = vi.fn(async (_link: {href: string}, query: string) =>
    ({publications: [{id: query, title: 'About ' + query, authors: [], epubHref: '/' + query}]}))
  const source = {id: 'a', name: 'a', client: {feed, search} as unknown as SearchCatalog['client']}
  render(<MultiCatalogSearch sources={[source]} t={s => s} onAcquire={async () => 'key'} onRead={() => {}} />)
  fireEvent.click(screen.getByText('Search selected catalogs', {selector: 'summary'}))
  fireEvent.click(screen.getByRole('checkbox', {name: 'a'}))
  const find = async (query: string) => {
    fireEvent.change(screen.getByRole('searchbox'), {target: {value: query}})
    fireEvent.click(screen.getByRole('button', {name: 'Search selected catalogs'}))
    await screen.findByText('About ' + query)
  }
  await find('rivers')
  await find('hills')
  expect(feed).toHaveBeenCalledTimes(1)
  feed.mockResolvedValue({search: {href: '/new{?query}'}})
  search.mockRejectedValueOnce(new Error('Gone'))
  await find('lakes')
  expect(feed).toHaveBeenCalledTimes(2)
  expect(search).toHaveBeenLastCalledWith({href: '/new{?query}'}, 'lakes', expect.any(AbortSignal))
})

it('shows how far a download is and cancels it from the list', async () => {
  const found = {id: 'x', title: 'Edition', authors: ['Writer'], epubHref: '/x'}
  const acquire = vi.fn((_href: string, signal: AbortSignal, progress: (received: number) => void) => {
    progress(2_500_000)
    return new Promise<Blob>((_, reject) => signal.addEventListener('abort', () => reject(signal.reason)))
  })
  const source = {id: 'a', name: 'a', client: {feed: async () => ({search: {href: '/search{?query}'}}),
    search: async () => ({publications: [found]}), acquire} as unknown as SearchCatalog['client']}
  const onAcquire = vi.fn(async () => 'key')
  render(<MultiCatalogSearch sources={[source]} t={s => s} onAcquire={onAcquire} onRead={() => {}} />)
  fireEvent.click(screen.getByText('Search selected catalogs', {selector: 'summary'}))
  fireEvent.click(screen.getByRole('checkbox', {name: 'a'}))
  fireEvent.change(screen.getByRole('searchbox'), {target: {value: 'Edition'}})
  fireEvent.click(screen.getByRole('button', {name: 'Search selected catalogs'}))
  fireEvent.click(await screen.findByRole('button', {name: 'Download EPUB'}))
  await screen.findByRole('button', {name: 'Downloading… 2.5 MB'})
  fireEvent.click(screen.getByRole('button', {name: 'Cancel · Edition'}))
  await screen.findByRole('button', {name: 'Download EPUB'})
  expect(screen.queryByRole('button', {name: 'Cancel · Edition'})).toBeNull()
  expect(onAcquire).not.toHaveBeenCalled()
})
