import 'fake-indexeddb/auto'
import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { afterEach, expect, it, vi } from 'vitest'
import { openReplica, type ReplicaSnapshot, type ShelfBook } from '../data'
import ServerShelf from '../ServerShelf'
import { MultiCatalogSearch, type SearchCatalog } from './MultiCatalogSearch'
import { clearFilters, matchesFilters, ownership, work } from './catalogDiscovery'
import { parseOpdsFeed, type OpdsPublication } from './opds'

const local: ShelfBook = {
  title: 'The Book', key: 'a'.repeat(32), author: 'A. Writer', language: 'en', isbn: '9780141036144',
  hasDownload: true, synced: false, localOnly: true, subjects: ['Fiction'],
}
const publication: OpdsPublication = {
  id: '12', title: 'The Book', authors: ['A. Writer'], language: 'it',
  metadataId: 'urn:isbn:9780141036144', description: null, calibreBookId: null,
  epubHref: 'https://books.test/edition', coverHref: null, detailHref: null,
}
const t = (key: string) => key
const data: ReplicaSnapshot = {books: [local], highlights: [], progress: [], pending: 0, readyToSync: false}
function source(url: string): SearchCatalog {
  return {id: '', name: 'Books', url, client: {
    feed: vi.fn(async () => ({search: {href: '/search{?query}'}})),
    search: vi.fn(async () => ({publications: [publication]})),
    acquire: vi.fn(async () => new Blob(['epub'])),
  } as unknown as SearchCatalog['client']}
}
const props = {data, t, initialQuery: 'The Book', onDetails: vi.fn(), onAcquire: vi.fn(async () => 'saved'), onRead: vi.fn()}

afterEach(() => { cleanup(); vi.clearAllMocks() })

it('prefills a local search without sending it and requires new consent if the default address changes', async () => {
  const a = source('https://first.test'), b = source('https://second.test')
  const view = render(<MultiCatalogSearch {...props} sources={[a]}/>)
  expect(screen.getByDisplayValue('The Book')).toBe(document.activeElement)
  expect(a.client.feed).not.toHaveBeenCalled()
  fireEvent.click(screen.getByRole('checkbox', {name:'Books'}))
  view.rerender(<MultiCatalogSearch {...props} sources={[b]}/>)
  expect((screen.getByRole('checkbox', {name:'Books'}) as HTMLInputElement).checked).toBe(false)
  fireEvent.click(screen.getByRole('button', {name:'Search'}))
  fireEvent.click(await screen.findByRole('button', {name:'Read now'}))
  expect(props.onRead).toHaveBeenCalledWith(local.key)
  expect(b.client.feed).not.toHaveBeenCalled()
  expect(a.client.feed).not.toHaveBeenCalled()
})

it('groups title/author matches and keeps a translation independently downloadable', async () => {
  const a = source('https://books.test')
  render(<MultiCatalogSearch {...props} sources={[a]}/>)
  fireEvent.click(screen.getByRole('checkbox', {name:'Books'}))
  fireEvent.click(screen.getByRole('button', {name:'Search'}))
  const download = await screen.findByRole('button', {name:'Download EPUB'})
  expect(screen.getAllByRole('heading', {name:'The Book'})).toHaveLength(1)
  expect(screen.getByText(/Editions · 2/)).toBeTruthy()
  expect(screen.getByText(/EPUB · DRM-free files only/)).toBeTruthy()
  fireEvent.click(download)
  await screen.findByText(/Download complete/)
  expect(props.onAcquire).toHaveBeenCalledWith(expect.any(Blob), publication, a, undefined)
  expect(props.onRead).not.toHaveBeenCalled()
  fireEvent.click(screen.getByRole('checkbox', {name:'Books'}))
  expect(screen.queryByText(/Editions · 2/)).toBeNull()
})

it('saves only display filters to the current replica and allows recovery from an empty result', async () => {
  const replica = await openReplica(crypto.randomUUID())
  const view = render(<MultiCatalogSearch {...props} replica={replica} sources={[]}/>)
  fireEvent.click(screen.getByRole('button', {name:'Search'}))
  fireEvent.click(screen.getByText('Filters'))
  fireEvent.change(screen.getByLabelText('Subject'), {target:{value:'Poetry'}})
  await screen.findByText(/No matches/)
  await waitFor(async () => expect(await replica.getPreference('catalog-discovery-filters-v1')).toEqual({...clearFilters, subject:'Poetry'}))
  view.unmount()
  render(<MultiCatalogSearch {...props} replica={replica} sources={[]}/>)
  fireEvent.click(screen.getByRole('button', {name:'Search'}))
  fireEvent.click(await screen.findByRole('button', {name:'Clear filters'}))
  await screen.findByRole('button', {name:'Read now'})
  cleanup()
  replica.close()
})

