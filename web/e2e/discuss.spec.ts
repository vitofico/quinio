import { expect, test, type Page } from '@playwright/test'
import { strToU8, zipSync } from 'fflate'

test.use({ actionTimeout: 10_000, navigationTimeout: 15_000 })

const dune = 'd'.repeat(64)
const swan = 'e'.repeat(64)
const limits = {
  max_highlights: 2, max_text_chars: 2000, max_note_chars: 1000, max_title_chars: 500, max_authors: 10,
  max_author_chars: 200, max_question_chars: 1000, max_answer_chars: 4000, max_questions: 6,
  max_total_chars: 60000, questions_per_minute: 10,
}

type Reply = { status?: number; json: unknown }
type Sent = { body: unknown; csrf?: string }

/** A small EPUB, to see whether book details are offered. */
function book() {
  const files = {
    'META-INF/container.xml': strToU8('<container xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="book.opf"/></rootfiles></container>'),
    'book.opf': strToU8('<package xmlns="http://www.idpf.org/2007/opf" xmlns:dc="http://purl.org/dc/elements/1.1/" unique-identifier="id"><metadata><dc:title>Field Notes</dc:title><dc:creator>A. Writer</dc:creator><dc:identifier id="id">urn:uuid:0b6c2f9e-5a1d-4c3e-8f70-2d9a41b7c055</dc:identifier><dc:language>en</dc:language></metadata><manifest><item id="one" href="one.xhtml" media-type="application/xhtml+xml"/></manifest><spine><itemref idref="one"/></spine></package>'),
    'one.xhtml': strToU8('<html xmlns="http://www.w3.org/1999/xhtml"><head><title>One</title></head><body><p>Notes.</p></body></html>'),
  }
  return { name: 'field-notes.epub', mimeType: 'application/epub+zip', buffer: Buffer.from(zipSync(files)) }
}

async function connect(page: Page, { discuss = true, bookDetails = true, expand = true } = {}) {
  const sent: Sent[] = []
  const replies: Reply[] = []
  const details: string[] = []
  await page.addInitScript(() => {
    Reflect.deleteProperty(Navigator.prototype, 'serviceWorker')
    // Keep what Copy writes where the test can read it, in every browser.
    Object.defineProperty(navigator, 'clipboard', {
      value: { writeText: async (text: string) => { (window as unknown as { copied: string }).copied = text } },
    })
  })
  await page.route('**/quire/v1/bootstrap', route => route.fulfill({ json: {
    version: 1, sync: false, ai: true, aiAvailable: true, login: 'native', password: true,
    oidc: false, catalogUrl: null, accountManagement: null,
  } }))
  await page.route('**/auth/v1/me', route => route.fulfill({ json: {
    version: 1, user: { id: 'reader', backend: 'native' }, csrf_token: 'test',
    capabilities: { progress_metadata_sync: false, ai_enabled: true, book_details: bookDetails },
  } }))
  await page.route('**/ai/v1/**', route => {
    switch (new URL(route.request().url()).pathname) {
      case '/ai/v1/config':
        return route.fulfill({ json: {
          configured: true, providers: [], details_supported: true, highlights_discuss: discuss, highlights_discuss_limits: discuss ? limits : null,
        } })
      case '/ai/v1/preferences':
        return route.fulfill({ json: { ai_enabled: true, provider_id: 'default', style: { tone: 'neutral', language: 'auto' } } })
      case '/ai/v1/highlights/discuss': {
        sent.push({ body: route.request().postDataJSON(), csrf: route.request().headers()['x-csrf-token'] })
        const reply = replies.shift() ?? { json: { answer: 'No more answers.', cited: [] } }
        return route.fulfill({ status: reply.status ?? 200, json: reply.json })
      }
      default:
        return route.fulfill({ status: 404 })
    }
  })
  await page.route('**/details/v1/**', route => {
    details.push(new URL(route.request().url()).pathname)
    return route.fulfill({ status: 404 })
  })
  await page.goto('/quire/#/highlights')
  await expect(page.getByRole('heading', { name: 'Notebook', level: 1 })).toBeVisible()
  // The app creates its storage as it starts: opening it first would leave a database without stores.
  await expect.poll(() => page.evaluate(async () => (await indexedDB.databases())
    .some(db => db.name === `quire-web:${JSON.stringify([location.origin, 'connected', 'native', 'reader'])}`))).toBe(true)
  // Three passages from two books, straight into this account's browser storage.
  await page.evaluate(async ({ dune, swan }) => {
    const db = await new Promise<IDBDatabase>((resolve, reject) => {
      const request = indexedDB.open(`quire-web:${JSON.stringify([location.origin, 'connected', 'native', 'reader'])}`)
      request.onsuccess = () => resolve(request.result)
      request.onerror = () => reject(request.error)
    })
    const tx = db.transaction('localHighlights', 'readwrite')
    const rows = [
      { id: 'h1', hash: dune, text: 'Fear is the mind-killer.', title: 'Dune', author: 'Frank Herbert', comment: 'Compare with the Stoics.' },
      { id: 'h2', hash: dune, text: 'The spice must flow.', title: 'Dune', author: 'Frank Herbert' },
      { id: 'h3', hash: swan, text: 'Absence of evidence is not evidence of absence.', title: 'The Black Swan', author: 'Nassim Nicholas Taleb' },
    ]
    rows.forEach((row, index) => tx.objectStore('localHighlights').put({
      id: row.id, document: { content_hash: row.hash }, locator: '{}', colour: 'YELLOW', text: row.text,
      book_title: row.title, book_author: row.author, comment: row.comment ?? null, created_at: index, updated_at: index,
    }, row.id))
    await new Promise((resolve, reject) => { tx.oncomplete = resolve; tx.onabort = () => reject(tx.error) })
    db.close()
  }, { dune, swan })
  const config = page.waitForResponse('**/ai/v1/config')
  await page.reload()
  await config
  await expect(page.locator('.quote-group h2 button[aria-expanded=false]')).toHaveCount(2)
  await expect(page.locator('.quote')).toHaveCount(0)
  if (expand) {
    await page.getByRole('button', { name: 'Expand all', exact: true }).click()
    await expect(page.locator('.quote')).toHaveCount(3)
  }
  const bodies = () => sent.map(item => item.body)
  return { bodies, sent, replies, details }
}


