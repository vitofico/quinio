import { expect, test, type Page } from '@playwright/test'
import { readFileSync } from 'node:fs'
import { strFromU8, strToU8, unzipSync, zipSync } from 'fflate'
import { waitForSavedChapter } from './local-replica'

const original = readFileSync(new URL('../../app/src/test/resources/reader-pause.epub', import.meta.url))
const chapter = (text: string, head = '') => '<html xmlns="http://www.w3.org/1999/xhtml"><head>' + head + '</head><body>' + text + '</body></html>'
const button = (page: Page, name: string) => page.getByRole('button', {name, exact: true})
async function open(page: Page, chapters: string[], rtl = false) {
  const files = unzipSync(original)
  chapters.forEach((text, i) => { files['EPUB/part' + (i + 1) + '.xhtml'] = strToU8(text) })
  if (rtl) files['EPUB/package.opf'] = strToU8(strFromU8(files['EPUB/package.opf']).replace('<spine>', '<spine page-progression-direction="rtl">'))
  await page.goto('/quire/#/library')
  await expect(page.getByRole('button', {name:'Import EPUB', exact:true}).first()).toBeEnabled()
  await page.locator('input[type=file]').setInputFiles({
    name: 'controls.epub', mimeType: 'application/epub+zip', buffer: Buffer.from(zipSync(files)),
  })
  await button(page, 'Read').click()
  const frame = page.frameLocator('.qr-frame')
  await expect(frame.locator('body')).toContainText('Alpha')
  return frame
}

test('bad chapters clear old text, retry without advancing and allow a deliberate skip', async ({page}) => {
  const frame = await open(page, [chapter('<p>Alpha</p>'), '<!DOCTYPE html []>' + chapter('<p>Broken</p>'), chapter('<p>Omega</p>')])
  await button(page, 'Next').click()
  await expect(button(page, 'Retry')).toBeVisible()
  await expect(frame.locator('body')).toHaveText('')
  await button(page, 'Retry').click()
  await expect(button(page, 'Skip chapter')).toBeEnabled()
  await button(page, 'Previous chapter').click()
  await expect(frame.locator('body')).toHaveText('Alpha')
  await waitForSavedChapter(page, 'EPUB/part1.xhtml')
  await button(page, 'Next').click()
  await button(page, 'Skip chapter').click()
  await expect(frame.locator('body')).toHaveText('Omega')
  await waitForSavedChapter(page, 'EPUB/part3.xhtml')
  await page.reload()
  await expect(frame.locator('body')).toHaveText('Omega')
})

test('short landscape, focus controls, native disclosures and external link confirmation', async ({page}) => {
  await page.setViewportSize({width:667,height:375})
  const frame = await open(page,[chapter('<p>Alpha</p><details><summary>More info</summary>Expanded</details><a href="https://example.org/book">Source</a>')],true)
  await expect(page.locator('.qr-footer button').first()).toHaveAccessibleName('Next')
  await expect(page.locator('.qr-footer')).toBeInViewport({ratio:1})
  await button(page, 'Hide controls').click()
  await expect(button(page, 'Close book')).toBeHidden()
  await page.keyboard.press('f')
  await expect(button(page, 'Close book')).toBeVisible()
  await frame.locator('summary').focus()
  await page.keyboard.press('Space')
  await expect(frame.locator('details')).toHaveAttribute('open','')
  const link = frame.getByRole('link', {name:'Source'})
  await link.focus()
  await page.keyboard.press('Enter')
  await expect(button(page, 'Cancel')).toBeFocused()
  await page.keyboard.press('Escape')
  await expect(link).toBeFocused()
  await page.keyboard.press('Enter')
  await expect(button(page, 'Cancel')).toBeFocused()
  await button(page, 'Cancel').click()
  await expect(link).toBeFocused()
})

test('narrow search dismisses on success, updates to the latest query and clips past mentions', async ({page}) => {
  await page.setViewportSize({width:360,height:640})
  const frame = await open(page,[chapter('<script>Alpha</script><object>Alpha</object><p>Intro</p>'),chapter('<p>Beta</p>'),chapter('<p>Beta spoiler</p>')])
  await expect(frame.locator('body')).toHaveText('AlphaIntro')
  await button(page,'Find').click()
  const query = page.getByRole('searchbox')
  await query.fill('Alpha')
  await expect(page.locator('.qr-search-results button')).toHaveCount(1)
  await query.fill('Beta')
  await expect(page.locator('.qr-search-results')).not.toContainText('Alpha')
  await expect(page.locator('.qr-search-results button')).toHaveCount(2)
  await page.locator('.qr-search-results button').first().click()
  await expect(page.locator('.qr-panel')).toBeHidden()
  await expect(frame.locator('body')).toHaveText('Beta')
  await button(page,'Find').click()
  await expect(query).toHaveValue('Beta')
  await page.getByLabel('Past mentions').check()
  await expect(page.getByText('No matches',{exact:true})).toBeVisible()
  await expect(page.locator('.qr-panel')).not.toContainText('spoiler')
  await query.fill('Alpha')
  await expect(page.locator('.qr-search-results button')).toHaveCount(1)
})