it('shares server transfer failures with the active catalog only and allows retry', async () => {
  const first = await openReplica(crypto.randomUUID()), other = await openReplica(crypto.randomUUID())
  const book = {...local, hosted_book_id: 'hosted', hasDownload: false}
  const download = vi.fn().mockRejectedValueOnce(Error('Offline')).mockResolvedValueOnce(undefined)
  const view = render(<>
    <MultiCatalogSearch {...props} data={{...data, books:[book]}} replica={first} sources={[]}/>
    <ServerShelf books={[book]} replica={first} read={vi.fn()} details={vi.fn()} t={t}
      load={vi.fn()} download={download} sync={vi.fn()} busy={false} />
  </>)
  const shelf = within(view.container.querySelector('.server-shelf')!)
  fireEvent.click(shelf.getByRole('button', {name:'Download from your library'}))
  await screen.findByText('The Book · Offline')
  fireEvent.click(shelf.getByRole('button', {name:'Download from your library'}))
  await screen.findByText('The Book · Download complete')
  view.rerender(<MultiCatalogSearch {...props} replica={other} sources={[]}/>)
  expect(screen.queryByText(/Download complete/)).toBeNull()
  cleanup()
  first.close()
  other.close()
})

it('does not imply ownership for a different language, ambiguous ISBN or another catalog', () => {
  const lookup = ownership([{...local, catalog_id:'mine', opds_href:publication.epubHref}])
  expect(lookup('other', publication)).toBeUndefined()
  expect(lookup('mine', publication)?.key).toBe(local.key)
  expect(lookup('other', {...publication,language:'en'})?.key).toBe(local.key)
  const duplicate = ownership([local, {...local,key:'another'}])
  expect(duplicate('', {...publication,language:'en'})).toBeUndefined()
  expect(work('Same', '', 'a')).not.toBe(work('Same', '', 'b'))
})

it('reads filterable publication dates and subjects from both feed formats', () => {
  const url = 'https://example.test/'
  const atom = parseOpdsFeed(`<feed xmlns="http://www.w3.org/2005/Atom"><entry><title>Winter</title>
    <published>1899-12-01</published><category term="poetry" label="Poesía"/>
    <link rel="http://opds-spec.org/acquisition" type="application/epub+zip" href="/book.epub"/></entry></feed>`,url)
  const json = parseOpdsFeed(JSON.stringify({metadata:{title:'Home'}, publications:[{
    metadata:{title:'Winter',published:'1899',subject:[{name:'Poesía'}]},
    links:[{rel:'http://opds-spec.org/acquisition', type:'application/epub+zip',href:'/book.epub'}],
  }]}),url)
  for (const feed of [atom,json]) {
    expect(matchesFilters({...clearFilters, period:'early',subject:'poesia'}, feed.publications[0])).toBe(true)
    expect(matchesFilters({...clearFilters, period:'recent'}, feed.publications[0])).toBe(false)
  }
})

it('queues the exact remote edition without storing links and replaces the pick on download', async () => {
  const replica = await openReplica(crypto.randomUUID())
  const a = source('https://books.test')
  const key = 'b'.repeat(32)
  render(<MultiCatalogSearch {...props} data={{...data, books:[]}} replica={replica} sources={[a]} onAcquire={async () => key}/>)
  fireEvent.click(screen.getByRole('checkbox', {name:'Books'}))
  fireEvent.click(screen.getByRole('button', {name:'Search'}))
  fireEvent.click(await screen.findByRole('button', {name:'Add to reading queue'}))
  await screen.findByRole('link', {name:'In reading queue'})
  const saved = await replica.getPreference('reading-lists-v1')
  expect(saved).toMatchObject({queue:[],catalog:[{title:'The Book',catalogId:''}]})
  expect(JSON.stringify(saved)).not.toContain('books.test')
  expect(a.client.acquire).not.toHaveBeenCalled()
  fireEvent.click(screen.getByRole('button', {name:'Download EPUB'}))
  await waitFor(async () => expect(await replica.getPreference('reading-lists-v1')).toMatchObject({queue:[key],catalog:[]}))
  cleanup()
  replica.close()
})

