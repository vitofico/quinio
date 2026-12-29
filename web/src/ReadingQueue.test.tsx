import 'fake-indexeddb/auto'
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react'
import { afterEach, expect, it, vi } from 'vitest'
import { openReplica, type ReadingSession, type Replica, type ShelfBook } from './data'
import { translator } from './language'
import { ReadingQueue } from './ReadingQueue'
import { dateKey } from './QueuePlanning'
import { storeLinks } from './QueueStores'

const replicas: Replica[] = []
afterEach(() => {
  cleanup()
  replicas.splice(0).forEach(replica => replica.close())
})

const books: ShelfBook[] = ['Letters', 'Poems', 'Third'].map((title, index) => ({
  key: String(index).repeat(32), title, authors: [index === 0 ? 'Ada' : 'Grace'],
  localOnly: true, hasDownload: true, synced: false,
}))
async function setup() {
  const replica = await openReplica(crypto.randomUUID())
  replicas.push(replica)
  return { replica, books, progress: [], suggestions: [books[1].key], t: translator('en'),
    lang: 'en', details: vi.fn(), read: vi.fn(), conversions: <p>Converting PDF</p> }
}

it('uses the existing reading plan, adds suggestions and library results, and retains collections and searches', async () => {
  const props = await setup()
  const plan = {queue: [books[0].key], collections: [{name:'My books',keys:[books[0].key]}],
    searches: [{search:'Train', filter:'All books', sort:'Title'}]}
  await props.replica.updatePreference('reading-lists-v1', () => plan)
  const view = render(<ReadingQueue {...props}/>)
  await screen.findByText('Ready to read')
  expect(screen.getByText('Converting PDF')).toBeTruthy()
  fireEvent.click(screen.getByText('Read'))
  expect(props.read).toHaveBeenCalledWith(books[0].key)
  fireEvent.click(screen.getByLabelText('Add to Read next · Poems'))
  await screen.findByText('(2)')
  fireEvent.click(screen.getByText('Queue options'))
  const search = screen.getByLabelText('Search your library by title or author')
  fireEvent.change(search, {target: {value:'AdA'}})
  await screen.findByText('No matching books to add.')
  fireEvent.change(search, {target: {value:'gráce thi'}})
  fireEvent.click(await screen.findByLabelText('Add to Read next · Third'))
  await screen.findByText('(3)')
  expect(await props.replica.getPreference('reading-lists-v1')).toEqual({...plan, queue: books.map(b => b.key)})
  fireEvent.click(screen.getAllByText('Move to first')[1])
  await waitFor(async () => expect(await props.replica.getPreference('reading-lists-v1'))
    .toEqual({...plan, queue: [books[2].key, books[0].key, books[1].key]}))
  fireEvent.click(screen.getAllByText('Move down')[0])
  await waitFor(async () => expect(await props.replica.getPreference('reading-lists-v1'))
    .toEqual({...plan, queue: [books[0].key, books[2].key, books[1].key]}))
  view.unmount()
  const other = await setup()
  render(<ReadingQueue {...other}/>)
  await screen.findByText('(0)')
  expect(screen.queryByText('Ready to read')).toBeNull()
})

it('matches imported ISBN editions without adding wishes to the portable queue automatically', async () => {
  const props = await setup()
  const matches = [{...books[0], isbn: '9780141036144'}]
  await props.replica.updatePreference('want-to-read', () => [{isbn:'9780141036144', title:'Saved title'}])
  render(<ReadingQueue {...props} books={matches} lang="it" t={translator('it')}/>)
  await screen.findByText('Saved title')
  expect(screen.getByText('(0)')).toBeTruthy()
  fireEvent.click(screen.getByText('Aggiungi alle prossime letture'))
  await screen.findByText('Pronto da leggere')
  expect(await props.replica.getPreference('reading-lists-v1')).toMatchObject({queue: [books[0].key]})
})

