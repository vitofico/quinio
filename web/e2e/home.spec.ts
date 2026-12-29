import { expect, test } from '@playwright/test'
import { fileURLToPath } from 'node:url'

const fixture = fileURLToPath(new URL('../../app/src/test/resources/reader-pause.epub', import.meta.url))
test.use({ actionTimeout: 7000 })

test('global search is local until a catalog is chosen and typing never puts terms in the URL', async ({
  page,
}) => {
  const sent: string[] = []
  page.on('request', (req) => {
    if ((req.url() + req.postData()).includes('privatequery')) sent.push(req.url())
  })
  await page.goto('/quire/#/library')
  await expect(page.getByRole('heading', { name: 'Your library' })).toBeVisible()
  await page.keyboard.press('Control+k')
  const dialog = page.getByRole('dialog')
  await dialog.getByRole('searchbox').fill('privatequery')
  await expect(dialog.getByRole('status')).toBeVisible()
  await dialog.getByRole('button', { name: /Search catalog/ }).click()
  await expect(page.locator('.find-book input[type=search]')).toHaveValue('privatequery')
  expect(page.url()).not.toContain('privatequery')
  expect(sent).toEqual([])
  await page.getByRole('link', { name: 'Library', exact: true }).click()
  await page.locator('input[type=file]').setInputFiles(fixture)
  await expect(page.getByRole('heading', { name: 'Reader Pause Fixture' })).toBeVisible()
  await page.getByRole('link', { name: 'Home', exact: true }).click()
  await expect(page.locator('.home-hero')).toContainText('Reader Pause Fixture')
  await page.keyboard.press('Control+k')
  await dialog.getByRole('searchbox').fill('pause reader')
  await page.keyboard.press('Enter')
  await expect(page.getByRole('heading', { name: 'Reader Pause Fixture' })).toBeVisible()
  await expect(dialog).toHaveCount(0)
  // Moving to the book page closes a search that is opened before it.
  await expect(page.locator('.home-hero')).toHaveCount(0)
  await page.keyboard.press('Control+k')
  await dialog.getByRole('searchbox').fill('Settings')
  await page.keyboard.press('Enter')
  await expect(page.getByRole('heading', { name: 'Settings', exact: true })).toBeVisible()
})

test('Home opens by default and a saved Library preference survives a new launch', async ({ page }) => {
  await page.goto('/quire/')
  await expect(page.getByRole('heading', { name: 'Home', exact: true })).toBeVisible()
  await page.goto('/quire/#/settings/appearance')
  const start = page.getByLabel('Start page')
  await expect(start).toHaveValue('home')
  await start.selectOption('library')
  await expect(start).toHaveValue('library')
  await page.goto('/quire/?reopen')
  await expect(page.getByRole('heading', { name: 'Your library' })).toBeVisible()
  await page.goto('/quire/?link#/home')
  await expect(page.getByRole('heading', { name: 'Home', exact: true })).toBeVisible()
})

test('startup preferences respect explicit links, sidebar state and narrow screens', async ({ page }) => {
  await page.goto('/quire/#/settings')
  await page.getByRole('searchbox', { name: 'Search settings' }).fill('theme')
  await expect(page.locator('.topic-index a')).toHaveCount(1)
  await page.locator('.topic-index a').click()
  await page.getByLabel('Start page').selectOption('home')
  await expect(page.getByLabel('Start page')).toHaveValue('home')
  await page.getByRole('button', { name: 'Collapse sidebar' }).click()
  await page.goto('/quire/?launch')
  await expect(page.getByRole('heading', { name: 'Home', exact: true })).toBeVisible()
  await expect(page.getByRole('button', { name: 'Expand sidebar' })).toBeVisible()
  await page.goto('/quire/?explicit#/library')
  await expect(page.getByRole('heading', { name: 'Your library' })).toBeVisible()
  await page.setViewportSize({ width: 320, height: 680 })
  for (const name of ['Home', 'Discover', 'Library', 'Profile', 'Settings']) {
    await page.getByRole('link', { name, exact: true }).first().click()
    await expect(page.locator('main')).toHaveAttribute('data-view', name.toLowerCase())
    await expect(page.getByRole('heading', { level: 1 }).first()).toBeVisible()
    expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(320)
  }
})

test('the last-book preference opens a downloaded edition without overriding explicit routes', async ({
  page,
}) => {
  await page.goto('/quire/#/library')
  await page.locator('input[type=file]').setInputFiles(fixture)
  await page.getByRole('button', { name: 'Read', exact: true }).click()
  await page.getByRole('button', { name: 'Close book', exact: true }).click()
  await page.goto('/quire/#/settings/appearance')
  await page.getByLabel('Start page').selectOption('last')
  await expect(page.getByLabel('Start page')).toHaveValue('last')
  await page.goto('/quire/?last')
  await expect(page.getByRole('region', { name: 'Reader', exact: true })).toBeVisible()
  await page.goto('/quire/?home#/home')
  await expect(page.getByRole('heading', { name: 'Home', exact: true })).toBeVisible()
})

test('word count is computed on demand and visible in the sortable shelf table after reload', async ({
  page,
}) => {
  await page.goto('/quire/#/library')
  await page.locator('input[type=file]').setInputFiles(fixture)
  await page.getByRole('button', { name: 'Count words' }).click()
  await expect(page.locator('.book-duration')).toContainText(/About [0-9,]+ words/)
  await page.getByRole('link', { name: 'Back to library' }).click()
  await page.reload()
  await page.getByRole('button', { name: 'Table', exact: true }).click()
  await page.locator('.shelf-table summary').click()
  for (const name of ['Word count', 'Added on this browser']) {
    await page.getByRole('checkbox', { name }).check()
    await page.getByRole('button', { name }).click()
    await expect(page.getByRole('columnheader', { name })).toHaveAttribute('aria-sort', 'descending')
  }
  await expect(page.locator('.shelf-table tbody tr td').nth(-2)).toHaveText(/[0-9]+/)
})