test('select passages across books, ask, follow up, see an error, then leave notes out of a fresh conversation', async ({ page }) => {
  const { bodies, sent, replies } = await connect(page)
  replies.push(
    { json: { answer: 'Both warn against letting one force rule you.\n\nOne is about fear, one about knowledge.', cited: [2, 1] } },
    { json: { answer: 'Taleb would call it a fragile habit.', cited: [] } },
    { status: 409, json: { detail: 'ai_not_opted_in' } },
    { json: { answer: 'Without the note: still about control.', cited: [1] } },
  )
  await page.getByRole('button', { name: 'Think it through', exact: true }).click()
  await page.getByRole('checkbox', { name: 'Select: Fear is the mind-killer.' }).check()
  await page.getByRole('checkbox', { name: 'Select: Absence of evidence is not evidence of absence.' }).check()
  await expect(page.getByText('Selected: 2')).toBeVisible()
  // Notebook selection is unlimited; only the AI request observes the server's cap.
  const third = page.getByRole('checkbox', { name: 'Select: The spice must flow.' })
  await expect(third).toBeEnabled()
  await third.check()
  await expect(page.getByText('Discussion accepts up to 2 passages.')).toBeVisible()
  await expect(page.getByRole('button', { name: 'Think it through' })).toBeDisabled()
  await third.uncheck()

  const opener = page.getByRole('button', { name: 'Think it through' })
  await opener.click()
  const panel = page.getByRole('dialog', { name: 'Think it through' })
  await expect(panel.getByRole('heading', { name: 'Think it through' })).toBeFocused()
  await expect(panel.locator('.discuss-passages li')).toHaveCount(2)

  const consent = panel.getByRole('checkbox', {name:'Include my notes'})
  await expect(consent).not.toBeChecked()
  await consent.check()
  await panel.getByRole('button', { name: 'What connects these?' }).click()
  const log = panel.getByRole('log')
  await expect(log.getByText('Both warn against letting one force rule you.')).toBeVisible()
  // Plain text, line breaks kept.
  await expect(log.locator('.discuss-answer')).toHaveCSS('white-space', 'pre-wrap')
  await expect.poll(() => sent.length).toBe(1)
  expect(sent[0].csrf).toBe('test')
  expect(sent[0].body).toEqual({
    highlights: [
      { n: 1, text: 'Fear is the mind-killer.', note: 'Compare with the Stoics.', title: 'Dune', authors: ['Frank Herbert'] },
      { n: 2, text: 'Absence of evidence is not evidence of absence.', title: 'The Black Swan', authors: ['Nassim Nicholas Taleb'] },
    ],
    messages: [{ role: 'reader', content: 'What connects these?' }],
  })
  // The notes choice holds for the whole conversation.
  await expect(panel.getByRole('checkbox', { name: 'Include my notes' })).toBeDisabled()

  // A citation opens and focuses its passage in the panel.
  await panel.getByRole('button', { name: 'Passage 2' }).click()
  await expect(panel.locator('#discuss-passage-2 summary')).toBeFocused()
  await expect(panel.locator('#discuss-passage-2 blockquote')).toBeVisible()

  await panel.getByRole('button', { name: 'Copy' }).click()
  await expect(panel.getByText('Copied.')).toBeVisible()
  expect(await page.evaluate(() => (window as unknown as { copied: string }).copied)).toBe(
    'What connects these?\n\nBoth warn against letting one force rule you.\n\nOne is about fear, one about knowledge.\n\nPassages\n' +
    '1. "Absence of evidence is not evidence of absence." (The Black Swan, Nassim Nicholas Taleb)\n' +
    '2. "Fear is the mind-killer." (Dune, Frank Herbert)',
  )

  await panel.getByRole('textbox', { name: 'Follow-up question' }).fill('What would Taleb say?')
  await panel.getByRole('button', { name: 'Ask' }).click()
  await expect(log.getByText('Taleb would call it a fragile habit.')).toBeVisible()
  await expect(panel.getByText('Questions left: 4')).toBeVisible()
  await expect.poll(() => sent.length).toBe(2)
  expect(sent[1].csrf).toBe('test')
  expect((bodies()[1] as { messages: object[] }).messages).toEqual([
    { role: 'reader', content: 'What connects these?' },
    { role: 'assistant', content: 'Both warn against letting one force rule you.\n\nOne is about fear, one about knowledge.' },
    { role: 'reader', content: 'What would Taleb say?' },
  ])

  await panel.getByRole('textbox', { name: 'Follow-up question' }).fill('And the Stoics?')
  await panel.getByRole('button', { name: 'Ask' }).click()
  await expect(panel.getByRole('alert')).toHaveText('Turn on AI in Settings to use this.')
  // The question is back in the box to ask again.
  await expect(panel.getByRole('textbox', { name: 'Follow-up question' })).toHaveValue('And the Stoics?')

  await page.keyboard.press('Escape')
  await expect(panel).toHaveCount(0)
  await expect(opener).toBeFocused()

  // A fresh conversation, this time without the notes.
  await opener.click()
  await expect(log.getByText('Both warn')).toHaveCount(0)
  await expect(panel.getByRole('checkbox', { name: 'Include my notes' })).not.toBeChecked()
  await expect(panel.getByText('the selected passages and the books’ titles and authors')).toBeVisible()
  await panel.getByRole('button', { name: 'Where do they disagree?' }).click()
  await expect(log.getByText('Without the note: still about control.')).toBeVisible()
  await expect.poll(() => sent.length).toBe(4)
  const fresh = bodies()[3] as { highlights: object[]; messages: object[] }
  expect(fresh.highlights[0]).not.toHaveProperty('note')
  expect(fresh.messages).toEqual([{ role: 'reader', content: 'Where do they disagree?' }])
})

