import { cleanup, render, screen } from '@testing-library/react'
import { afterEach, expect, it } from 'vitest'
import { translator } from '../language'
import { DataResidency } from './DataResidency'
import SettingsPage from './SettingsPage'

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
