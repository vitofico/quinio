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
  fireEvent.click(screen.getByText('Reading goal'))
  fireEvent.click(screen.getByRole('checkbox', {name: 'Use a local minutes target'}))
  await screen.findByRole('progressbar', {name: 'Today’s reading goal'})
  expect(setPreference).toHaveBeenCalledWith('reading-goal-minutes', 15)
  rerender(<ReadingGoals {...props} recording={false} />)
  expect(screen.queryByRole('progressbar')).toBeNull()
  expect(screen.getByText('Recording is paused. Your goal waits without marking a missed day.')).toBeTruthy()
})

it('reverts a rejected target change', async () => {
  const storage = {getPreference: async (key: string) => key === 'reading-goal-minutes' ? 15 : false,
    setPreference: vi.fn().mockRejectedValue(Error())} as unknown as Replica
  render(<ReadingGoals storage={storage} seconds={100} recording t={x => x} />)
  fireEvent.click(screen.getByText('Reading goal'))
  const input = await screen.findByRole('spinbutton')
  fireEvent.change(input, {target:{value:'60'}})
  fireEvent.blur(input)
  await screen.findByRole('alert')
  expect((screen.getByRole('spinbutton') as HTMLInputElement).value).toBe('15')
})

it('starts a weekly goal at a week of reading, and forgets an earlier failure', async () => {
  const setPreference = vi.fn().mockRejectedValueOnce(Error()).mockResolvedValue(undefined)
  const storage = {getPreference: async () => undefined, setPreference} as unknown as Replica
  render(<ReadingGoals storage={storage} seconds={60} weekSeconds={2700} recording t={x => x} />)
  fireEvent.click(screen.getByText('Reading goal'))
  fireEvent.click(screen.getByRole('button', {name:'Weekly'}))
  await screen.findByRole('alert')
  fireEvent.click(screen.getByRole('button', {name:'Weekly'}))
  await waitFor(() => expect(screen.getByRole('button', {name:'Weekly'}).getAttribute('aria-pressed')).toBe('true'))
  expect(screen.queryByRole('alert')).toBeNull()
  const target = screen.getByRole('checkbox', {name:'Use a local minutes target'}) as HTMLInputElement
  await waitFor(() => expect(target.disabled).toBe(false))
  fireEvent.click(target)
  expect((await screen.findByRole('spinbutton', {name:'Minutes per week'}) as HTMLInputElement).value).toBe('105')
  expect(setPreference).toHaveBeenLastCalledWith('weekly-reading-minutes', 105)
  expect(screen.getByText('45 of 105 minutes')).toBeTruthy()
})