test('the conversation is a full page at phone width, with everything behind it out of reach', async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 844 })
  const { replies } = await connect(page)
  replies.push({ json: { answer: 'A short answer.', cited: [1] } })
  await page.getByRole('button', { name: 'Select', exact: true }).click()
  await page.getByRole('checkbox', { name: 'Select: The spice must flow.' }).check()
  await page.getByRole('button', { name: 'Think it through' }).click()
  const panel = page.getByRole('dialog', { name: 'Think it through' })
  await panel.getByRole('button', { name: 'Summarise as a note' }).click()
  await expect(panel.getByText('A short answer.')).toBeVisible()
  const box = await panel.boundingBox()
  expect(box).toMatchObject({ x: 0, y: 0, width: 390, height: 844 })
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= document.documentElement.clientWidth + 1)).toBe(true)
  // The list and the navigation behind the page cannot take focus.
  const focusable = await page.evaluate(() => [...document.querySelectorAll<HTMLElement>('.rail a, .quote button, .skip')].map(element => {
    element.focus()
    return document.activeElement === element
  }))
  expect(focusable.length).toBeGreaterThan(5)
  expect(focusable).not.toContain(true)
  await panel.getByRole('button', { name: 'Close' }).click()
  await expect(page.getByRole('button', { name: 'Think it through' })).toBeFocused()
})

