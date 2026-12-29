import { readingSyncFixture } from './readingSyncFixture'
import { expect, test, type BrowserContext, type Page } from '@playwright/test'
import { createHash } from 'node:crypto'
import { strToU8, zipSync } from 'fflate'
import { sampledContentHash } from '../src/books/epub'

test.use({ actionTimeout: 10_000, navigationTimeout: 15_000 })

const title = 'Shared Shelf'
function book(name = title, uuid = '7c3e1f20-4b6d-4f0a-8e2c-9d1b5a6f3e47') {
  const files = {
    'mimetype': strToU8('application/epub+zip'),
    'META-INF/container.xml': strToU8('<container xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="book.opf"/></rootfiles></container>'),
    'book.opf': strToU8(`<package xmlns="http://www.idpf.org/2007/opf" xmlns:dc="http://purl.org/dc/elements/1.1/" unique-identifier="id"><metadata><dc:title>${name}</dc:title><dc:creator>A. Keeper</dc:creator><dc:identifier id="id">urn:uuid:${uuid}</dc:identifier><dc:language>en</dc:language></metadata><manifest><item id="one" href="one.xhtml" media-type="application/xhtml+xml"/></manifest><spine><itemref idref="one"/></spine></package>`),
    'one.xhtml': strToU8('<html xmlns="http://www.w3.org/1999/xhtml"><head><title>One</title></head><body><p>Kept for every device.</p></body></html>'),
  }
  return Buffer.from(zipSync(files))
}

const catalogUrl = 'https://books.example.org/opds'
const acquisition = 'https://books.example.org/opds/download/1/epub/'
type Hosted = { id: string; content_hash: string; sha256: string; bytes: number; state: 'pending' | 'ready'; file?: Buffer }
type Options = {
  hosting?: boolean
  capabilitiesReady?: Promise<void>
  /** POST /books/v1/books refuses every new book with this detail. */
  refuse?: { detail: string; whenVisible: () => Promise<void> }
  /** The server's own catalog, holding the book; the account's library already lists it from there. */
  catalog?: boolean
}

/**
 * One account's server, shared by every browser the test opens: its library and
 * its hosted books, answering as `server/quinio_server/api/books.py` does.
 */
