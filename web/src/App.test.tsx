import 'fake-indexeddb/auto'
import { act, cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import type { AccountState } from './account'
import App from './App'
import * as catalogs from './books/opds'
import { openReplica, type LocalBook, type Replica } from './data'

const state = vi.hoisted(() => ({ account: {} as unknown, choosePdfs: vi.fn(async () => undefined as string | undefined) }))
vi.mock('./account', async (original) => ({ ...(await original<object>()), useAccount: () => state.account }))
vi.mock('./Conversions', async (original) => ({
  ...(await original<object>()),
  useConversions: () => ({ items: [], limits: undefined, offered: true, choose: state.choosePdfs, queue: undefined }),
}))
vi.mock('./books/import', async (original) => ({
  ...(await original<object>()),
  importBook: vi.fn(async () => ({ key: 'imported', status: 'imported', record: { key: 'imported' } })),
}))
vi.mock('./books/opds', async (original) => ({ ...(await original<object>()) }))

const replicas: Replica[] = []
async function library(books: Partial<LocalBook>[] = [], catalogUrl: string | null = null) {
  const namespace = crypto.randomUUID()
  const replica = await openReplica(namespace)
  replicas.push(replica)
  for (const book of books) await replica.putBook({ authors: [], title: book.key, content_hash: book.key, ...book } as LocalBook)
  state.account = {
    active: { namespace, mode: 'local', remembered: false }, bootstrap: { login: 'none', catalogUrl },
    status: 'ready', online: true, retained: [],
  } as unknown as AccountState
  return replica
}

beforeEach(() => {
  window.matchMedia = ((media: string) => ({ matches: false, media, addEventListener() {}, removeEventListener() {} })) as unknown as typeof window.matchMedia
  window.scrollTo = () => {}
  window.ResizeObserver = class { observe() {} unobserve() {} disconnect() {} } as unknown as typeof ResizeObserver
  Element.prototype.scrollIntoView = () => {}
})
afterEach(() => {
  cleanup()
  for (const replica of replicas.splice(0)) replica.close()
  vi.restoreAllMocks()
  vi.useRealTimers()
  location.hash = ''
})
const picker = () => document.querySelector<HTMLInputElement>('input[type=file]')
const page = () => screen.getByRole('main')

it('says that the library is opening only when the start takes long', async () => {
  await library()
  state.account = { ...(state.account as object), status: 'loading' }
  vi.useFakeTimers()
  render(<App />)
  act(() => { vi.advanceTimersByTime(900) })
  expect(screen.getByRole('status').textContent).toBe('')
  act(() => { vi.advanceTimersByTime(200) })
  expect(screen.getByRole('status').textContent).toBe('Opening library…')
  // Screen readers say nothing from inside a busy region.
  expect(screen.getByRole('status').closest('[aria-busy="true"]')).toBeNull()
})

it('keeps the drop outline while a dragged file crosses the page', async () => {
  await library()
  render(<App />)
  await waitFor(() => expect(picker()).toBeTruthy())
  const leave = (relatedTarget: Element | null) =>
    fireEvent(page(), new MouseEvent('dragleave', { bubbles: true, relatedTarget }))
  fireEvent.dragOver(page(), { dataTransfer: { types: ['Files'] } })
  expect(page().className).toContain('drop-zone')
  leave(page().querySelector('a'))
  expect(page().className).toContain('drop-zone')
  leave(null)
  expect(page().className).not.toContain('drop-zone')
})

it('replaces the loading line when a book cannot be opened, and dismisses the notice', async () => {
  await library([{ key: 'lost' }])
  location.hash = '#/read/lost'
  render(<App />)
  await screen.findByText('This book could not be opened.')
  expect(screen.queryByText('Opening book…')).toBeNull()
  expect(screen.getByRole('button', { name: 'Open your copy' })).toBeTruthy()
  const notice = await screen.findByText('Open your copy to read this book.')
  fireEvent.click(screen.getByRole('button', { name: 'Dismiss' }))
  expect(notice.isConnected).toBe(true)
  expect(notice.textContent).toBe('')
  expect(document.activeElement).toBe(page())
  fireEvent.click(screen.getByRole('button', { name: 'Try again' }))
  await waitFor(() => expect(notice.textContent).toBe('Open your copy to read this book.'))
})

it('ends on the shelf, where PDFs wait, when a PDF comes with an EPUB', async () => {
  await library()
  location.hash = '#/profile'
  render(<App />)
  await waitFor(() => expect(picker()).toBeTruthy())
  const epub = new File(['epub'], 'Dune.epub'), pdf = new File(['pdf'], 'Notes.pdf', { type: 'application/pdf' })
  fireEvent.change(picker()!, { target: { files: [epub, pdf] } })
  await waitFor(() => expect(location.hash).toBe('#/library'))
  expect(state.choosePdfs).toHaveBeenCalledWith([pdf], expect.anything())
  fireEvent.change(picker()!, { target: { files: [epub] } })
  await waitFor(() => expect(location.hash).toBe('#/book/imported'))
})

it('names PDFs on the home page when the server converts them', async () => {
  await library()
  render(<App />)
  expect(await within(await screen.findByRole('main')).findByRole('button', { name: 'Import EPUB or PDF' })).toBeTruthy()
})

it('asks the catalog once for each missing cover, without starting over when one is stored', async () => {
  const signals: AbortSignal[] = []
  const coverOf = vi.fn(async (title: string, _href: string, signal: AbortSignal) => {
    signals.push(signal)
    // Long enough for the cover stored before this one to reach the page.
    await new Promise((resolve) => setTimeout(resolve, 40))
    expect(signal.aborted, title).toBe(false)
    return new Blob([title], { type: 'image/png' })
  })
  vi.spyOn(catalogs, 'makeCatalogClient').mockReturnValue({ coverOf } as unknown as ReturnType<typeof catalogs.makeCatalogClient>)
  const replica = await library(['a', 'b', 'c'].map((key) => ({ key, opds_href: 'https://books.example.org/' + key })), 'https://books.example.org/opds')
  location.hash = '#/library'
  render(<App />)
  await waitFor(async () => {
    expect((await replica.snapshot()).books.filter((b) => b.cover instanceof Blob)).toHaveLength(3)
  }, { timeout: 3000 })
  expect(coverOf).toHaveBeenCalledTimes(3)
  // A book that arrives later gets its turn too.
  await act(() => replica.putBook({ key: 'd', content_hash: 'd', title: 'd', authors: [], opds_href: 'https://books.example.org/d' } as unknown as LocalBook))
  await waitFor(() => expect(coverOf).toHaveBeenCalledTimes(4))
  await waitFor(async () => expect((await replica.snapshot()).books.every((b) => b.cover instanceof Blob)).toBe(true))
})

it('names the open settings topic in the page title', async () => {
  await library()
  location.hash = '#/settings/storage'
  render(<App />)
  await waitFor(() => expect(document.title).toBe('Quinio · Storage and offline · Settings'))
  act(() => { location.hash = '#/settings/reading' })
  await waitFor(() => expect(document.title).toBe('Quinio · Reading · Settings'))
  act(() => { location.hash = '#/settings' })
  await waitFor(() => expect(document.title).toBe('Quinio · Settings'))
  act(() => { location.hash = '#/library' })
  await waitFor(() => expect(document.title).toBe('Quinio · Library'))
})

it('says anywhere in the app that an update waits, without reloading, until it is dismissed', async () => {
  await library()
  const registration = { active: {}, waiting: null as object | null }
  const worker = Object.assign(new EventTarget(), { getRegistration: async () => registration })
  Object.defineProperty(navigator, 'serviceWorker', { configurable: true, value: worker })
  try {
    render(<App />)
    await waitFor(() => expect(picker()).toBeTruthy())
    const hint = 'An update is ready. Close all Quinio tabs and reopen to use it.'
    expect(screen.queryByText(hint)).toBeNull()
    registration.waiting = {}
    act(() => { window.dispatchEvent(new Event('quire-offline-status')) })
    const line = await screen.findByText(hint)
    fireEvent.click(within(line).getByRole('button', { name: 'Dismiss' }))
    expect(screen.queryByText(hint)).toBeNull()
    expect(page()).toBe(document.activeElement)
  } finally { Reflect.deleteProperty(navigator, 'serviceWorker') }
})
