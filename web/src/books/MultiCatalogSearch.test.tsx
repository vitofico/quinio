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
