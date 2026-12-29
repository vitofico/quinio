import { cleanup, fireEvent, render, screen } from '@testing-library/react'
import { lazy, Suspense } from 'react'
import { afterEach, expect, it, vi } from 'vitest'
import { ErrorBoundary } from './ErrorBoundary'

afterEach(() => {
  cleanup()
  vi.restoreAllMocks()
  location.hash = ''
})
const t = (key: string) => key

it('holds an error without a message instead of showing the broken page again', () => {
  vi.spyOn(console, 'error').mockImplementation(() => {})
  let broken = true
  function Page() {
    if (broken) throw new Error('')
    return <p>Library</p>
  }
  render(<ErrorBoundary t={t}><Page /></ErrorBoundary>)
  expect(screen.getByRole('alert').textContent).toContain('This page could not be shown.')
  broken = false
  fireEvent.click(screen.getByRole('link', { name: 'Back to library' }))
  expect(screen.getByText('Library')).toBeTruthy()
  expect(location.hash).toBe('#/library')
})

it('offers a reload when a part of the app could not be loaded', async () => {
  vi.spyOn(console, 'error').mockImplementation(() => {})
  const Page = lazy(() => Promise.reject(new TypeError('Failed to fetch')))
  render(<ErrorBoundary t={t}><Suspense><Page /></Suspense></ErrorBoundary>)
  expect(await screen.findByRole('button', { name: 'Reload' })).toBeTruthy()
})