test('fixed artwork fits once and its font survives zoom then resets on reflow', async ({page}) => {
  await page.setViewportSize({width:360,height:720})
  const head = '<meta name="viewport" content="width=600,height=800"/><style>p{position:absolute;top:10px;font-family:monospace}</style>'
  const frame = await open(page,[chapter('<svg xmlns="http://www.w3.org/2000/svg" width="600" height="800"><rect width="600" height="800" fill="#ddd"/></svg><p>Alpha</p>',head),chapter('<p>Beta</p>')])
  await expect(frame.locator('p')).toHaveCSS('font-family','monospace')
  const size = () => frame.locator('svg').evaluate(node => node.getBoundingClientRect().height)
  await expect.poll(size).toBeCloseTo(480,0)
  await button(page,'Appearance').click()
  await page.getByRole('combobox', {name:'Zoom', exact:true}).selectOption('2')
  await expect.poll(size).toBeCloseTo(960,0)
  await button(page,'Fit page').click()
  await expect.poll(size).toBeCloseTo(480,0)
  await button(page,'Next').click()
  await expect(frame.locator('body')).toHaveText('Beta')
  await expect(frame.locator('html')).not.toHaveAttribute('data-quire-fixed','')
})

test('current section stays visible through scrolling, typography, guide and quiet layout', async ({page}) => {
  await page.setViewportSize({width:1440,height:840})
  const text = '<p>Some prose for a multi-page chapter and text for a passage.</p>'.repeat(90)
  const frame = await open(page,[chapter('<p>Alpha</p>' + text + '<p id="nested">Current line</p>' + text, '<style>body{font-family:monospace}</style>')])
  await button(page,'Contents').click()
  await button(page,'Nested section').click()
  await expect(frame.locator('#nested')).toBeInViewport()
  await button(page,'Appearance').click()
  await page.getByLabel('Page layout').selectOption('scroll')
  await page.getByRole('combobox', {name:'Font', exact:true}).selectOption('publisher')
  await expect(frame.locator('p').first()).toHaveCSS('font-family','monospace')
  await page.getByLabel('Reading guide',{exact:true}).check()
  await expect(page.locator('.qr-guide')).toHaveCSS('pointer-events','none')
  await button(page,'Close panel').click()
  await expect(frame.locator('#nested')).toBeInViewport()
  await button(page,'Hide controls').click()
  await expect(frame.locator('#nested')).toBeInViewport()
  await button(page,'Show controls').click()
  await button(page,'Appearance').click()
  await page.getByLabel('Page layout').selectOption('auto')
  await button(page,'Close panel').click()
  await expect(frame.locator('#nested')).toBeInViewport()
})

test('two tabs merge named bookmarks by ID and reload the surviving edit', async ({page,context}) => {
  await open(page, [chapter('<p>Alpha</p>')])
  const other = await context.newPage()
  await other.goto(page.url())
  await expect(other.frameLocator('.qr-frame').locator('body')).toHaveText('Alpha')
  const add = async (target: Page, name: string) => {
    await button(target, 'Pause & return').click()
    await target.getByRole('textbox',{name:'Bookmark name',exact:true}).fill(name)
    await button(target, 'Add bookmark').click()
  }
  await Promise.all([add(page,'Left'),add(other,'Right')])
  const marks = (target: Page) => target.getByRole('button',{name:/^Go to bookmark /})
  await expect(marks(page)).toHaveCount(2)
  await expect(marks(other)).toHaveCount(2)
  await page.getByRole('textbox',{name:/^Bookmark name .*Left/}).fill('Renamed')
  // A concurrent removal can move the other tab's button between pointer down and up.
  // Activate by keyboard so this exercises two submitted edits even during reflow.
  await Promise.all([
    page.getByRole('button',{name:/^Save name .*Left/}).press('Enter'),
    other.getByRole('button',{name:/^Remove bookmark .*Right/}).press('Enter'),
  ])
  await expect(marks(page)).toHaveCount(1)
  await expect(marks(other)).toHaveAccessibleName(/Renamed/)
  await other.close()
  await page.reload()
  await button(page, 'Pause & return').click()
  await expect(marks(page)).toHaveCount(1)
  await expect(marks(page)).toHaveAccessibleName(/Renamed/)
})