test('notebook selection remains available without the discussion feature, while details still work', async ({ page }) => {
  const { details } = await connect(page, { discuss: false })
  await page.locator('input[type=file]').setInputFiles(book())
  // Details remain independent of notebook export and discussion permission.
  await expect(page.getByRole('button', { name: 'Improve details' })).toBeVisible()
  await expect.poll(() => details.length).toBeGreaterThan(0)
  await page.getByRole('link', { name: 'Library', exact: true }).click()
  await page.getByRole('link', { name: 'Notebook', exact: true }).click()
  // Returning from book details restores the expanded notebook.
  await expect(page.locator('.quote')).toHaveCount(3)
  await expect(page.getByRole('button', { name: 'Expand all', exact: true })).toBeDisabled()
  await page.getByRole('button', { name: 'Select', exact: true }).click()
  await expect(page.getByRole('button', { name: 'Think it through' })).toHaveCount(0)
  await expect(page.getByText('Export notebook (0)', { exact: true })).toBeVisible()
})

test('Select on a server without book details, which stay hidden', async ({ page }) => {
  const { details } = await connect(page, { bookDetails: false })
  await expect(page.getByRole('button', { name: 'Select', exact: true })).toBeVisible()
  await page.locator('input[type=file]').setInputFiles(book())
  await expect(page.getByRole('heading', { name: 'Field Notes', level: 1 })).toBeVisible()
  await expect(page.getByRole('button', { name: 'Improve details' })).toHaveCount(0)
  expect(details).toEqual([])
})

test('search opens matching books and restores keyboard folds on a narrow screen', async ({ page }) => {
  await page.setViewportSize({ width: 360, height: 740 })
  await connect(page, { expand: false })
  const books = page.locator('.quote-group h2 button')
  const dune = books.filter({ hasText: 'Dune' })
  await dune.press('Enter')
  await expect(dune).toHaveAttribute('aria-expanded', 'true')
  await expect(page.locator('.quote')).toHaveCount(2)
  const search = page.getByRole('searchbox', { name: 'Search passages or comments' })
  await search.fill('absence')
  await expect(books).toHaveCount(1)
  await expect(books).toContainText('The Black Swan')
  await expect(page.locator('.quote')).toHaveCount(1)
  await search.clear()
  await expect(dune).toHaveAttribute('aria-expanded', 'true')
  await expect(books.filter({ hasText: 'The Black Swan' })).toHaveAttribute('aria-expanded', 'false')
  await page.reload()
  await expect(dune).toHaveAttribute('aria-expanded', 'true')
  await expect(books.filter({ hasText: 'The Black Swan' })).toHaveAttribute('aria-expanded', 'false')
  await dune.press('Space')
  await expect(page.locator('.quote')).toHaveCount(0)
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(360)
})

