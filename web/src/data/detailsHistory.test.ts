// @vitest-environment node
import 'fake-indexeddb/auto'
import { expect, it } from 'vitest'
import { openReplica, type BookDetails, type DetailsFields } from './index'
import { changedDetails, rollbackDetailsFields } from './detailsHistory'

const fields: DetailsFields = {title: 'Original', authors: ['Writer'], series_name: null, series_index: null,
  description: 'Original description', subjects: [], language: 'en', isbn: null, year: null, publisher: null}
function details(title: string, description: string, cover_url?: string): BookDetails {
  return {attempted_at: Date.now(), basis: fields, cover_url, answer: {key: title,
    book: {...fields, title, description}, origins: {}, cover: {generated: false, source: null}, tidy: 'done', cached: true}}
}
it('records local metadata batches and rolls back unchanged fields while preserving a later title edit', async () => {
  const storage = await openReplica(crypto.randomUUID())
  try {
    await storage.putBook({key: 'book', title: fields.title})
    const before = details('Original', 'Original description', 'old.jpg')
    await storage.setDetails('book', before, new Blob(['old cover']))
    await storage.setDetails('book', details('Improved', 'Improved description', 'new.jpg'), new Blob(['new cover']))
    const applied = (await storage.detailsHistory())[0]
    await storage.setDetails('book', details('My manual title', 'Improved description', 'new.jpg'))
    await storage.rollbackDetails(applied.id)
    const restored = (await storage.snapshot()).books[0].details!
    expect(restored.answer!.book.title).toBe('My manual title')
    expect(restored.answer!.book.description).toBe('Original description')
    expect(restored.cover_url).toBe('old.jpg')
    expect(await (await storage.getFoundCover('book'))!.text()).toBe('old cover')
    expect((await storage.detailsHistory()).some(entry => entry.id === applied.id)).toBe(false)
  } finally { storage.close() }
})
it('preserves a cover selected after the change being undone', async () => {
  const storage = await openReplica(crypto.randomUUID())
  try {
    await storage.putBook({key: 'book', title: fields.title})
    await storage.setDetails('book', details('Improved', 'Description', 'improved.jpg'), new Blob(['improved']))
    const applied = (await storage.detailsHistory())[0]
    await storage.setDetails('book', details('Improved', 'Description', 'manual.jpg'), new Blob(['manual']))
    await storage.rollbackDetails(applied.id)
    expect((await storage.snapshot()).books[0].details!.cover_url).toBe('manual.jpg')
    expect(await (await storage.getFoundCover('book'))!.text()).toBe('manual')
  } finally { storage.close() }
})


const basis = {title:'Own',authors:['Writer'],series_name:null,series_index:null,language:null,
  description:null,subjects:[],isbn:null,year:null,publisher:null}
function proposed(position: number): BookDetails {
  return {attempted_at:1, accepted:['title','authors','series'],basis,answer:{
    book:{...basis,series_name:'Series',series_index:position}, origins:{}, key:'A',
    tidy:'done',cached:false,cover:{source:null,generated:false},
  }}
}

it('only lists fields changed from the file and keeps a later series position visible', () => {
  expect(changedDetails(undefined, proposed(1))).toEqual(['series_name','series_index'])
  const restored = rollbackDetailsFields(proposed(2),undefined,proposed(1))
  expect(restored.accepted).toContain('series')
  expect(restored.answer?.book).toMatchObject({series_name:'Series',series_index:2})
})