function account({ hosting = true, refuse, catalog = false, capabilitiesReady }: Options = {}) {
  const epub = book()
  let clock = 0, serial = 0
  const stamp = () => new Date(Date.UTC(2026, 11, 8, 10, 0, clock++)).toISOString()
  const rows = new Map<string, Record<string, unknown>>()
  const hosted = new Map<string, Hosted>()
  const calls: string[] = []
  if (catalog) {
    const hash = sampledContentHash(new Uint8Array(epub))
    rows.set(hash, {
      identity_hash_version: 1, content_hash: hash, title, authors: ['A. Keeper'], metadata_id: null,
      opds_href: acquisition, catalog_id: null, updated_at: stamp(), deleted_at: null,
    })
  }
  const touch = (hash: string) => {
    const row = rows.get(hash)
    if (row) row.updated_at = stamp()
  }
  const item = (row: Record<string, unknown>) => ({
    ...row,
    hosted_book_id: [...hosted.values()].find((b) => b.content_hash === row.content_hash && b.state === 'ready')?.id ?? null,
  })
  const view = ({ file: _file, ...record }: Hosted) => record
  async function serve(context: BrowserContext) {
    await context.addInitScript(() => { Reflect.deleteProperty(Navigator.prototype, 'serviceWorker') })
    await context.route('**/quire/v1/bootstrap', (route) => route.fulfill({ json: {
      version: 1, sync: true, ai: false, aiAvailable: false, login: 'native', password: true,
      oidc: false, catalogUrl: catalog ? catalogUrl : null, accountManagement: null,
    } }))
    await context.route('**/auth/v1/me', (route) => route.fulfill({ json: {
      version: 1, user: { id: 'keeper', backend: 'native' }, csrf_token: 'test',
      capabilities: { progress_metadata_sync: true, ai_enabled: false, book_hosting: hosting },
    } }))
    await context.route('https://books.example.org/**', (route) => {
      const cors = { 'Access-Control-Allow-Origin': '*', 'Access-Control-Allow-Headers': 'Authorization, Accept' }
      if (route.request().method() === 'OPTIONS') return route.fulfill({ status: 204, headers: cors })
      return route.request().url() === acquisition
        ? route.fulfill({ headers: cors, contentType: 'application/epub+zip', body: epub })
        : route.fulfill({ status: 404, headers: cors })
    })
    await context.route('**/convert/v1/**', (route) => route.fulfill({ status: 404, json: { detail: 'Not Found' } }))
    await context.route('**/sync/v1/**', readingSyncFixture())
    await context.route('**/library/v1/**', (route) => {
      const request = route.request()
      const path = new URL(request.url()).pathname
      if (path === '/library/v1/sync' && request.method() === 'POST') {
        for (const entry of request.postDataJSON().items as Array<Record<string, unknown>>) {
          const hash = String(entry.identity_hash)
          calls.push(`library ${entry.status}`)
          rows.set(hash, { ...rows.get(hash), ...entry, content_hash: hash, updated_at: stamp(), deleted_at: entry.status === 'deleted' ? stamp() : null })
        }
        return route.fulfill({ json: { processed: 1 } })
      }
      if (path === '/library/v1/items') return route.fulfill({ json: { items: [...rows.values()].map(item) } })
      return route.fulfill({ json: { items: [] } })
    })
    await context.route('**/books/v1/**', async (route) => {
      const request = route.request()
      const method = request.method()
      const path = new URL(request.url()).pathname
      calls.push(`${method} ${path}`)
      expect(request.headers()['x-quire-account']).toBe(Buffer.from('keeper').toString('hex'))
      if (method !== 'GET') expect(request.headers()['x-csrf-token']).toBe('test')
      if (!hosting) return route.fulfill({ status: 404, json: { detail: 'Not Found' } })
      const used = [...hosted.values()].reduce((sum, b) => sum + b.bytes, 0)
      if (path === '/books/v1/capabilities') {
        await capabilitiesReady
        return route.fulfill({ json: {
          max_file_bytes: 104_857_600, allowance_bytes: 1_000_000_000, used_bytes: used,
        } })
      }
      if (path === '/books/v1/books' && method === 'POST') {
        const body = request.postDataJSON()
        const existing = [...hosted.values()].find((b) => b.content_hash === body.content_hash)
        if (existing) {
          if (existing.sha256 === body.sha256 && existing.bytes === body.bytes) return route.fulfill({ json: view(existing) })
          if (existing.state === 'ready') return route.fulfill({ status: 409, json: { detail: 'content_conflict' } })
          hosted.delete(existing.id)
        }
        if (refuse) {
          // Answered once the page shows the book, so the message is not cleared by moving there.
          await refuse.whenVisible()
          return route.fulfill({ status: 403, json: { detail: refuse.detail } })
        }
        const record: Hosted = { id: `book-${++serial}`, content_hash: body.content_hash, sha256: body.sha256, bytes: body.bytes, state: 'pending' }
        hosted.set(record.id, record)
        return route.fulfill({ status: 201, json: view(record) })
      }
      const [, , , , id, content] = path.split('/')
      const record = hosted.get(id)
      if (!record) return route.fulfill({ status: 404, json: { detail: 'book_not_found' } })
      if (method === 'PUT' && content === 'content') {
        if (record.state !== 'pending') return route.fulfill({ status: 409, json: { detail: 'already_uploaded' } })
        // WebKit does not show Playwright a Blob body; Chromium does, and it must be the file announced.
        const sent = request.postDataBuffer()
        if (sent && sent.length !== record.bytes) return route.fulfill({ status: 422, json: { detail: 'size_mismatch' } })
        if (sent && createHash('sha256').update(sent).digest('hex') !== record.sha256) return route.fulfill({ status: 422, json: { detail: 'checksum_mismatch' } })
        Object.assign(record, { state: 'ready', file: sent ?? epub })
        touch(record.content_hash)
        return route.fulfill({ json: view(record) })
      }
      if (method === 'GET' && content === 'content') {
        if (record.state !== 'ready') return route.fulfill({ status: 409, json: { detail: 'not_ready' } })
        return route.fulfill({ contentType: 'application/epub+zip', body: record.file! })
      }
      if (method === 'DELETE' && !content) {
        hosted.delete(id)
        if (record.state === 'ready') touch(record.content_hash)
        return route.fulfill({ status: 204 })
      }
      return route.fulfill({ status: 404, json: { detail: 'Not Found' } })
    })
  }
  const states = () => [...hosted.values()].map((b) => b.state)
  return { epub, rows, hosted, calls, states, serve }
}

