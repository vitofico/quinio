import 'fake-indexeddb/auto'
import { useState } from 'react'
import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { afterEach, beforeAll, expect, it, vi } from 'vitest'
import { openReplica, type Replica, type ShelfBook } from './data'
import { Shelf, shelfFilters, shelfSortOrders } from './Shelf'
import { BookTable } from './ShelfViews'
import { shelfQuery } from './shelfSearch'
import { parseLists, portablePlan, usePlanStorage } from './ReadingLists'
import { ReadingQueue } from './ReadingQueue'
import { Calendar, isDeferred, isPaused, dateKey } from './QueuePlanning'
import { translator } from './language'

beforeAll(() => {
  // jsdom has no modal dialogs.
  HTMLDialogElement.prototype.showModal = function () { this.open = true }
  HTMLDialogElement.prototype.close = function () { this.open = false }
})
const t = translator('en')
const books: ShelfBook[] = ['La città', 'Le isole', 'The sea'].map((title, i) => ({
  key: String(i).repeat(32),
  title,
  authors: ['Élisa De Luca'],
  hasDownload: i !== 1,
  synced: false,
  localOnly: true,
  language: i === 2 ? 'en' : 'it',
  subjects: ['Fiction'],
  series_name: i < 2 ? 'A' : undefined,
  series_index: 2 - i,
}))
const replicas: Replica[] = []
async function setup() {
  const storage = await openReplica(crypto.randomUUID())
  replicas.push(storage)
  return storage
}
afterEach(() => {
  cleanup()
  replicas.splice(0).forEach((r) => r.close())
  localStorage.clear()
})
it('matches normalized words out of order and transpositions without fuzzy numeric IDs', () => {
  expect(shelfQuery('luca elisa citta')(books[0])).toBe(true)
  expect(shelfQuery('citTa')(books[0])).toBe(true)
  expect(shelfQuery('ictTa')(books[0])).toBe(true)
  expect(shelfQuery('12346')({ ...books[0], isbn: '12345' })).toBe(false)
})
it('portable smart searches keep combined filters, never private reading plans', () => {
  const plan = {
    queue: [],
    collections: [],
    searches: [
      {
        search: '',
        filter: 'Unread' as const,
        sort: 'Rating' as const,
        facets: { language: 'it', downloaded: true },
      },
    ],
    dates: { [books[0].key]: { day: '2027-01-03', note: 'private', paused: true } },
  }
  const transfer = portablePlan(plan, true)
  expect(transfer).not.toContain('private')
  expect(parseLists(transfer).searches).toEqual(plan.searches)
  expect(() => parseLists(transfer.replace('"it"', '{}'))).toThrow()
})
function TestShelf({ storage, library = books, ratings, order = 'Title' }: {
  storage: Replica; library?: ShelfBook[]; ratings?: ReadonlyMap<string, number>; order?: (typeof shelfSortOrders)[number]
}) {
  const [sort, onSortChange] = useState(order)
  const [filter, onFilterChange] = useState<(typeof shelfFilters)[number]>('All books')
  const [view, onViewChange] = useState<'cover' | 'table' | 'list'>('cover')
  return (
    <Shelf
      {...{ t, sort, onSortChange, filter, onFilterChange, view, onViewChange }}
      replica={storage}
      ratings={ratings}
      ready
      data={{ books: library, progress: [], highlights: [], pending: 0, readyToSync: false }}
      details={vi.fn()}
      read={vi.fn()}
      choose={vi.fn()}
    />
  )
}
it('combines facets, restores the view on returning to that replica and isolates another', async () => {
  const storage = await setup()
  const view = render(<TestShelf storage={storage} />)
  fireEvent.click(await screen.findByText('Filters +'))
  fireEvent.change(screen.getByLabelText('Language'), { target: { value: 'it' } })
  fireEvent.click(screen.getByLabelText('Downloaded'))
  const entries = () =>
    Array.from(document.querySelectorAll('.book-entry'), (b) => b.getAttribute('data-book-key'))
  expect(entries()).toEqual([books[0].key])
  view.unmount()
  const back = render(<TestShelf storage={storage} />)
  expect(entries()).toEqual([books[0].key])
  fireEvent.click(screen.getByText('Clear filters'))
  fireEvent.click(screen.getByRole('button', { name: 'Table' }))
  expect(within(screen.getByRole('table')).getAllByRole('row')).toHaveLength(4)
  fireEvent.click(screen.getByRole('button', { name: /Title/ }))
  expect(entries()[0]).toBe(books[2].key)
  back.unmount()
  render(<TestShelf storage={await setup()} />)
  expect(entries()).toHaveLength(3)
})
it('expands series in reading order and updates peer queue views through quick actions', async () => {
  const storage = await setup()
  function Count() {
    const { stored } = usePlanStorage(storage)
    return <span>total {stored?.value.queue.length}</span>
  }
  render(
    <>
      <TestShelf storage={storage} />
      <Count />
    </>,
  )
  await screen.findByText('total 0')
  fireEvent.click(screen.getByText('Filters +'))
  fireEvent.click(screen.getByLabelText('Group by series'))
  const summary = document.querySelector('.shelf-series summary')!
  fireEvent.click(summary)
  await waitFor(() =>
    expect(document.querySelector('.shelf-series .book-entry')?.getAttribute('data-book-key')).toBe(
      books[1].key,
    ),
  )
  fireEvent.click(screen.getByRole('button', { name: 'More actions · Le isole' }))
  const action = await within(screen.getByRole('dialog')).findByRole('button', { name: t('shelf.enqueue') })
  await waitFor(() => expect((action as HTMLButtonElement).disabled).toBe(false))
  fireEvent.click(action)
  await screen.findByText('total 1')
})
it('excludes paused books from the picker and keeps scheduled notes private to their queue', async () => {
  const replica = await setup()
  const day = dateKey(new Date(2099, 5, 3))
  const key = books[0].key
  await replica.updatePreference('reading-lists-v1', () => ({ queue: [key], collections: [], searches: [] }))
  render(
    <ReadingQueue
      {...{ replica, books, t }}
      lang="en"
      progress={[]}
      read={vi.fn()}
      details={vi.fn()}
      suggestions={[]}
    />,
  )
  fireEvent.click(await screen.findByText('More actions'))
  fireEvent.change(screen.getByLabelText('Reading plan'), { target: { value: 'pause' } })
  fireEvent.change(screen.getByLabelText('Pause until', { selector: 'input' }), { target: { value: day } })
  fireEvent.change(screen.getByLabelText('Private note'), { target: { value: 'note' } })
  fireEvent.click(screen.getByText('Save to plan'))
  await screen.findByText('Clear date')
  const date = { day, note: 'note', paused: true }
  expect(isPaused(date)).toBe(true)
  expect(await replica.getPreference('reading-lists-v1')).toMatchObject({ dates: { [key]: date } })
  fireEvent.click(screen.getByText('Choose my next book'))
  expect(document.querySelector('.queue-picker strong')?.textContent).toBe(books[2].title)
  fireEvent.click(screen.getByText('Clear date'))
  await waitFor(() => expect(screen.queryByText('Clear date')).toBeNull())
})
it('undo restores the removed collection membership without replacing concurrent additions', async () => {
  const replica = await setup()
  const keys = books.map((b) => b.key)
  await replica.updatePreference('reading-lists-v1', () => ({
    queue: [],
    collections: [{ name: 'Trains', keys: keys.slice(0, 2) }],
    searches: [],
  }))
  render(<TestShelf storage={replica} />)
  fireEvent.click(await screen.findByText(t('shelf.lists')))
  fireEvent.click(await screen.findByText('Trains (2)'))
  fireEvent.click(document.querySelector('.list-choices input')!)
  fireEvent.click(screen.getByText(t('shelf.drop')))
  const undo = await screen.findByText('Undo · Trains (1)')
  await replica.updatePreference<import('./ReadingLists').Lists>('reading-lists-v1', (old) => ({
    ...old!,
    collections: [{ name: 'Trains', keys: [...old!.collections[0].keys, keys[2]] }],
  }))
  fireEvent.click(undo)
  await screen.findByText('Trains (3)')
  expect(await replica.getPreference('reading-lists-v1')).toMatchObject({
    collections: [{ name: 'Trains', keys }],
  })
})
it('assigns a midnight session to both recorded local dates, even across a month boundary', () => {
  const sessions = [
    {
      id: 'travel',
      bookId: books[0].key,
      title: books[0].title,
      startedAt: Date.UTC(2026, 5, 30, 18, 28),
      utcOffsetMinutes: 330,
      seconds: 240,
    },
  ]
  render(
    <Calendar
      sessions={sessions}
      rows={[{ book: books[0] }]}
      dates={undefined}
      t={t}
      lang="en"
      details={vi.fn()}
    />,
  )
  const month = screen.getByLabelText<HTMLInputElement>('Reading calendar')
  for (const [value, expected] of [
    ['2026-06', 'Jun 30'],
    ['2026-07', 'Jul 1'],
  ]) {
    fireEvent.change(month, { target: { value } })
    expect(screen.getByRole('article').textContent).toContain(expected)
    expect(screen.getByRole('button').textContent).toContain(books[0].title)
  }
  fireEvent.change(month, { target: { value: '2001-01' } })
  expect(screen.getByText('Nothing planned or read in this month')).toBeTruthy()
  fireEvent.change(month, { target: { value: '' } })
  expect(month.value).toBe(dateKey().slice(0, 7))
})
it('waits for future read dates as well as pauses, and includes today in Next and the picker', async () => {
  const replica = await setup()
  const dates = {
    [books[0].key]: { day: '2099-01-01', paused: false, note: '' },
    [books[1].key]: { day: '2099-01-01', paused: true, note: '' },
    [books[2].key]: { day: dateKey(), paused: false, note: '' },
  }
  expect(isDeferred(dates[books[0].key])).toBe(true)
  expect(isPaused(dates[books[0].key])).toBe(false)
  expect(isDeferred(dates[books[2].key])).toBe(false)
  await replica.updatePreference('reading-lists-v1', () => ({
    queue: books.map((b) => b.key),
    collections: [],
    searches: [],
    dates,
  }))
  const library = render(<TestShelf storage={replica} />)
  await screen.findByText(t('shelf.next') + ' · ' + books[2].title)
  library.unmount()
  render(
    <ReadingQueue
      {...{ replica, books, t }}
      lang="en"
      progress={[]}
      read={vi.fn()}
      details={vi.fn()}
      suggestions={[]}
    />,
  )
  fireEvent.click(await screen.findByText('Choose my next book'))
  expect(document.querySelector('.queue-picker strong')?.textContent).toBe(books[2].title)
  expect(screen.queryByText('Another suggestion')).toBeNull()
})
it('uses an exact local edition when the saved source is unavailable, including offline preparation', async () => {
  const replica = await setup()
  const book = { ...books[1], opds_href: 'https://catalog.test/missing.epub' }
  const prepare = vi.fn()
  const details = vi.fn()
  const choose = vi.fn()
  await replica.updatePreference('reading-lists-v1', () => ({
    queue: [book.key],
    collections: [],
    searches: [],
  }))
  render(
    <ReadingQueue
      {...{ replica, t, prepare, details, choose }}
      lang="en"
      books={[book]}
      progress={[]}
      suggestions={[]}
      canPrepare={() => false}
      read={vi.fn()}
    />,
  )
  fireEvent.click(await screen.findByText('Open your copy'))
  expect(choose).toHaveBeenCalledWith(book.key)
  fireEvent.click(screen.getByText('Open in library'))
  expect(details).toHaveBeenCalledWith(book.key)
  expect(screen.queryByText('Download EPUB')).toBeNull()
  fireEvent.click(screen.getByText('Queue options'))
  fireEvent.click(screen.getByText(t('shelf.prepare')))
  await screen.findByText(book.title + ' · ' + t('Needs file'))
  expect(prepare).not.toHaveBeenCalled()
})

