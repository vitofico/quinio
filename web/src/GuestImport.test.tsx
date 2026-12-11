import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { GuestImport } from './GuestImport'
import { openReplica, type Replica } from './data'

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
})
