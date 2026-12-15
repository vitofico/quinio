import { test, expect } from '@playwright/test'
import { readFileSync } from 'node:fs'

const valid = {name: 'fixture.epub', mimeType: 'application/epub+zip', buffer: readFileSync('../app/src/test/resources/reader-pause.epub')}
const invalid = {name: 'damaged.epub', mimeType: 'application/epub+zip', buffer: Buffer.from('bad copy')}
for (const damageFirst of [false, true]) test(`batch import preserves valid books with damaged file first=${damageFirst}`, async ({page}) => {
  await page.goto('/quire/#/library')
  await expect(page.getByRole('button', {name: 'Import EPUB', exact: true})).toBeEnabled()
  const duplicate = {...valid, name: 'duplicate.epub'}
  await page.locator('input[type=file]').setInputFiles(damageFirst ? [invalid, valid, duplicate] : [valid, invalid, duplicate])
  const results = page.getByRole('region', {name: 'Import results'})
  await expect(results.getByText('fixture.epub: Imported', {exact: true})).toBeVisible()
  await expect(results.getByText('duplicate.epub: Already in library', {exact: true})).toBeVisible()
  await expect(results.getByText(/damaged.epub: Import failed/)).toBeVisible()
  await expect(page.locator('.book-entry')).toHaveCount(1)
  await results.getByRole('button', {name: 'Retry unfinished imports'}).click()
  await expect(results.getByText(/damaged.epub: Import failed/)).toBeVisible()
  await expect(results.getByText('fixture.epub: Imported', {exact: true})).toHaveCount(0)
  await expect(page.locator('.book-entry')).toHaveCount(1)
})
