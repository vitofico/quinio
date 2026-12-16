import { execFile } from 'node:child_process'
import { writeFile } from 'node:fs/promises'
import { promisify } from 'node:util'
import { expect, test, type Page } from '@playwright/test'
import { crc32, deflateSync } from 'node:zlib'
import { strToU8, zipSync } from 'fflate'

// Decide eligibility before Playwright starts a browser or creates a page.
test.skip(({ browserName }) => browserName !== 'chromium', 'Chromium provides the reference scale and timing environment.')

test.beforeEach(async ({ context }) => {
  await context.route('**/quire/v1/bootstrap', route => route.fulfill({ json: {
    version: 1, sync: false, ai: false, aiAvailable: false, login: 'none',
    password: false, oidc: false, catalogUrl: null, accountManagement: null,
  } }))
})

test.use({ serviceWorkers: 'block' })

const bookCount = 1500
const passageCount = 5000
const budgets = { coldShelfMs: 1500, shelfSearchMs: 500, passageSearchMs: 900, scrollP95Ms: 55, firstChapterMs: 3500, epubHeapDeltaMiB: 150 }

async function seedShelf(seed: Page, bookCount: number, passageCount: number) {
  await seed.goto('/quire/#/library')
  await expect(seed.getByRole('button', { name: 'Import EPUB' })).toBeEnabled()
  await seed.evaluate(async ({ bookCount, passageCount }) => {
    const db = await new Promise<IDBDatabase>((resolve, reject) => {
      const request = indexedDB.open(`quire-web:${JSON.stringify([location.origin, 'local', ''])}`)
      request.onsuccess = () => resolve(request.result)
      request.onerror = () => reject(request.error)
    })
    const tx = db.transaction(['books', 'localProgress', 'localHighlights'], 'readwrite')
    const completed = new Promise<void>((resolve, reject) => {
      tx.oncomplete = () => resolve()
      tx.onabort = () => reject(tx.error)
    })
    const books = tx.objectStore('books')
    const progress = tx.objectStore('localProgress')
    const highlights = tx.objectStore('localHighlights')
    const keys = Array.from({ length: bookCount }, (_, index) => index.toString(16).padStart(64, '0'))
    for (let index = 0; index < bookCount; index++) {
      const key = keys[index]
      const title = `Bench volume ${String(index).padStart(4,'0')}`
      const document = { content_hash: key }
      books.put({ book: { key, content_hash: key, title, authors: [`Writer ${index % 105}`] }, localOnly: false }, key)
      if (index % 2 === 0) progress.put({ document, percent: .2, locator: '{}', client_updated_at: '2026-01-01T00:00:00Z' }, key)
    }
    for (let index = 0; index < passageCount; index++) {
      const id = String(index)
      const content_hash = keys[index % bookCount]
      highlights.put({
        id, document: { content_hash }, locator: '{}', colour: 'YELLOW',
        text: `A representative passage for full-text search. ${'With a line or two of excerpted prose. '.repeat(4)}`,
        book_title: `Bench volume ${index % bookCount}`, book_author: 'Writer',
        created_at: index, updated_at: index,
        comment: index === passageCount - 1 ? 'singleton-search-note' : `Reading note ${index}`,
      }, id)
    }
    await completed
    db.close()
  }, { bookCount, passageCount })
}

