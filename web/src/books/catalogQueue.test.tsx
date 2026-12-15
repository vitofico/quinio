import 'fake-indexeddb/auto'
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react'
import { afterEach, expect, it, vi } from 'vitest'
import { openReplica, type Replica } from '../data'
import { portablePlan, type Lists } from '../ReadingLists'
import { ReadingQueue } from '../ReadingQueue'
import { Catalog } from './Catalog'

const url = 'https://catalog.example/opds/private-path'
const href = 'https://catalog.example/items/4.epub?private=query'
const feed = '<feed xmlns="http://www.w3.org/2005/Atom"><title>My feed</title>' +
  '<entry><title>Winter</title><author><name>Test Author</name></author>' +
  '<link rel="http://opds-spec.org/acquisition" type="application/epub+zip" href="' + href + '"/></entry></feed>'
const t = (key: string) => key
const edition = 'a'.repeat(32)
let replica: Replica
afterEach(() => { cleanup(); replica.close() })

it('queues an OPDS result without persisting its URL and imports it only after an explicit download', async () => {
  replica = await openReplica(crypto.randomUUID())
  const request = vi.fn(async (address: string) => new Response(address === url ? feed : new Uint8Array([80,75,3,4])))
  const onAcquire = vi.fn(async () => edition)
  const props = {url, request, onAcquire, queueReplica: replica, queueCatalogId:'my-catalog', session:{}}
  const view = render(<Catalog {...props}/>)
  fireEvent.click(await screen.findByRole('button', {name:'Add to reading queue'}))
  await screen.findByRole('link', {name:'In reading queue'})
  const saved = await replica.getPreference<Lists>('reading-lists-v1')
  expect(saved?.catalog).toMatchObject([{title:'Winter',catalogId:'my-catalog',author:'Test Author'}])
  expect(JSON.stringify(saved)).not.toContain('private')
  expect(JSON.parse(portablePlan(saved!, true))).toEqual({
    format:'quinio-reading-lists',version:1,queue:[],collections:[],searches:[],
  })
  const onReopen = vi.fn()
  view.rerender(<ReadingQueue replica={replica} books={[]} progress={[]} suggestions={[]} t={t}
    read={vi.fn()} details={vi.fn()} lang="en" onReopen={onReopen}/>)
  fireEvent.click(await screen.findByText('Open in catalog'))
  expect(onReopen).toHaveBeenCalledWith(saved!.catalog![0])
  view.rerender(<Catalog {...props} queueTarget={onReopen.mock.calls[0][0]}/>)
  await screen.findByRole('heading', {name:'Winter'})
  expect(request).toHaveBeenCalledTimes(1)
  expect(onAcquire).not.toHaveBeenCalled()
  fireEvent.click(screen.getByRole('button', {name:'Download EPUB'}))
  await waitFor(async () => expect(await replica.getPreference('reading-lists-v1')).toMatchObject({
    queue:[edition],catalog:[],
  }))
  expect(onAcquire).toHaveBeenCalledTimes(1)
})

it('queues an existing edition only when the catalog and acquisition match', async () => {
  replica = await openReplica(crypto.randomUUID())
  const book = {key:edition, title:'Winter', opds_href:href, catalog_id:'correct', synced:false, hasDownload:true, localOnly:true}
  render(<Catalog url={url} request={async () => new Response(feed)} onAcquire={vi.fn()} queueReplica={replica}
    queueCatalogId="correct" queueBooks={[book, {...book, key:'other', catalog_id:'wrong'}]}/>)
  fireEvent.click(await screen.findByRole('button', {name:'Add to reading queue'}))
  await screen.findByRole('link', {name:'In reading queue'})
  expect(await replica.getPreference('reading-lists-v1')).toMatchObject({queue:[edition],catalog:[]})
})

it('ignores a removed edition in the catalog session when queuing a publication again', async () => {
  replica = await openReplica(crypto.randomUUID())
  const request = vi.fn(async (address: string) => new Response(address === url ? feed : new Uint8Array([80,75,3,4])))
  const props = {url, request, onAcquire: async () => edition, queueReplica: replica, queueCatalogId:'my-catalog'}
  const view = render(<Catalog {...props} queueBooks={[]}/>)
  fireEvent.click(await screen.findByRole('button', {name:/Winter/}))
  fireEvent.click(await screen.findByRole('button', {name:'Download EPUB'}))
  view.rerender(<Catalog {...props} queueBooks={[{key:edition, title:'Winter', synced:false, hasDownload:true, localOnly:true}]}/>)
  await screen.findByRole('link', {name:'Read now'})
  view.rerender(<Catalog {...props} queueBooks={[]}/>)
  fireEvent.click(await screen.findByRole('button', {name:'Add to reading queue'}))
  await waitFor(async () => expect(await replica.getPreference('reading-lists-v1')).toMatchObject({
    queue:[], catalog:[{title:'Winter',catalogId:'my-catalog'}],
  }))
})