const more = async (page: Page) => page.getByRole('button', { name: 'More actions' }).click()

test('a book kept on the server opens in another browser, and removing that copy leaves each download readable', async ({ context, page, browser }) => {
  const server = account()
  await server.serve(context)
  await page.goto('/quire/#/settings/storage')
  const keepNew = page.getByRole('switch', { name: 'Keep new books on the server' })
  await expect(keepNew).not.toBeChecked()
  await expect(page.getByText('0 kB of 1 GB')).toBeVisible()
  await keepNew.check()

  await page.getByRole('link', { name: 'Library', exact: true }).click()
  await expect(page.getByRole('button', { name: 'Import EPUB', exact: true })).toBeEnabled()
  await page.locator('input[type=file]').setInputFiles({ name: 'shared.epub', mimeType: 'application/epub+zip', buffer: server.epub })
  await expect(page.getByRole('heading', { name: title })).toBeVisible()
  await expect.poll(server.states).toEqual(['ready'])
  await more(page)
  await expect(page.getByRole('button', { name: 'Remove from the server' })).toBeVisible()
  await expect(page.getByRole('button', { name: 'Keep on the server' })).toHaveCount(0)

  // The same account in a browser that has never seen the file.
  const other = await browser.newContext({ baseURL: test.info().project.use.baseURL })
  await server.serve(other)
  const second = await other.newPage()
  await second.goto('/quire/#/library')
  await second.getByRole('button', { name: new RegExp(title) }).first().click()
  await expect(second.getByRole('heading', { name: title })).toBeVisible()
  await expect(second.getByRole('button', { name: 'Read', exact: true })).toHaveCount(0)
  await expect(second.getByRole('button', { name: 'Open your copy' })).toBeVisible()
  await second.getByRole('button', { name: 'Download from your library' }).click()
  await second.getByRole('button', { name: 'Read', exact: true }).click()
  await expect(second.frameLocator('iframe').getByText('Kept for every device.')).toBeVisible()

  // Removing the server copy is asked first, and leaves this browser's download.
  await second.goBack()
  await expect(second.getByRole('heading', { name: title })).toBeVisible()
  await more(second)
  await second.getByRole('button', { name: 'Remove from the server' }).click()
  const dialog = second.getByRole('alertdialog')
  await expect(dialog).toContainText('downloads already on a device stay there')
  await dialog.getByRole('button', { name: 'Remove from the server' }).click()
  await expect(second.getByText('Removed from the server.')).toBeVisible()
  expect(server.hosted.size).toBe(0)
  await more(second)
  await expect(second.getByRole('button', { name: 'Keep on the server' })).toBeVisible()
  await expect(second.getByRole('button', { name: 'Remove from the server' })).toHaveCount(0)
  await second.keyboard.press('Escape')
  await second.getByRole('button', { name: 'Read', exact: true }).click()
  await expect(second.frameLocator('iframe').getByText('Kept for every device.')).toBeVisible()
  await other.close()

  // The first browser keeps its file too.
  await page.reload()
  await page.getByRole('button', { name: 'Read', exact: true }).click()
  await expect(page.frameLocator('iframe').getByText('Kept for every device.')).toBeVisible()
})

