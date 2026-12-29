import { act, cleanup, fireEvent, render, renderHook, screen, waitFor } from '@testing-library/react'
import { afterEach, expect, it, vi } from 'vitest'
import type { Replica, ShelfBook } from '../data'
import { BookRating, TasteProfile } from './TasteUi'
import { useRatingPrompt, type RatingPrompt } from './useRatingPrompt'
import type { TasteState } from './useTaste'
import { tasteLabels } from './tasteLabels'

afterEach(cleanup)

const book: ShelfBook = {key: 'edition', title: 'The Stars', hasDownload: true, localOnly: true, synced: false}
const prompt = (): RatingPrompt => ({
  enabled: true, saving: false, change: vi.fn(), pending: book.key, finish: vi.fn(), dismiss: vi.fn(),
})
const taste = (): TasteState => ({
  ready: true, busy: false, enabled: false, failed: false,
  setEnabled: vi.fn(async () => {}), rate: vi.fn(async () => {}),
  suggestions: ['next', 'absent'],
  ratings: new Map(),
  estimates: new Map([[book.key, {engagement: 70, appreciation: 85, confidence: 60,
    reasons: ['LONG_SESSIONS', 'CALIBRATED'], calibrationCount: 6, genre: 'SCIENCE', difficulty: 'advanced'}]]),
})

it('asks without revealing estimates and sends only the chosen rating', async () => {
  const state = taste(), ask = prompt()
  render(<BookRating book={book} taste={state} lang="it" prompt={ask} />)
  expect(screen.getByText(/Quanto ti è piaciuto/)).toBeTruthy()
  expect(screen.queryByText(/4,4|Stima locale|Sessioni lunghe/)).toBeNull()
  expect(state.rate).not.toHaveBeenCalled()
  fireEvent.click(screen.getByRole('button', {name: '4 su 5'}))
  await waitFor(() => expect(ask.dismiss).toHaveBeenCalledOnce())
  expect(state.rate).toHaveBeenCalledWith(book.key, 4)
  expect(state.setEnabled).not.toHaveBeenCalled()
})

it('never saves a rating on skip or opt-out', () => {
  const state = taste(), ask = prompt()
  render(<BookRating book={book} taste={state} lang="en" prompt={ask} />)
  fireEvent.click(screen.getByText('Skip'))
  expect(ask.dismiss).toHaveBeenCalledOnce()
  fireEvent.click(screen.getByText('Don’t ask again'))
  expect(ask.change).toHaveBeenCalledWith(false)
  expect(state.rate).not.toHaveBeenCalled()
})

it('keeps the pressed star focused while its rating is saved, and sends it once', async () => {
  let done!: () => void
  const state = {...taste(), rate: vi.fn(() => new Promise<void>(resolve => { done = resolve }))}
  render(<BookRating book={book} taste={state} lang="en" />)
  const star = screen.getByRole('button', {name: tasteLabels('en')('score').replace('{n}', '4')})
  star.focus()
  fireEvent.click(star)
  expect(star.getAttribute('aria-disabled')).toBe('true')
  expect((star as HTMLButtonElement).disabled).toBe(false)
  fireEvent.click(star)
  expect(state.rate).toHaveBeenCalledOnce()
  await act(async () => done())
  expect(star.getAttribute('aria-disabled')).toBe('false')
  expect(document.activeElement).toBe(star)
})

it('keeps the estimate distinct and lets the reader clear stars', async () => {
  const state = {...taste(), ratings: new Map([[book.key, 3]])}
  render(<BookRating book={book} taste={state} lang="en" />)
  expect(screen.getByRole('button', {name: '3 out of 5'}).getAttribute('aria-pressed')).toBe('true')
  expect(screen.getByText(/Local estimate/).textContent).toContain('4.4/5')
  expect(screen.getByText('60/100')).toBeTruthy()
  expect(screen.getByText('Long reading sessions')).toBeTruthy()
  await act(async () => { fireEvent.click(screen.getByRole('button', {name: 'Clear rating'})) })
  expect(state.rate).toHaveBeenCalledWith(book.key, null)
})

it('lets the reader retry a failed local rating without dismissing the prompt', async () => {
  const state = {...taste(), rate: vi.fn(async () => { throw new Error('disk') })}, ask = prompt()
  render(<BookRating book={book} taste={state} lang="en" prompt={ask} />)
  fireEvent.click(screen.getByRole('button', {name: '5 out of 5'}))
  expect(await screen.findByRole('alert')).toBeTruthy()
  expect(ask.dismiss).not.toHaveBeenCalled()
})

it('uses only library books for stats, links to suggestions, and requires separate sync opt-in', () => {
  const ask = prompt(), open = vi.fn()
  const state = {...taste(), ratings: new Map([[book.key, 4], ['absent', 2]])}
  const books = [book, {...book, key: 'next', title: 'A new book'}]
  const props = {taste: state, lang: 'en', books, prompt: ask, open}
  const view = render(<TasteProfile {...props} syncAvailable={false} />)
  expect(screen.queryByText('Sync my ratings')).toBeNull()
  expect(screen.getAllByText('4/5')).toHaveLength(2)
  expect(screen.queryByText('A new book')).toBeNull()
  view.rerender(<TasteProfile {...props} recommendations syncAvailable={false} />)
  fireEvent.click(screen.getByText('A new book'))
  expect(open).toHaveBeenCalledWith('next')
  view.rerender(<TasteProfile {...props} syncAvailable />)
  const control = screen.getByRole('checkbox', {name: 'Sync my ratings'}) as HTMLInputElement
  expect(control.checked).toBe(false)
  expect(screen.getByText(/AI recommendations/)).toBeTruthy()
  expect(state.setEnabled).not.toHaveBeenCalled()
  fireEvent.click(control)
  expect(state.setEnabled).toHaveBeenCalledWith(true)
  expect(ask.change).not.toHaveBeenCalled()
})

it('starts prompting by default and respects the library preference on reload', async () => {
  const saved = new Map<string, boolean>()
  const storage = {
    getPreference: async (name: string) => saved.get(name),
    setPreference: async (name: string, value: boolean) => { saved.set(name, value) },
  } as unknown as Replica
  const report = vi.fn()
  const hook = () => renderHook(() => useRatingPrompt(storage, report))
  const first = hook()
  await waitFor(() => expect(first.result.current.enabled).toBe(true))
  act(() => first.result.current.finish(book.key))
  expect(first.result.current.pending).toBe(book.key)
  await act(() => first.result.current.change(false))
  first.unmount()
  const second = hook()
  await waitFor(() => expect(second.result.current.enabled).toBe(false))
  act(() => second.result.current.finish(book.key))
  expect(second.result.current.pending).toBeFalsy()
  await act(() => second.result.current.change(true))
  expect(second.result.current.pending).toBeFalsy()
})

it('labels each star in all five locales', () => {
  for (const lang of ['en', 'es', 'it', 'fr', 'de']) {
    expect(tasteLabels(lang)('score')).toMatch(/\{n\}.*5/)
  }
})
