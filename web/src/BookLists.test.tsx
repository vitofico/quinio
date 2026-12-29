import 'fake-indexeddb/auto'
import {useState} from 'react'
import {cleanup, fireEvent, render, screen, waitFor} from '@testing-library/react'
import {afterEach, expect, it, vi} from 'vitest'
import {openReplica, type Replica, type ShelfBook} from './data'
import {EditionComparison, ReadingLists} from './ReadingLists'
import {WantToRead} from './discovery/WantToRead'
import ServerShelf from './ServerShelf'

afterEach(cleanup)

it('keeps the active collection through new searches and resumes only unattempted offline items', async () => {
  const keys = ['1','2','3','4','5']
  let saved = {queue: keys, collections: [{name:'Trains', keys:['1','2']}], searches:[]}
  const replica = {
    getPreference: async () => saved,
    updatePreference: async (_key:string, change: (old:typeof saved) => typeof saved) => {
      saved = structuredClone(change(saved)); return saved
    },
    getEpub: async () => undefined,
  } as unknown as Replica
  const rows = keys.map(key => ({book: {key, title:key, hosted_book_id:key, localOnly:false, synced:true, hasDownload:false}}))
  let release!: () => void
  const stalled = new Promise<void>(resolve => {release = resolve})
  const prepare = vi.fn(async (book:ShelfBook) => {if (book.key === '2') await stalled})
  function Library() {
    const [selected, select] = useState<{name:string;keys:string[]}>()
    return <ReadingLists {...{replica, rows, selected, select, prepare}} matches={rows} t={key=>key} search="Train"
      filter="All books" sort="Title" read={vi.fn()} details={vi.fn()} restore={vi.fn()} />
  }
  render(<Library />)
  fireEvent.click(await screen.findByText('shelf.lists'))
  const collection = await screen.findByText('Trains (2)')
  fireEvent.click(collection)
  expect(screen.getByText('Reading queue (5)').getAttribute('href')).toBe('#/catalog/queue')
  fireEvent.click(screen.getByText('shelf.saveSearch'))
  await screen.findByText('Train · All books · Title')
  expect(collection.getAttribute('aria-pressed')).toBe('true')
  fireEvent.click(screen.getByText('shelf.allResults'))
  fireEvent.click(screen.getByText('shelf.prepare'))
  await waitFor(() => expect(prepare).toHaveBeenCalledTimes(2))
  fireEvent.click(screen.getByText('Stop after this book'))
  release()
  const resume = await screen.findByText('Resume offline preparation (3)')
  expect(prepare).toHaveBeenCalledTimes(2)
  expect(screen.getAllByText(/Needs file/)).toHaveLength(2)
  fireEvent.click(resume)
  await waitFor(() => expect(screen.getAllByText(/Needs file/)).toHaveLength(5))
  expect(prepare.mock.calls.map(([book]) => book.key)).toEqual(keys)
})

it('merges stale wish list tabs by ISBN without dropping an edition link', async () => {
  const id = crypto.randomUUID()
  const replicas = await Promise.all([openReplica(id),openReplica(id),openReplica(id)])
  try {
    const books = [{id:'owned',title:'A',isbn:'9780141036144'}, {id:'other',title:'B',isbn:'9780140449136'}]
    render(<>{replicas.map((storage,index) => <WantToRead key={index} storage={storage} t={key=>key}
      metadata={books[index % 2]} books={books} />)}</>)
    await waitFor(() => expect(screen.getAllByText('Save for later').every(b=>!(b as HTMLButtonElement).disabled)).toBe(true))
    for (const button of screen.getAllByText('Save for later')) fireEvent.click(button)
    await waitFor(() => expect(screen.getAllByText('Saved for later')).toHaveLength(3))
    fireEvent.click(screen.getAllByText('Link imported edition')[0])
    await screen.findByText('Open book')
    const second = screen.getAllByText('B')[0].closest('li')!
    fireEvent.click(Array.from(second.querySelectorAll('button')).find(b => b.textContent === 'Remove')!)
    await waitFor(async () => expect(await replicas[2].getPreference('want-to-read')).toMatchObject([{title:'A',bookId:'owned'}]))
  } finally { replicas.forEach(r=>r.close()) }
})

it('compares editions without offering to move or copy annotations', () => {
  const book: ShelfBook = {key: 'new', title: 'Revised', metadata_id: 'same', localOnly: true, synced: false, hasDownload: true}
  const original = {...book, key: 'old', title: 'Original', authors: ['A','B'], sizeBytes: 1_234_567}
  const mark = {id: 'passage', document: {content_hash: 'old'}, locator: 'one', text: 'Quote',
    colour: 'GREEN' as const, book_title: original.title, created_at: 1, updated_at: 1}
  const data = {books: [book, original], highlights: [mark], progress: [], pending: 0, readyToSync: false}
  render(<EditionComparison book={book} data={data} t={key => key} />)
  fireEvent.click(screen.getByText('shelf.compare'))
  expect(screen.getByText('Highlights · 1')).toBeTruthy()
  expect(screen.getByText('Highlights · 0')).toBeTruthy()
  expect(screen.getByText('A, B · 1.2 MB')).toBeTruthy()
  expect(screen.getByText('Original').getAttribute('href')).toBe('#/book/old')
  expect(screen.queryByRole('button')).toBeNull()
})

it('offers a large library in steps, with every author, and keeps the selection through a search', async () => {
  const replica = {getPreference: async () => undefined} as unknown as Replica
  const rows = Array.from({length: 3000}, (_, i) => ({book: {key: String(i), title: 'Book ' + i, authors: i ? undefined : ['A','B'],
    localOnly: true, synced: false, hasDownload: true} as ShelfBook}))
  const list = (matches: typeof rows) => <ReadingLists {...{replica, rows, matches}} t={key=>key} search="" filter="All books"
    sort="Title" select={vi.fn()} read={vi.fn()} details={vi.fn()} restore={vi.fn()} />
  const view = render(list(rows))
  fireEvent.click(await screen.findByText('shelf.lists'))
  const choices = () => document.querySelectorAll<HTMLInputElement>('.list-choices input')
  await waitFor(() => expect(choices()).toHaveLength(100))
  fireEvent.click(screen.getByLabelText('Book 0 · A, B'))
  fireEvent.click(screen.getByText('Show more'))
  expect(choices()).toHaveLength(200)
  view.rerender(list(rows.slice(5, 9)))
  expect(choices()).toHaveLength(4)
  expect(screen.queryByText('Show more')).toBeNull()
  view.rerender(list(rows))
  expect(screen.getByLabelText<HTMLInputElement>('Book 0 · A, B').checked).toBe(true)
  expect(screen.getByLabelText<HTMLInputElement>('Book 1').checked).toBe(false)
})

it('finds an accented author on the server shelf from plain letters', () => {
  const book = {localOnly:false, synced:true, hasDownload:false}
  render(<ServerShelf books={[{...book, key:'1', title:'Primero', author:'García'}, {...book, key:'2', title:'Segundo', author:'Ruiz'}]}
    t={key => key} load={async () => undefined} read={vi.fn()} details={vi.fn()} download={vi.fn()} sync={vi.fn()} busy={false} />)
  fireEvent.change(screen.getByRole('searchbox'), {target:{value:'garcia'}})
  expect([...document.querySelectorAll('.server-shelf strong')].map(title => title.textContent)).toEqual(['Primero'])
})
