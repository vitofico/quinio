import { cleanup, fireEvent, render, screen } from '@testing-library/react'
import { afterEach, expect, it, vi } from 'vitest'
import { translator } from '../language'
import { DataResidency } from './DataResidency'
import SettingsPage from './SettingsPage'
import { ServerBooks } from './Storage'

afterEach(cleanup)

it('groups localized topics and replaces the index when a linked account becomes available', () => {
  const props = {lang: 'it', t: translator('it'), focus: 'account' as const}
  const {rerender} = render(<SettingsPage {...props}>{{appearance: <p />}}</SettingsPage>)
  expect(screen.getByRole('link', {name: 'Aspetto'}).getAttribute('href')).toBe('#/settings/appearance')
  expect(screen.getByText('Tema, sfondo e lingua')).toBeTruthy()
  expect(screen.queryByRole('link', {name: 'Sincronizzazione'})).toBeNull()
  rerender(<SettingsPage {...props}>{{appearance: <p />, account: <p>Accesso</p>}}</SettingsPage>)
  expect(document.activeElement).toBe(screen.getByRole('region', {name: 'Account'}))
  expect(screen.getByRole('link', {name: 'Indietro'}).getAttribute('href')).toBe('#/settings')
  expect(screen.queryByRole('navigation')).toBeNull()
})

it('only links to available sync and AI controls from local storage details', () => {
  const props = {books: [], sync: true, pending: 1, hosting: false, activitySync: false, ai: false, t: translator('en')}
  const {rerender} = render(<DataResidency {...props} syncAvailable={false} aiAvailable={false} />)
  const links = () => screen.getAllByRole('link').map(a => a.getAttribute('href'))
  expect(links()).toEqual(['#/settings/account', '#/profile/statistics'])
  rerender(<DataResidency {...props} syncAvailable aiAvailable />)
  expect(links()).toEqual(['#/settings/account', '#/settings/sync', '#/profile/statistics', '#/settings/ai'])
})

it('reads the server space again when a book is kept or removed, and offers a retry when it cannot', async () => {
  let fail = false, used = 1e6
  const request = vi.fn(async () => fail ? new Response(null, {status: 503})
    : Response.json({max_file_bytes: 1e8, allowance_bytes: 1e9, used_bytes: used}))
  const props = {t: translator('en'), lang: 'en', request, consentReady: true, keep: false, onKeepChange: vi.fn()}
  const {rerender} = render(<ServerBooks {...props} stored={1} />)
  await screen.findByText('1 MB of 1 GB')
  used = 5e6
  rerender(<ServerBooks {...props} stored={2} />)
  await screen.findByText('5 MB of 1 GB')
  fail = true
  rerender(<ServerBooks {...props} stored={3} />)
  await screen.findByRole('alert')
  fail = false
  fireEvent.click(screen.getByRole('button', {name: 'Retry'}))
  await screen.findByText('5 MB of 1 GB')
  expect(screen.queryByRole('alert')).toBeNull()
})
