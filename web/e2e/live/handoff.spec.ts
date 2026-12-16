import { test, expect } from '@playwright/test'
import { resolve } from 'node:path'
test.skip(process.env.QUINIO_LIVE_HANDOFF !== '1', 'Run only against the disposable emulator handoff server.')
test('current browser reads actual offline Android anchors and returns a note and position', async ({page}) => {
  await page.goto('/quire/#/settings/account')
  await page.getByRole('textbox',{name:'Email',exact:true}).fill('handoff@example.invalid')
  await page.getByLabel('Password',{exact:true}).fill(process.env.QUINIO_HANDOFF_PASSWORD!)
  await page.getByRole('button',{name:'Sign in',exact:true}).click()
  await expect(page.getByRole('button',{name:'Sign out',exact:true})).toBeVisible()
  await page.getByRole('link',{name:'Library',exact:true}).click()
  await expect(page.getByRole('heading',{name:'Your library'})).toBeVisible()
  // The actual identical archive is imported; no DTO or server response is synthesized.
  await page.locator('input[type=file]').setInputFiles(resolve('../reader/src/test/resources/highlights/selection.epub'))
  await page.getByRole('button',{name:'Read',exact:true}).click()
  const chapter=page.frameLocator('.qr-frame')
  const target=chapter.locator('#intro')
  await expect(target).toBeInViewport()
  await page.getByRole('button',{name:'Next page',exact:true}).click()
  await expect(target).not.toBeInViewport()
  await page.getByRole('button',{name:'Passages',exact:true}).click()
  await expect(page.getByText('Android offline — café 字',{exact:true})).toBeVisible()
  await page.getByRole('button',{name:'Go to passage',exact:true}).click()
  await expect(target).toBeInViewport()
  await expect(target).toHaveText('This original synthetic book exists only to test selection and highlighting.')
  await page.getByRole('button',{name:'Edit',exact:true}).click()
  await page.getByRole('textbox',{name:'Comment',exact:true}).fill('Web return — café 字')
  await page.getByRole('button',{name:'Save',exact:true}).click()
  await page.getByRole('button',{name:'Contents',exact:true}).click()
  await page.getByRole('button',{name:'Second chapter',exact:true}).click()
  await expect(chapter.locator('body')).toContainText('Second chapter')
  await page.getByRole('button',{name:'Close book',exact:true}).click()
  // Wait on actual server state, including the browser's normal background queue drain.
  await Promise.all([
    expect.poll(() => page.evaluate(async () => {
      const response = await fetch('/sync/v1/highlights?since=0&limit=500', { credentials: 'same-origin' })
      return (await response.json()).items?.[0]?.comment
    })).toBe('Web return — café 字'),
    expect.poll(() => page.evaluate(async () => {
      const response = await fetch('/sync/v1/progress?since=1970-01-01T00:00:00Z', { credentials: 'same-origin' })
      return (await response.json()).items?.[0]?.locator
    })).toContain('chapter-2.xhtml'),
  ])
})