it('keeps bookstore searches explicit and uses fixed HTTPS destinations and the chosen purchase region', () => {
  const text = 'Dune & author? /#'
  const links = storeLinks(text, 'GB', 'it')
  expect(links).toHaveLength(7)
  expect(links[0]).toEqual({name:'Unilibro',url:'https://www.unilibro.it/ebooks'})
  expect(new URL(links[1].url).searchParams.get('query')).toBe(text)
  expect(links[2].url).toMatch(/^https:\/\/www\.amazon\.co\.uk\//)
  expect(storeLinks(text, 'wrong.example', 'fr')[0].name).toBe('ePagine')
  expect(storeLinks(text, 'wrong.example', 'en')[2].url).toMatch(/^https:\/\/www\.amazon\.com\//)
})

it.each([{hosted_book_id:'hosted-id'}, {opds_href:'https://example.test/1.epub'}])(
  'prepares a queued book with source %j without asking for an import', async source => {
    const props = await setup()
    const book = {...books[0], hasDownload:false, ...source}
    const prepare = vi.fn().mockRejectedValueOnce(new Error('Your session expired. Sign in again.')).mockResolvedValueOnce(undefined)
    const choose = vi.fn()
    await props.replica.updatePreference('reading-lists-v1', () => ({queue:[book.key], collections:[], searches:[]}))
    const view = render(<ReadingQueue {...props} hosted books={[book]} prepare={prepare} choose={choose}/>)
    fireEvent.click(await screen.findByText('Download EPUB'))
    expect((await screen.findByRole('alert')).textContent)
      .toBe('Your session expired. Sign in again. Check source or import original')
    expect(prepare).toHaveBeenCalledWith(expect.objectContaining({key:book.key, ...source}))
    expect(choose).not.toHaveBeenCalled()
    fireEvent.click(screen.getByText('Download EPUB'))
    await waitFor(() => expect(prepare).toHaveBeenCalledTimes(2))
    view.rerender(<ReadingQueue {...props} hosted books={[{...book, hasDownload:true}]} prepare={prepare} choose={choose}/>)
    fireEvent.click(screen.getByText('Read'))
    expect(props.read).toHaveBeenCalledWith(book.key)
  }
)

it('pages long queues and keeps the selected edition accessible when moved to first', async () => {
  const props = await setup()
  const many = Array.from({length: 31}, (_, i) => ({...books[0], key:i.toString(16).padStart(32,'0'), title:'Volume ' + i}))
  await props.replica.updatePreference('reading-lists-v1', () => ({queue:many.map(book => book.key), collections:[], searches:[]}))
  render(<ReadingQueue {...props} books={many}/>)
  await screen.findByText('Volume 0', {selector:'strong'})
  expect(screen.queryByText('Volume 30', {selector:'strong'})).toBeNull()
  fireEvent.click(screen.getByText('Next page'))
  expect(screen.getByText('Volume 30', {selector:'strong'})).toBeTruthy()
  fireEvent.click(screen.getByText('Move to first'))
  await screen.findByText('Volume 30', {selector:'strong'})
  expect(screen.getByText('1 / 2')).toBeTruthy()
})

it('names PDFs on its import button when the server converts them', async () => {
  const props = await setup()
  render(<ReadingQueue {...props} choose={vi.fn()} pdf />)
  expect(await screen.findByRole('button', { name: 'Import EPUB or PDF' })).toBeTruthy()
})

it('puts a removed edition back with its place, date and note', async () => {
  const props = await setup()
  const date = { day: '2099-06-03', note: 'After the trip', paused: false }
  const plan = { queue: books.map(b => b.key), collections: [], searches: [], dates: { [books[1].key]: date } }
  await props.replica.updatePreference('reading-lists-v1', () => plan)
  render(<ReadingQueue {...props} />)
  await screen.findByText('(3)')
  fireEvent.click(screen.getAllByText('Remove')[1])
  const undo = await screen.findByRole('button', { name: 'Undo · Poems' })
  expect(await props.replica.getPreference('reading-lists-v1')).toEqual({ ...plan, queue: [books[0].key, books[2].key], dates: {} })
  expect([...document.querySelectorAll('.queue-books > li')].indexOf(undo.closest('li')!)).toBe(1)
  expect(document.activeElement).toBe(undo)
  fireEvent.click(undo)
  await screen.findByText('(3)')
  expect(await props.replica.getPreference('reading-lists-v1')).toEqual(plan)
  await waitFor(() => expect(screen.queryByRole('button', { name: /^Undo/ })).toBeNull())
})

it('moves the keyboard to the newest undo when books are removed one after another', async () => {
  const props = await setup()
  await props.replica.updatePreference('reading-lists-v1', () => ({ queue: books.map(b => b.key), collections: [], searches: [] }))
  render(<ReadingQueue {...props} />)
  await screen.findByText('(3)')
  for (const title of ['Letters', 'Poems']) {
    const remove = screen.getAllByText('Remove')[0]
    remove.focus()
    fireEvent.click(remove)
    const undo = await screen.findByRole('button', { name: 'Undo · ' + title })
    expect(document.activeElement).toBe(undo)
  }
})

it('puts a removed catalog pick back in its place', async () => {
  const props = await setup()
  const catalog = ['one', 'two'].map(id => ({ id, catalogId: 'c', title: 'Pick ' + id, author: 'Ada' }))
  await props.replica.updatePreference('reading-lists-v1', () => ({ queue: [], collections: [], searches: [], catalog }))
  render(<ReadingQueue {...props} />)
  await screen.findByText('(2)')
  fireEvent.click(screen.getAllByText('Remove')[0])
  fireEvent.click(await screen.findByRole('button', { name: 'Undo · Pick one' }))
  await screen.findByText('(2)')
  expect(await props.replica.getPreference('reading-lists-v1')).toMatchObject({ catalog })
})

it('shows days read on another device in the calendar', async () => {
  const props = await setup()
  const now = new Date()
  const session: ReadingSession = { id: 'phone', bookId: books[0].key, title: 'Letters', seconds: 600,
    startedAt: new Date(now.getFullYear(), now.getMonth(), 5, 12).getTime(), utcOffsetMinutes: -now.getTimezoneOffset() }
  render(<ReadingQueue {...props} remote={[session]} />)
  fireEvent.click(await screen.findByText('Reading calendar'))
  const day = new Date(dateKey(new Date(session.startedAt)) + 'T12:00:00')
    .toLocaleDateString('en', { weekday: 'short', day: 'numeric', month: 'short' })
  expect(screen.getByText(day).closest('article')!.textContent).toContain('Letters · Read')
})

it('names the actions of a collection after their book', async () => {
  const props = await setup()
  await props.replica.updatePreference('reading-lists-v1', () => ({ queue: [], searches: [],
    collections: [{ name: 'Trains', keys: books.map(b => b.key) }] }))
  render(<ReadingQueue {...props} />)
  fireEvent.click(await screen.findByRole('button', { name: 'Collections' }))
  fireEvent.click(screen.getByRole('button', { name: 'Move down · Letters' }))
  await waitFor(async () => expect(await props.replica.getPreference('reading-lists-v1'))
    .toMatchObject({ collections: [{ keys: [books[1].key, books[0].key, books[2].key] }] }))
  expect(screen.getByRole('button', { name: 'Add to Read next · Third' })).toBeTruthy()
})