test('a server without hosted books shows none of its controls', async ({ context, page }) => {
  const server = account({ hosting: false })
  await server.serve(context)
  await page.goto('/quire/#/library')
  await expect(page.getByRole('button', { name: 'Import EPUB', exact: true })).toBeEnabled()
  await page.locator('input[type=file]').setInputFiles({ name: 'shared.epub', mimeType: 'application/epub+zip', buffer: server.epub })
  await expect(page.getByRole('heading', { name: title })).toBeVisible()
  await more(page)
  await expect(page.getByRole('button', { name: 'Remove download' })).toBeVisible()
  await expect(page.getByRole('button', { name: 'Keep on the server' })).toHaveCount(0)
  await expect(page.getByRole('button', { name: 'Remove from the server' })).toHaveCount(0)
  await page.getByRole('button', { name: 'Remove download' }).click()
  const removal = page.getByRole('alertdialog')
  await expect(removal).toContainText('Quinio has no known way to download it again')
  await removal.getByRole('button', { name: 'Keep download', exact: true }).click()
  await expect(page.getByRole('button', { name: 'Read', exact: true })).toBeVisible()
  await more(page)
  await page.getByRole('button', { name: 'Remove download' }).click()
  await removal.getByRole('button', { name: 'Remove download', exact: true }).click()
  await expect(page.getByRole('button', { name: 'Open your copy' })).toBeVisible()
  await expect(page.getByRole('button', { name: 'Download from your library' })).toHaveCount(0)
  await page.getByRole('link', { name: 'Settings', exact: true }).click()
  await page.getByRole('link', { name: 'Storage and offline', exact: true }).click()
  await expect(page.getByRole('heading', { name: 'Storage and offline' })).toBeVisible()
  await expect(page.getByText('Keep new books on the server')).toHaveCount(0)
  await expect(page.getByText('Space used on the server')).toHaveCount(0)
  // The library itself still syncs; only the book routes must stay untouched.
  expect(server.calls.filter((call) => call.includes('/books/v1'))).toEqual([])
})

const importBook = async (page: Page, buffer: Buffer) => {
  await expect(page.getByRole('button', { name: 'Import EPUB', exact: true })).toBeEnabled()
  await page.locator('input[type=file]').setInputFiles({ name: 'shared.epub', mimeType: 'application/epub+zip', buffer })
}
async function keepNewBooks(page: Page) {
  await page.goto('/quire/#/settings/storage')
  await page.getByRole('switch', { name: 'Keep new books on the server' }).check()
  await page.getByRole('link', { name: 'Library', exact: true }).click()
}
const uploads = (server: ReturnType<typeof account>) => server.calls.filter((call) => call === 'POST /books/v1/books')

test('with the setting off, an imported book stays off the server until asked', async ({ context, page }) => {
  const server = account()
  await server.serve(context)
  await page.goto('/quire/#/library')
  await importBook(page, server.epub)
  await expect(page.getByRole('heading', { name: title })).toBeVisible()
  await expect.poll(() => server.calls).toContain('library present')
  expect(uploads(server)).toEqual([])
  await more(page)
  await page.getByRole('button', { name: 'Keep on the server' }).click()
  await expect(page.getByText('Kept on the server. Your other devices can download it from your library.')).toBeVisible()
  expect(server.states()).toEqual(['ready'])
})

test('a book downloaded from a catalog is never sent to the server on its own', async ({ context, page }) => {
  const server = account({ catalog: true })
  await server.serve(context)
  await keepNewBooks(page)
  await page.getByRole('button', { name: new RegExp(title) }).first().click()
  await page.getByRole('button', { name: 'Download from catalog' }).click()
  await expect(page.getByRole('button', { name: 'Read', exact: true })).toBeVisible()
  await expect.poll(() => server.calls).toContain('library present')
  expect(uploads(server)).toEqual([])
})

