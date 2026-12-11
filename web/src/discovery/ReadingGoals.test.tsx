import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react'
import { afterEach, expect, it, vi } from 'vitest'
import { ReadingGoals } from './ReadingGoals'
import type { Replica } from '../data'

afterEach(cleanup)
it('defaults off, records only an explicit local target and pauses feedback with recording', async () => {
  const setPreference = vi.fn(async () => {})
  const storage = {getPreference: vi.fn(async () => undefined), setPreference} as unknown as Replica
  const props = {storage, seconds: 900, t: (s: string) => s}
  const {rerender} = render(<ReadingGoals {...props} recording />)
  expect(screen.queryByRole('progressbar')).toBeNull()
  await waitFor(() => expect((screen.getByRole('checkbox', {name: 'Use a local minutes target', hidden: true}) as HTMLInputElement).disabled).toBe(false))
  fireEvent.click(screen.getByText('Optional daily reading goal'))
  fireEvent.click(screen.getByRole('checkbox', {name: 'Use a local minutes target'}))
  await screen.findByRole('progressbar', {name: 'Today’s reading goal'})
  expect(setPreference).toHaveBeenCalledWith('reading-goal-minutes', 15)
  rerender(<ReadingGoals {...props} recording={false} />)
  expect(screen.queryByRole('progressbar')).toBeNull()
  expect(screen.getByText('Recording is paused. Your goal waits without marking a missed day.')).toBeTruthy()
})