it('queues a reopenable catalog pick when a previous transfer has left the library', async () => {
  const replica = await openReplica(crypto.randomUUID())
  const key = 'b'.repeat(32)
  const setup = {...props, replica, sources:[source('https://books.test')], onAcquire:async () => key}
  const empty = {...data, books:[]}
  const view = render(<MultiCatalogSearch {...setup} data={empty}/>)
  fireEvent.click(screen.getByRole('checkbox', {name:'Books'}))
  fireEvent.click(screen.getByRole('button', {name:'Search'}))
  fireEvent.click(await screen.findByRole('button', {name:'Download EPUB'}))
  await screen.findByText(/Download complete/)
  view.rerender(<MultiCatalogSearch {...setup} data={{...data, books:[{...local, key, language:'it'}]}}/>)
  await screen.findByRole('button', {name:'Read now · The Book'})
  view.rerender(<MultiCatalogSearch {...setup} data={empty}/>)
  expect(screen.queryByRole('button', {name:/Read now/})).toBeNull()
  fireEvent.click(await screen.findByRole('button', {name:'Add to reading queue'}))
  await waitFor(async () => expect(await replica.getPreference('reading-lists-v1')).toMatchObject({
    queue:[], catalog:[{title:'The Book',catalogId:''}],
  }))
  cleanup()
  replica.close()
})

it('allows queuing a remote edition independently of an already queued ISBN match', async () => {
  const replica = await openReplica(crypto.randomUUID())
  await replica.setPreference('reading-lists-v1', {queue:[local.key],collections:[],searches:[]})
  const owned = {...local, language:'it', opds_href:'https://books.test/other'}
  render(<MultiCatalogSearch {...props} replica={replica} data={{...data, books:[owned]}} sources={[source('https://books.test')]}/>)
  fireEvent.click(screen.getByRole('checkbox', {name:'Books'}))
  fireEvent.click(screen.getByRole('button', {name:'Search'}))
  const remote = (await screen.findByRole('button', {name:'Download EPUB'})).closest('article')!
  await screen.findByRole('link', {name:'In reading queue'})
  fireEvent.click(within(remote).getByRole('button', {name:'Add to reading queue'}))
  await waitFor(async () => expect(await replica.getPreference('reading-lists-v1')).toMatchObject({
    queue:[local.key], catalog:[{title:'The Book',catalogId:''}],
  }))
  cleanup()
  replica.close()
})

it('offers a local copy when the previous source is unavailable, then restores download when accessible', async () => {
  const book = {...local, hasDownload:false, opds_href:'https://books.test/unreachable'}
  const onChoose = vi.fn(), onPrepare = vi.fn()
  const setup = {...props, data:{...data, books:[book]}, onChoose, onPrepare, sources:[]}
  const view = render(<MultiCatalogSearch {...setup} canPrepare={() => false}/>)
  fireEvent.click(screen.getByRole('button', {name:'Search'}))
  expect(screen.queryByRole('button', {name:'Download from catalog'})).toBeNull()
  fireEvent.click(screen.getByRole('button', {name:'Open in library'}))
  expect(props.onDetails).toHaveBeenCalledWith(book.key)
  fireEvent.click(screen.getByRole('button', {name:'Open your copy'}))
  expect(onChoose).toHaveBeenCalledWith(book.key)
  expect(onPrepare).not.toHaveBeenCalled()
  view.rerender(<MultiCatalogSearch {...setup} canPrepare={() => true}/>)
  expect(screen.queryByRole('button', {name:'Open your copy'})).toBeNull()
  fireEvent.click(screen.getByRole('button', {name:'Download from catalog'}))
  await screen.findByText(/Download complete/)
  expect(onPrepare).toHaveBeenCalledWith(book)
})

it('excludes declined publication years from curated shelves and year filters', async () => {
  const book = {...local, details:{original:true, answer:{book:{year:1800}}}} as ShelfBook
  render(<MultiCatalogSearch {...props} data={{...data, books:[book]}} sources={[]}/>)
  expect(screen.queryByRole('heading', {name:'Published before 1900'})).toBeNull()
  fireEvent.click(screen.getByRole('button', {name:'Search'}))
  expect(screen.queryByText(/1800/)).toBeNull()
  fireEvent.click(screen.getByText('Filters'))
  fireEvent.change(screen.getByLabelText('Publication year'), {target:{value:'early'}})
  await screen.findByText(/No matches/)
})