test('a refused automatic upload says why and leaves the book to read', async ({ context, page }) => {
  const server = account({ refuse: {
    detail: 'storage_allowance_exceeded',
    whenVisible: () => expect(page.getByRole('heading', { name: title })).toBeVisible(),
  } })
  await server.serve(context)
  await keepNewBooks(page)
  await importBook(page, server.epub)
  await expect(page.getByText('There is not enough space left on the server for this book. Remove a book from the server to make room.')).toBeVisible()
  expect(server.hosted.size).toBe(0)
  await page.getByRole('button', { name: 'Read', exact: true }).click()
  await expect(page.frameLocator('iframe').getByText('Kept for every device.')).toBeVisible()
})

test('removing a kept book from the library removes the server copy too', async ({ context, page }) => {
  let release!: () => void
  const capabilitiesReady = new Promise<void>(resolve => { release = resolve })
  const server = account({capabilitiesReady})
  await server.serve(context)
  try {
    await keepNewBooks(page)
  } finally {
    release()
  }
  await page.goto('/quire/#/settings/storage')
  await page.reload()
  await expect(page.getByRole('switch', { name: 'Keep new books on the server' })).toBeChecked()
  await page.getByRole('link', { name: 'Library', exact: true }).click()
  await importBook(page, server.epub)
  await expect.poll(server.states).toEqual(['ready'])
  await more(page)
  await expect(page.getByRole('button', { name: 'Remove from the server' })).toBeVisible()
  await page.getByRole('button', { name: 'Remove from library' }).click()
  const dialog = page.getByRole('alertdialog')
  await expect(dialog).toContainText('The copy kept on the server is removed too.')
  await dialog.getByRole('button', { name: 'Remove from library' }).click()
  await expect(page.getByRole('heading', { name: 'Your library' })).toBeVisible()
  expect(server.hosted.size).toBe(0)
  await expect.poll(() => server.calls).toContain('library deleted')
})

test('a file from the server that is not this book is refused and nothing is kept', async ({ context, page, browser }) => {
  const server = account()
  await server.serve(context)
  await keepNewBooks(page)
  await importBook(page, server.epub)
  await expect.poll(server.states).toEqual(['ready'])
  // The server hands back another book under this one's id.
  ;[...server.hosted.values()][0].file = book('Someone Else', '0b6a2d4e-9f13-4c8a-a5e7-2d1c3b4a5f60')

  const other = await browser.newContext({ baseURL: test.info().project.use.baseURL })
  await server.serve(other)
  const second = await other.newPage()
  await second.goto('/quire/#/library')
  await second.getByRole('button', { name: new RegExp(title) }).first().click()
  await second.getByRole('button', { name: 'Download from your library' }).click()
  await expect(second.getByText('The EPUB identity does not match this library entry')).toBeVisible()
  await expect(second.getByRole('button', { name: 'Read', exact: true })).toHaveCount(0)
  await second.reload()
  await expect(second.getByRole('button', { name: 'Download from your library' })).toBeVisible()
  await expect(second.getByRole('button', { name: 'Read', exact: true })).toHaveCount(0)
  await other.close()
})

test('Catalog switches between the queue, hosted books and OPDS, remembering the last source', async ({ context, page }) => {
  const server = account()
  await server.serve(context)
  await keepNewBooks(page)
  await importBook(page, server.epub)
  await expect.poll(server.states).toEqual(['ready'])
  const catalog = page.getByRole('link', {name: 'Catalog', exact: true})
  await catalog.click()
  await page.getByRole('link', {name: /Books on your server/}).click()
  await expect(page.getByRole('heading', {name: 'Books on your server'})).toBeVisible()
  await expect(page.locator('.server-shelf')).toContainText(title)
  await page.getByRole('link', {name: 'Reading queue'}).click()
  await page.getByText('Queue options', {exact: true}).click()
  await page.getByRole('searchbox', {name: /Search your library/}).fill(title)
  await page.getByRole('button', {name: 'Add to Read next · ' + title}).click()
  await page.getByRole('link', {name: 'Library', exact: true}).click()
  await page.reload()
  await expect(catalog).toHaveAttribute('href', '#/catalog/queue')
  await catalog.click()
  await expect(page.locator('.queue-books')).toContainText(title)
  await page.getByRole('link', {name:'Catalogs', exact:true}).click()
  await expect(page).toHaveURL(/#\/catalog$/)
})