test('a 10,000-book shelf reaches every page and returns keyboard focus to the selected book', async ({page: seed, context}) => {
  await seedShelf(seed, 10000, 0)
  const page = await context.newPage()
  await seed.close()
  await page.setViewportSize({width: 390, height: 844})
  await page.goto('/quire/#/library')
  const entries = page.locator('.book-entry')
  const pages = page.getByRole('combobox', {name: 'Library pages'}).first()
  await expect(entries).toHaveCount(250)
  await expect(pages.locator('option')).toHaveCount(40)
  await page.getByRole('button', {name: 'Next page'}).first().press('Enter')
  await expect(entries.first()).toBeFocused()
  await expect(pages).toHaveValue('250')
  await pages.focus()
  // macOS opens a system popup with the arrow keys. Exercise the same
  // sequence of committed changes there without relying on native menus.
  for (const [key, offset] of [['ArrowDown', '500'], ['ArrowDown', '750'], ['ArrowUp', '500']]) {
    if (process.platform === 'darwin') await pages.selectOption(offset)
    else await page.keyboard.press(key)
    await expect(pages).toHaveValue(offset)
    await expect(pages).toBeFocused()
  }
  await pages.selectOption('9750')
  await expect(pages).toBeFocused()
  await expect(page.getByRole('button', {name: 'Next page'}).first()).toBeDisabled()
  const key = await entries.last().getAttribute('data-book-key')
  await entries.last().press('Enter')
  await expect(page).toHaveURL(/#\/book\//)
  await page.goBack()
  await expect(pages).toHaveValue('9750')
  await expect(entries.last()).toHaveAttribute('data-book-key', key!)
  await expect(entries.last()).toBeFocused()
  const search = page.getByRole('searchbox', {name: 'Search books'})
  await search.fill('Bench volume 0000')
  await expect(entries).toHaveCount(1)
  await expect(entries.first()).toContainText('Bench volume 0000')
  await search.clear()
  await expect(pages).toHaveValue('0')
  await page.getByRole('navigation', {name: 'Library pages'}).first().getByRole('button', {name: 'Show all'}).click()
  await expect(entries).toHaveCount(10000, {timeout: 20000})
  expect(await entries.evaluateAll(nodes => new Set(nodes.map(n => n.getAttribute('data-book-key'))).size)).toBe(10000)
})

test('cold shelf, long-shelf scrolling and search on a 1,500-book, 5,000-passage replica', async ({ page: seed, context }) => {
  await seedShelf(seed, bookCount, passageCount)
  const page = await context.newPage()
  await seed.close()
  const cdp = await context.newCDPSession(page)
  await cdp.send('Network.enable')
  await cdp.send('Network.setCacheDisabled', { cacheDisabled: true })
  await page.goto('/quire/#/library')
  await expect(page.locator('.book-entry')).toHaveCount(bookCount)
  const coldShelfMs = await page.evaluate(() => performance.now())

  const scrollP95Ms = await page.evaluate(async () => {
    const samples: number[] = []
    let previous = await new Promise<number>(requestAnimationFrame)
    for (let i = 0; i < 30; i++) {
      window.scrollBy(0, window.innerHeight * 0.75)
      const next = await new Promise<number>(requestAnimationFrame)
      samples.push(next - previous)
      previous = next
    }
    window.scrollTo(0, 0)
    return samples.sort((a, b) => a - b)[Math.ceil(samples.length * .95) - 1]
  })

  const search = page.getByRole('searchbox', { name: 'Search books' })
  const shelfSearchStart = await page.evaluate(() => performance.now())
  await search.fill('Bench volume 1499')
  await expect(page.locator('.book-entry')).toHaveCount(1)
  const shelfSearchMs = await page.evaluate(start => performance.now() - start, shelfSearchStart)

  await page.goto('/quire/#/highlights')
  const passages = page.getByRole('searchbox', { name: 'Search passages or comments' })
  await expect(page.locator('.quote-group')).toHaveCount(bookCount)
  await expect(page.locator('.quote')).toHaveCount(0)
  await page.getByRole('button', { name: 'Expand all', exact: true }).click()
  await expect(page.locator('.quote')).toHaveCount(passageCount)
  const passageSearchStart = await page.evaluate(() => performance.now())
  await passages.fill('singleton-search-note')
  await expect(page.locator('.quote')).toHaveCount(1)
  const passageSearchMs = await page.evaluate(start => performance.now() - start, passageSearchStart)

  const metrics = { coldShelfMs, shelfSearchMs, passageSearchMs, scrollP95Ms }
  console.log('Quinio shelf benchmark', JSON.stringify(metrics))
  for (const [name, value] of Object.entries(metrics)) expect(value, name).toBeLessThan(budgets[name as keyof typeof budgets])
})

function image() {
  const dimension = 1024
  const scanlines = Buffer.alloc((dimension + 1) * dimension)
  let state = 0x1234abcd
  for (let y = 0; y < dimension; y++) {
    for (let x = 1; x <= dimension; x++) {
      state ^= state << 13
      state ^= state >>> 17
      state ^= state << 5
      scanlines[y * (dimension + 1) + x] = state & 0xff
    }
  }
  function chunk(type: string, bytes: Buffer) {
    const length = Buffer.alloc(4)
    length.writeUInt32BE(bytes.length)
    const data = Buffer.concat([Buffer.from(type), bytes])
    const checksum = Buffer.alloc(4)
    checksum.writeUInt32BE(crc32(data))
    return Buffer.concat([length, data, checksum])
  }
  const layout = Buffer.alloc(13)
  layout.writeUInt32BE(dimension)
  layout.writeUInt32BE(dimension, 4)
  layout[8] = 8
  return Buffer.concat([Buffer.from([137, 80, 78, 71, 13, 10, 26, 10]), chunk('IHDR', layout),
    chunk('IDAT', deflateSync(scanlines)), chunk('IEND', Buffer.alloc(0))])
}

function largeEpub() {
  const cover = image()
  const parts: Record<string, Uint8Array> = {
    'META-INF/container.xml': strToU8('<container xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="book.opf"/></rootfiles></container>'),
  }
  const manifest: string[] = []
  const spine: string[] = []
  for (let index = 0; index < 32; index++) {
    parts[`page${index}.png`] = cover
    parts[`chapter${index}.xhtml`] = strToU8(`<html xmlns="http://www.w3.org/1999/xhtml"><head><title>Bench chapter ${index + 1}</title></head><body><h1>Bench chapter ${index + 1}</h1><img src="page${index}.png" alt="Scanned test page"/></body></html>`)
    manifest.push(`<item id="i${index}" href="page${index}.png" media-type="image/png"/><item id="c${index}" href="chapter${index}.xhtml" media-type="application/xhtml+xml"/>`)
    spine.push(`<itemref idref="c${index}"/>`)
  }
  parts['book.opf'] = strToU8(`<package xmlns="http://www.idpf.org/2007/opf" xmlns:dc="http://purl.org/dc/elements/1.1/" unique-identifier="id"><metadata><dc:title>Large benchmark edition</dc:title><dc:identifier id="id">urn:uuid:51812586-c727-4e8e-889f-8d9a575f8ae2</dc:identifier></metadata><manifest>${manifest.join('')}</manifest><spine>${spine.join('')}</spine></package>`)
  return Buffer.from(zipSync(parts, { level: 0 }))
}

test('opens the first illustrated chapter of a 32 MiB EPUB within time and heap budgets', async ({ context, page }, testInfo) => {
  test.skip(process.platform === 'win32', 'The reference memory check uses Chromium DevTools and POSIX process RSS.')
  const epub = largeEpub()
  expect(epub.byteLength).toBeGreaterThan(32 * 1024 * 1024)
  await page.goto('/quire/#/library')
  // Buffer uploads via the automation protocol add hundreds of MiB to
  // Chromium RSS. Use the same on-disk input as a real file picker.
  const path = testInfo.outputPath('large-benchmark.epub')
  await writeFile(path, epub)
  const browserSession = await context.browser()!.newBrowserCDPSession()
  const run = promisify(execFile)
  const processRss = async () => {
    const info = await browserSession.send('SystemInfo.getProcessInfo')
    const ids = [...new Set(info.processInfo.map(item => item.id))]
    const {stdout} = await run('ps', ['-o', 'rss=', '-p', ids.join(',')], {encoding: 'utf8'})
    return stdout.trim().split(/\s+/).reduce((sum, value) => sum + Number(value) * 1024, 0)
  }
  const initialRss = await processRss()
  const rssSamples: Promise<number>[] = []
  let rssError: unknown
  const monitor = setInterval(() => rssSamples.push(processRss().catch(error => { rssError ??= error; return initialRss })), 100)
  try {
    await page.locator('input[type=file]').setInputFiles(path)
    await expect(page.getByRole('heading', { name: 'Large benchmark edition' })).toBeVisible()
    const session = await context.newCDPSession(page)
    const used = async () => {
      await session.send('HeapProfiler.collectGarbage')
      const heap = await session.send('Runtime.getHeapUsage') as { usedSize: number; backingStorageSize: number }
      return heap.usedSize + heap.backingStorageSize
    }
    const baseline = await used()
    const beforeRead = await processRss()
    const readIndex = rssSamples.length
    const start = await page.evaluate(() => performance.now())
    await page.getByRole('button', { name: 'Read', exact: true }).click()
    const chapter = page.frameLocator('.qr-frame')
    await expect(chapter.getByRole('heading', { name: 'Bench chapter 1' })).toBeVisible()
    await chapter.getByRole('img', { name: 'Scanned test page' }).evaluate(image => (image as HTMLImageElement).decode())
    const firstChapterMs = await page.evaluate(value => performance.now() - value, start)
    const epubHeapDeltaMiB = (await used() - baseline) / (1024 * 1024)
    await context.setOffline(true)
    await page.getByRole('button', {name: 'Contents', exact: true}).click()
    await page.getByRole('button', {name: 'Chapter 32', exact: true}).click()
    await expect(chapter.getByRole('heading', {name: 'Bench chapter 32'})).toBeVisible()
    await chapter.getByRole('img', {name: 'Scanned test page'}).evaluate(image => (image as HTMLImageElement).decode())
    clearInterval(monitor)
    const samples = await Promise.all(rssSamples)
    const importPeak = Math.max(initialRss, beforeRead, ...samples.slice(0, readIndex))
    const readerPeak = Math.max(beforeRead, await processRss(), ...samples.slice(readIndex))
    const peakRss = Math.max(importPeak, readerPeak)
    if (rssError) throw rssError
    await page.getByRole('button', {name: 'Close book', exact: true}).click()
    await used()
    const retainedRss = await processRss()
    console.log('Quinio EPUB benchmark', JSON.stringify({ epubMiB: epub.length / (1024 * 1024), firstChapterMs, epubHeapDeltaMiB,
      importPeakDeltaMiB: (importPeak - initialRss) / 1048576,
      readerPeakDeltaMiB: (readerPeak - beforeRead) / 1048576,
      peakBrowserProcessRssDeltaMiB: (peakRss - initialRss) / 1048576,
      afterCloseBrowserProcessRssDeltaMiB: (retainedRss - initialRss) / 1048576,
      rssSamples: rssSamples.length,
    }))
    expect(firstChapterMs).toBeLessThan(budgets.firstChapterMs)
    expect(epubHeapDeltaMiB).toBeLessThan(budgets.epubHeapDeltaMiB)
  } finally { clearInterval(monitor); await Promise.allSettled(rssSamples); await browserSession.detach() }
})
