import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react'
import { afterEach, expect, it, vi } from 'vitest'
import { WantToRead } from './WantToRead'
import type { Replica } from '../data'

afterEach(cleanup)
it('deduplicates ISBN saves outside ownership, and links an imported edition only on request', async () => {
  const setPreference = vi.fn(async () => {})
  let current: unknown[] = []
  const storage = {getPreference: vi.fn(async () => current), updatePreference: async (key: string, edit: (items: unknown[]) => unknown[]) => {
    current = edit(current)
    await (setPreference as (key: string, value: unknown[]) => Promise<void>)(key, current)
    return current
  }} as unknown as Replica
  const props = {storage, metadata: {title: 'A Book', isbn: '9780141036144'}, t: (s: string) => s}
  const {rerender} = render(<WantToRead {...props} books={[]} />)
  await waitFor(() => expect((screen.getByRole('button', {name: 'Save for later'}) as HTMLButtonElement).disabled).toBe(false))
  fireEvent.click(screen.getByRole('button', {name: 'Save for later'}))
  await waitFor(() => expect((screen.getByRole('button', {name: 'Saved for later'}) as HTMLButtonElement).disabled).toBe(true))
  expect(setPreference).toHaveBeenCalledTimes(1)
  const saved = setPreference.mock.calls[0] as unknown as [string, Array<{bookId?: string}>]
  expect(saved[0]).toBe('want-to-read'); expect(saved[1]).toHaveLength(1); expect(saved[1][0].bookId).toBeUndefined()
  rerender(<WantToRead {...props} books={[{id: 'imported', title: 'A Book', isbn: '9780141036144'}]} />)
  fireEvent.click(screen.getByRole('button', {name: 'Link imported edition'}))
  await screen.findByRole('button', {name: 'Open book'})
  expect((setPreference.mock.calls[1] as unknown as [string, Array<{bookId?: string}>])[1][0].bookId).toBe('imported')
})
