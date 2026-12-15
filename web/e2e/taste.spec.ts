import { test, expect } from '@playwright/test'
import { fileURLToPath } from 'node:url'

test('finish, rate blindly, reopen, clear and opt out of future prompts offline', async ({page}) => {
  const calls: string[] = []
  page.on('request', request => { if (request.url().includes('/library/v1/book-ratings')) calls.push(request.url()) })
  await page.route('**/quire/v1/bootstrap', route => route.fulfill({ json: {
    version: 1, sync: false, ai: false, aiAvailable: false, login: 'none',
  } }))
  await page.setViewportSize({width: 320, height: 800})
  await page.goto('/quire/#/library')
  await expect(page.getByRole('button', {name: 'Import EPUB', exact: true})).toBeEnabled()
  await page.locator('input[type=file]').setInputFiles(fileURLToPath(new URL('../../app/src/test/resources/reader-pause.epub', import.meta.url)))
  const finish = page.getByRole('button', {name: 'Mark finished', exact: true})
  const undo = page.getByRole('button', {name: 'Undo finished', exact: true})
  const question = page.getByText('How much did you like this book?', {exact: false})
  await finish.click()
  await expect(question).toBeVisible()
  await expect(page.getByText('More reading history is needed.')).toHaveCount(0)
  const rating = page.getByRole('button', {name: '4 out of 5'})
  await rating.click()
  await expect(rating).toHaveAttribute('aria-pressed', 'true')
  await page.reload()
  await expect(rating).toHaveAttribute('aria-pressed', 'true')
  await page.getByRole('button', {name: 'Clear rating'}).click()
  await expect(rating).toHaveAttribute('aria-pressed', 'false')
  await undo.click()
  await finish.click()
  await page.getByRole('button', {name: 'Don’t ask again'}).click()
  await expect(question).toHaveCount(0)
  await page.getByRole('link', {name: 'Profile', exact: true}).click()
  await page.getByRole('link', {name: 'My tastes', exact: true}).click()
  await expect(page).toHaveURL(/#\/profile\/tastes$/)
  await expect(page.getByRole('checkbox', {name: 'Ask for my rating when I finish a book'})).not.toBeChecked()
  await expect(page.getByText('Sync my ratings')).toHaveCount(0)
  expect(calls).toEqual([])
})
