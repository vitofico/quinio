import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { GuestImport, GuestPrompt } from './GuestImport'
import { openReplica, type Replica } from './data'
import { translator } from './language'

vi.mock('./data', () => ({openReplica: vi.fn()}))
afterEach(cleanup)
const book = (key: string) => ({key, content_hash: key, title: key, hasDownload: true, authors: []})
describe('guest library transfer', () => {
  it('previews multiple books, protects existing reading data and retries only unfinished copies', async () => {
    const books = [book('existing'), book('new'), book('bad')]
    const guest = {snapshot: vi.fn(async () => ({books, progress: books.map(b => ({document: {content_hash: b.key}})),
      highlights: []})), getEpub: vi.fn(async () => new Blob(['epub'])), close: vi.fn()}
    vi.mocked(openReplica).mockResolvedValue(guest as unknown as Replica)
    let refuse = true
    const putBook = vi.fn(async (value: {key: string}) => { if (value.key === 'bad' && refuse) throw new Error('Try again') })
    const destination = {snapshot: vi.fn(async () => ({books: [{...book('existing'), hasDownload: false}]})), putBook} as unknown as Replica
    render(<GuestImport destination={destination} t={s => s} />)
    fireEvent.click(screen.getByText('Copy local books to this account'))
    await screen.findByText(/Already in account: copy missing file only/)
    fireEvent.click(screen.getByRole('checkbox', {name: 'Include progress and passages for new books'}))
    fireEvent.click(screen.getByRole('button', {name: 'Copy selected books'}))
    await screen.findByText('bad: Try again')
    const existing = putBook.mock.calls.find(args => args[0].key === 'existing') as unknown as [unknown, Blob, {reading?: unknown}]
    const added = putBook.mock.calls.find(args => args[0].key === 'new') as unknown as [unknown, Blob, {reading?: unknown}]
    expect(existing[2].reading).toBeUndefined()
    expect(added[2].reading).toBeDefined()
    expect((screen.getByRole('checkbox', {name: 'existing'}) as HTMLInputElement).checked).toBe(false)
    expect((screen.getByRole('checkbox', {name: 'bad'}) as HTMLInputElement).checked).toBe(true)
    refuse = false
    fireEvent.click(screen.getByRole('button', {name: 'Copy selected books'}))
    await waitFor(() => expect(putBook).toHaveBeenCalledTimes(4))
    expect(putBook.mock.calls.map(args => args[0].key)).toEqual(['existing', 'new', 'bad', 'bad'])
    expect(guest.close).toHaveBeenCalledTimes(3)
  })

  it('reads the account once for a copy of several books and still skips one it has', async () => {
    const books = [book('a'), {...book('b'), metadata_id: 'same'}, {...book('c'), metadata_id: 'same'}, book('here')]
    vi.mocked(openReplica).mockResolvedValue({snapshot: async () => ({books, progress: [], highlights: []}),
      getEpub: async () => new Blob(['epub']), close() {}} as unknown as Replica)
    const snapshot = vi.fn(async () => ({books: [book('here')]})), putBook = vi.fn()
    render(<GuestImport destination={{snapshot, putBook} as unknown as Replica} t={s => s} />)
    fireEvent.click(screen.getByText('Copy local books to this account'))
    await screen.findByRole('checkbox', {name: 'here'})
    snapshot.mockClear()
    fireEvent.click(screen.getByRole('button', {name: 'Copy selected books'}))
    await screen.findByText('here: Already in library')
    // Two local books with one identifier: the first copy counts for the second.
    expect(screen.getByText('c: Different edition skipped')).toBeTruthy()
    expect(putBook.mock.calls.map(args => args[0].key)).toEqual(['a', 'b'])
    expect(snapshot).toHaveBeenCalledOnce()
  })

  it('counts the books it offers and explains a full disk in the reader’s language', async () => {
    const books = ['a', 'b', 'c'].map(book)
    vi.mocked(openReplica).mockResolvedValue({snapshot: async () => ({books, progress: [], highlights: []}),
      getEpub: async () => new Blob(['epub']), close() {}} as unknown as Replica)
    const destination = {getPreference: async () => undefined, snapshot: async () => ({books: []}),
      putBook: async () => { throw new DOMException('Quota exceeded', 'QuotaExceededError') }} as unknown as Replica
    render(<GuestPrompt destination={destination} t={translator('it')} />)
    await screen.findByText('3 libri su questo dispositivo possono essere copiati nel tuo account.')
    fireEvent.click(screen.getByRole('button', {name: 'Copia libri locali in questo account'}))
    fireEvent.click(await screen.findByRole('button', {name: translator('it')('Copy selected books')}))
    await screen.findByText('a: Spazio esaurito. Libera spazio prima di riprovare.')
  })
})