it('says how many books match and brings the library back from an empty result', async () => {
  render(<TestShelf storage={await setup()} />)
  const count = screen.getByText('3 books')
  expect(count.getAttribute('aria-live')).toBe('polite')
  fireEvent.click(screen.getByRole('button', { name: 'Downloaded' }))
  expect(count.textContent).toBe('Showing 2 of 3')
  fireEvent.change(screen.getByLabelText('Search books'), { target: { value: 'missing' } })
  expect(count.textContent).toBe('Showing 0 of 3')
  fireEvent.click(screen.getByRole('button', { name: 'Clear search and filters' }))
  expect(count.textContent).toBe('3 books')
  expect(document.activeElement).toBe(document.querySelector('.book-entry'))
})
it('orders volumes by number', async () => {
  const library = ['Volume 10', 'Volume 2'].map((title, i) => ({ ...books[i], title }))
  render(<TestShelf storage={await setup()} library={library} />)
  expect(Array.from(document.querySelectorAll('.book-entry strong'), (e) => e.textContent)).toEqual(['Volume 2', 'Volume 10'])
})
it('prepares each book once for search and does not sort again for the cover size', async () => {
  const library = Array.from({ length: 500 }, (_, i) => ({ ...books[0], key: i.toString(16).padStart(32, '0'), title: 'Book ' + i }))
  const normalize = vi.spyOn(String.prototype, 'normalize')
  try {
    for (const book of library) shelfQuery('first')(book)
    normalize.mockClear()
    const query = shelfQuery('second')
    for (const book of library) query(book)
    expect(normalize).toHaveBeenCalledTimes(1)
  } finally { normalize.mockRestore() }
  const ratings = new Map<string, number>(), get = vi.spyOn(ratings, 'get')
  render(<TestShelf storage={await setup()} ratings={ratings} order="Rating" />)
  await screen.findByText(t('shelf.lists'))
  expect(get).toHaveBeenCalled()
  get.mockClear()
  fireEvent.change(screen.getByLabelText('Cover size'), { target: { value: '12' } })
  expect(get).not.toHaveBeenCalled()
})
it('keeps the chosen columns and tells an unread book from a started one', () => {
  document.documentElement.lang = 'fr'
  const props = { t: translator('fr'), sort: 'Title' as const, reverse: false, order: vi.fn(), details: vi.fn(), actions: () => null }
  const p = { percent: 0.42, locator: '', client_updated_at: '', document: { content_hash: books[0].key } }
  const rows = books.slice(0, 2).map((book, i) => ({ book, own: book, p: i ? undefined : p }))
  try {
    const first = render(<BookTable {...props} rows={rows} />)
    const [, started, unread] = screen.getAllByRole('row')
    expect(started.textContent).toMatch(/42[\u202f\u00a0]%/)
    expect(unread.textContent).not.toContain('%')
    expect(within(unread).getByText('Non lus')).toBeTruthy()
    fireEvent.click(screen.getByRole('checkbox', { name: 'Année de publication', hidden: true }))
    first.unmount()
    render(<BookTable {...props} rows={rows} />)
    expect(screen.queryByRole('columnheader', { name: 'Année de publication' })).toBeNull()
    expect(screen.getByRole('columnheader', { name: 'Auteur' })).toBeTruthy()
  } finally { document.documentElement.lang = '' }
})