test('organise a passage on a phone, download a quotation and preview a private export locally', async ({page}) => {
  await page.setViewportSize({width:375,height:720})
  const {sent} = await connect(page)
  await page.getByRole('button',{name:/Passage details · Fear/}).click()
  const dialog = page.getByRole('dialog',{name:'Passage details'})
  await dialog.getByLabel('Tags, separated by commas').fill('Reflection, philosophy')
  await dialog.getByRole('button',{name:'Save labels'}).click()
  await expect(page.getByText('#Reflection')).toBeAttached()
  await dialog.getByRole('button',{name:'Quotation card'}).click()
  await dialog.getByRole('button',{name:'Midnight'}).click()
  const download = page.waitForEvent('download')
  await dialog.getByRole('button',{name:'Download PNG'}).click()
  // WebKit on Linux replaces the spaces.
  expect((await download).suggestedFilename().replaceAll('_', ' ')).toBe('Dune - Quotation card.png')
  expect(await dialog.evaluate(el => el.scrollWidth <= el.clientWidth)).toBe(true)
  await dialog.getByRole('button',{name:'Close',exact:true}).click()
  await page.getByText('#Reflection').click()
  await expect(page.locator('.quote')).toHaveCount(1)
  await page.getByRole('button',{name:'Export notebook (1)'}).click()
  await page.getByRole('button',{name:'Preview export'}).click()
  const preview = page.locator('.notebook-preview pre')
  await expect(preview).toContainText('Fear is the mind-killer.')
  await expect(preview).not.toContainText('Compare with the Stoics.')
  await page.getByLabel(/Include private comments/).check()
  await expect(preview).toContainText('Compare with the Stoics.')
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true)
  expect(sent).toEqual([])
})

test('undo restores the deleted passage with its current comment and survives reload', async ({page}) => {
  await connect(page, {discuss:false,bookDetails:false})
  await page.locator('input[type=file]').setInputFiles(book())
  const button = (name:string) => page.getByRole('button',{name,exact:true})
  await button('Read').click()
  await page.frameLocator('.qr-frame').getByText('Notes.').evaluate(p => {
    const range = p.ownerDocument.createRange()
    range.selectNodeContents(p)
    const selection = p.ownerDocument.getSelection()!
    selection.removeAllRanges()
    selection.addRange(range)
  })
  await page.getByRole('textbox',{name:'Comment'}).fill('My own note')
  await button('Save highlight').click()
  await expect(button('Save highlight')).toHaveCount(0)
  await button('Passages').click()
  await expect(page.getByText('My own note')).toBeVisible()
  await button('Delete').click()
  await page.getByRole('alertdialog').getByRole('button',{name:'Delete'}).click()
  await expect(page.getByText('No saved passages')).toBeVisible()
  await button('Undo').click()
  await expect(page.getByText('My own note')).toBeVisible()
  await page.reload()
  await button('Passages').click()
  await expect(page.getByText('My own note')).toBeVisible()
})

test('keeps a failure in sight at the end of the notebook, and unsaved tags through repeated Escape', async ({ page }) => {
  await page.setViewportSize({ width: 375, height: 500 })
  await connect(page)
  await page.evaluate(() => {
    navigator.clipboard.writeText = () => Promise.reject(new DOMException('denied', 'NotAllowedError'))
  })
  const last = page.getByRole('button', { name: /^Copy as quote/ }).last()
  await last.scrollIntoViewIfNeeded()
  await page.evaluate(() => window.scrollTo(0, document.body.scrollHeight))
  expect(await page.evaluate(() => window.scrollY)).toBeGreaterThan(100)
  await last.click()
  const notice = page.getByText('Could not copy the quote.')
  await expect(notice).toBeInViewport()
  await page.getByRole('button', { name: 'Dismiss', exact: true }).click()
  await expect(notice).toHaveCount(0)

  await page.getByRole('button', { name: /Passage details · Fear/ }).click()
  const dialog = page.getByRole('dialog', { name: 'Passage details' })
  const tags = dialog.getByLabel('Tags, separated by commas')
  await tags.fill('courage')
  const question = page.getByText('Discard what you wrote and did not save?')
  for (let i = 0; i < 3; i++) {
    await page.keyboard.press('Escape')
    await expect(question).toBeVisible()
    await page.keyboard.press('Escape')
    await expect(question).toHaveCount(0)
    await expect(dialog).toBeVisible()
    await expect(tags).toHaveValue('courage')
  }
  await page.keyboard.press('Escape')
  await page.getByRole('button', { name: 'Discard', exact: true }).click()
  await expect(dialog).toHaveCount(0)
})
