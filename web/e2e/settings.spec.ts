import { readingSyncFixture } from './readingSyncFixture'
import { expect, test, type Page } from '@playwright/test'
import { strToU8, zipSync } from 'fflate'

test.use({ actionTimeout: 10_000, navigationTimeout: 15_000 })

type Catalog = { id: string; name: string; kind: string; host: string; has_login: boolean; needs_login: boolean; position: number; updated_at: string }
type Preferences = { ai_enabled: boolean; provider_id: string; style: { tone: string; language: string } }

const catalog = (id: string, name: string, host: string, position: number): Catalog => ({
  id, name, kind: 'opds', host, has_login: false, needs_login: false, position, updated_at: '2026-11-25T10:00:00Z',
})

/** A signed-in Quinio account with sync, AI and saved catalogs, so every settings section shows. */
async function signedIn(page: Page, options: { failPreferences?: boolean; listChangedElsewhere?: boolean; noAi?: boolean } = {}) {
  const server = {
    preferences: { ai_enabled: false, provider_id: 'default', style: { tone: 'neutral', language: 'auto' } } as Preferences,
    puts: [] as Preferences[],
    orders: [] as string[][],
    deletes: [] as string[],
    rows: [] as Array<Record<string, unknown>>,
    refuseUploads: new Set<string>(),
    catalogs: [
      catalog('6c1f6a4e-0000-4000-8000-000000000001', 'Project Gutenberg', 'https://gutenberg.example.org', 0),
      catalog('6c1f6a4e-0000-4000-8000-000000000002', 'Bibliothèque nationale numérique des livres libres', 'https://livres.example.fr', 1),
      catalog('6c1f6a4e-0000-4000-8000-000000000003', 'Home shelf', 'https://books.example.org', 2),
    ],
  }
  await page.addInitScript(() => { Reflect.deleteProperty(Navigator.prototype, 'serviceWorker') })
  await page.route('**/quire/v1/bootstrap', route => route.fulfill({ json: {
    version: 1, sync: true, ai: !options.noAi, aiAvailable: !options.noAi, login: 'native', password: true, oidc: false,
    catalogUrl: null, accountManagement: null, catalogSync: true, catalogProxy: true,
  } }))
  await page.route('**/auth/v1/me', route => route.fulfill({ json: {
    version: 1, user: { id: 'reader@example.test', backend: 'native' }, csrf_token: 'test',
    capabilities: { progress_metadata_sync: true, ai_enabled: true },
  } }))
  await page.route('**/convert/v1/**', route => route.fulfill({ status: 404, json: { detail: 'Not Found' } }))
  await page.route('**/library/v1/**', async route => {
    const request = route.request()
    if (request.method() !== 'POST') return route.fulfill({ json: { items: server.rows } })
    const [entry] = (request.postDataJSON() as { items: Array<Record<string, unknown>> }).items
    if (server.refuseUploads.has(String(entry.title))) return route.fulfill({ status: 503, json: { detail: 'unavailable' } })
    server.rows.push({ ...entry, content_hash: String(entry.identity_hash), updated_at: '2026-11-26T10:00:00Z', deleted_at: null })
    return route.fulfill({ json: { processed: 1 } })
  })
  await page.route('**/sync/v1/**', readingSyncFixture())
  await page.route('**/ai/v1/**', async route => {
    const request = route.request()
    const path = new URL(request.url()).pathname
    if (path === '/ai/v1/config') return route.fulfill({ json: {
      configured: true, progress_supported: true, details_supported: false, sources_enabled: [], daily_budget: 10, regen_daily_limit: 2,
      providers: [
        { id: 'default', label: 'Default', base_url_host: 'ai.example.org', model_id: 'model-a' },
        { id: 'fast', label: 'Fast', base_url_host: 'fast.example.org', model_id: 'model-b' },
        { id: 'careful', label: 'Careful', base_url_host: 'careful.example.org', model_id: 'model-c' },
      ],
    } })
    if (path === '/ai/v1/preferences' && request.method() === 'PUT') {
      const body = request.postDataJSON()
      server.puts.push(body)
      if (options.failPreferences) return route.fulfill({ status: 503, json: { detail: 'unavailable' } })
      server.preferences = {
        ai_enabled: body.ai_enabled ?? server.preferences.ai_enabled,
        provider_id: body.provider_id ?? server.preferences.provider_id,
        style: body.style ?? server.preferences.style,
      }
      return route.fulfill({ json: server.preferences })
    }
    if (path === '/ai/v1/preferences') return route.fulfill({ json: server.preferences })
    return route.fulfill({ status: 404, json: { detail: 'not_cached' } })
  })
  await page.route('**/catalogs/v1/**', async route => {
    const request = route.request()
    const path = new URL(request.url()).pathname
    const list = () => route.fulfill({ json: { catalogs: [...server.catalogs].sort((a, b) => a.position - b.position) } })
    if (path === '/catalogs/v1/order') {
      const { ids } = request.postDataJSON() as { ids: string[] }
      server.orders.push(ids)
      if (options.listChangedElsewhere && server.orders.length === 1) {
        // Another device saved a catalog meanwhile, so this order misses it.
        server.catalogs.push(catalog('6c1f6a4e-0000-4000-8000-000000000004', 'Added elsewhere', 'https://other.example.org', 3))
        return route.fulfill({ status: 409, json: { detail: 'order_mismatch' } })
      }
      if (ids.length !== server.catalogs.length) return route.fulfill({ status: 409, json: { detail: 'order_mismatch' } })
      server.catalogs.forEach(c => { c.position = ids.indexOf(c.id) })
      return list()
    }
    if (request.method() === 'DELETE') {
      const id = path.split('/').pop()!
      server.deletes.push(id)
      server.catalogs = server.catalogs.filter(c => c.id !== id)
      return route.fulfill({ status: 204 })
    }
    return list()
  })
  return server
}

function book(title = 'Settings Fixture') {
  const id = [...title].reduce((sum, c) => sum + c.charCodeAt(0), 0).toString(16).padStart(12, '0')
  const files = {
    'META-INF/container.xml': strToU8('<container xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="book.opf"/></rootfiles></container>'),
    'book.opf': strToU8(`<package xmlns="http://www.idpf.org/2007/opf" xmlns:dc="http://purl.org/dc/elements/1.1/" unique-identifier="id"><metadata><dc:title>${title}</dc:title><dc:identifier id="id">urn:uuid:5b7d0a52-23f4-4f0e-9a5f-${id}</dc:identifier><dc:language>en</dc:language></metadata><manifest><item id="one" href="one.xhtml" media-type="application/xhtml+xml"/></manifest><spine><itemref idref="one"/></spine></package>`),
    'one.xhtml': strToU8(`<html xmlns="http://www.w3.org/1999/xhtml"><head><title>One</title></head><body><p>${title} text.</p></body></html>`),
  }
  return { name: 'settings.epub', mimeType: 'application/epub+zip', buffer: Buffer.from(zipSync(files)) }
}

const theme = (page: Page) => page.evaluate(() => document.documentElement.dataset.theme)

test('one theme stays selected in every mode and System follows the device', async ({ page }) => {
  await page.emulateMedia({ colorScheme: 'light' })
  await page.goto('/quire/#/settings/appearance')
  const mode = page.getByRole('group', { name: 'Mode' })
  const themes = page.getByRole('group', { name: 'Theme', exact: true })
  const paper = themes.getByRole('radio', { name: 'Paper / Ink' })
  const malachite = themes.getByRole('radio', { name: 'Malachite' })
  const aegean = themes.getByRole('radio', { name: 'Aegean' })

  await expect(mode.getByRole('radio', { name: 'System' })).toBeChecked()
  await expect(themes.getByRole('radio')).toHaveCount(3)
  await expect(paper).toBeChecked()
  expect(await theme(page)).toBe('paper')
  await expect(page.locator('meta[name=theme-color]')).toHaveAttribute('content', '#f8f4ec')

  await mode.getByRole('radio', { name: 'Dark' }).check()
  expect(await theme(page)).toBe('ink')
  await malachite.check()
  expect(await theme(page)).toBe('malachite-dark')
  await expect(themes.locator('[data-preview=malachite-dark] .theme-swatch-primary')).toHaveCSS('background-color', 'rgb(147, 213, 182)')
  await expect(themes.locator('[data-preview=malachite-dark] .theme-swatch-secondary')).toHaveCSS('background-color', 'rgb(245, 197, 114)')
  await malachite.press('ArrowRight')
  await expect(aegean).toBeChecked()
  await expect(mode.getByRole('radio', { name: 'Dark' })).toBeChecked()
  expect(await theme(page)).toBe('aegean-dark')
  await page.reload()
  await expect(aegean).toBeChecked()
  await expect(page.locator('meta[name=theme-color]')).toHaveAttribute('content', '#132d42')

  await mode.getByRole('radio', { name: 'Light' }).check()
  await malachite.check()
  expect(await theme(page)).toBe('malachite-light')
  await expect(themes.locator('[data-preview=malachite-light] .theme-swatch-primary')).toHaveCSS('background-color', 'rgb(23, 101, 77)')
  await expect(themes.locator('[data-preview=malachite-light] .theme-swatch-secondary')).toHaveCSS('background-color', 'rgb(120, 73, 15)')
  await aegean.check()
  await expect(mode.getByRole('radio', { name: 'Light' })).toBeChecked()
  expect(await theme(page)).toBe('aegean-light')
  await mode.getByRole('radio', { name: 'System' }).check()
  await page.emulateMedia({ colorScheme: 'dark' })
  await expect.poll(() => theme(page)).toBe('aegean-dark')
  await expect(themes.locator('[data-preview="aegean-dark"]')).toBeVisible()
  await expect(aegean).toBeChecked()
  await page.emulateMedia({ colorScheme: 'light' })
  await expect.poll(() => theme(page)).toBe('aegean-light')
  await expect(themes.locator('[data-preview="aegean-light"]')).toBeVisible()
  await expect(aegean).toBeChecked()
})

test('the first paint uses Paper / Ink or the saved theme before the app loads', async ({ page }) => {
  await page.route(/\/assets\/.*\.js$/, (route) => route.abort())
  await page.emulateMedia({ colorScheme: 'dark' })
  await page.goto('/quire/#/library')
  expect(await theme(page)).toBe('ink')
  await expect(page.locator('meta[name=theme-color]')).toHaveAttribute('content', '#1a1612')

  await page.evaluate(() => {
    localStorage.setItem('quire-ui:theme-mode', 'light')
    localStorage.setItem('quire-ui:theme-light', 'midnight-light')
  })
  await page.reload()
  expect(await theme(page)).toBe('aegean-light')
  await expect(page.locator('meta[name=theme-color]')).toHaveAttribute('content', '#faf7ef')

  await page.evaluate(() => localStorage.setItem('quire-ui:theme-family', 'malachite'))
  await page.reload()
  expect(await theme(page)).toBe('malachite-light')
  await expect(page.locator('meta[name=theme-color]')).toHaveAttribute('content', '#f0f5f0')

  await page.evaluate(() => localStorage.setItem('quire-ui:theme-mode', 'system'))
  await page.reload()
  expect(await theme(page)).toBe('malachite-dark')
  await expect(page.locator('meta[name=theme-color]')).toHaveAttribute('content', '#17231e')
})

test('a theme kept by the earlier single picker carries over', async ({ page }) => {
  await page.addInitScript(() => { if (!sessionStorage.getItem('seeded')) { localStorage.setItem('quire-ui:theme', 'Midnight'); sessionStorage.setItem('seeded', '1') } })
  await page.goto('/quire/#/settings/appearance')
  expect(await theme(page)).toBe('aegean-dark')
  await expect(page.getByRole('group', { name: 'Mode' }).getByRole('radio', { name: 'Dark' })).toBeChecked()
  await expect(page.getByRole('group', { name: 'Theme', exact: true }).getByRole('radio', { name: 'Aegean' })).toBeChecked()
})

test('the original artwork and the curves can each use either palette and persist independently', async ({ page }) => {
  await page.emulateMedia({ colorScheme: 'light' })
  await page.goto('/quire/#/settings/appearance')
  const background = page.getByRole('group', { name: 'Background' })
  const shell = page.locator('.shell')
  const mask = () => shell.evaluate(element => getComputedStyle(element, '::before').maskImage)
  await expect(background).toHaveAccessibleDescription(/Reading pages stay unchanged/)
  await expect(background.getByRole('radio', { name: 'Original ink' })).toBeChecked()
  await expect(shell).toHaveAttribute('data-background', 'original')
  await expect.poll(() => shell.locator('.rail').evaluate(element => getComputedStyle(element, '::after').backgroundImage))
    .toContain('background-ink')
  expect(await theme(page)).toBe('paper')
  await background.getByRole('radio', { name: 'Printed curves' }).check()
  await page.getByRole('group', { name: 'Theme', exact: true }).getByRole('radio', { name: 'Malachite' }).check()
  expect(await theme(page)).toBe('malachite-light')
  await page.getByRole('link', { name: 'Library', exact: true }).click()
  await expect(shell).toHaveAttribute('data-background', 'curves')
  await expect.poll(mask).toContain('malachite-curves')
  await expect.poll(() => shell.locator('.library-heading').evaluate(element =>
    getComputedStyle(element, '::after').maskImage)).toContain('malachite-curves')
  await page.reload()
  await expect(shell).toHaveAttribute('data-background', 'curves')
  await expect.poll(mask).toContain('malachite-curves')
  await page.getByRole('link', { name: 'Settings', exact: true }).click()
  await page.getByRole('link', {name: 'Appearance', exact: true}).click()
  await background.getByRole('radio', { name: 'Plain' }).check()
  await expect(shell).toHaveAttribute('data-background', 'plain')
  await page.reload()
  await expect(page.getByRole('group', { name: 'Background' }).getByRole('radio', { name: 'Plain' })).toBeChecked()
  await page.getByRole('link', { name: 'Library', exact: true }).click()
  await expect.poll(mask)
    .toBe('none')
})

const languages = ['en', 'es', 'it', 'fr', 'de']
for (const width of [320, 1280]) {
  test(`no settings text overflows at ${width} px in any language`, async ({ page }) => {
    await signedIn(page)
    await page.setViewportSize({ width, height: 900 })
    await page.goto('/quire/#/settings')
    for (const lang of languages) {
      // Start each language with one real reload, directly on the index.
      await page.evaluate(code => {
        localStorage.setItem('quire-ui:language', code)
        history.replaceState(history.state, '', '#/settings')
      }, lang)
      await page.reload()
      // Measure the index and each real topic, including asynchronous controls.
      await expect(page.locator('.topic-index a[href="#/settings/catalogs"]')).toBeVisible()
      for (const topic of ['', 'appearance', 'reading', 'account', 'sync', 'catalogs', 'storage', 'ai', 'about']) {
        if (topic) {
          // Resolve on the actual DOM change instead of waiting for a retry
          // interval on every hash navigation. Keep the rendered visibility checks.
          await page.evaluate(id => {
            location.hash = '#/settings/' + id
          }, topic)
          await page.waitForFunction(id => document.getElementById('settings-' + id) !== null,
            topic, { timeout: 5000 })
          await expect(page.locator('#settings-' + topic)).toBeVisible()
        }
        if (topic === 'ai') await expect(page.locator('#settings-ai select')).toHaveCount(3)
        if (topic === 'catalogs') await expect(page.locator('#settings-catalogs li')).toHaveCount(3)
        if (topic === 'reading') await expect(page.locator('#settings-reading input[type=range]')).toHaveCount(3)
        // Read both palettes in a single browser call. Each layout read
        // synchronously flushes styles after the theme change.
        const layouts = await page.evaluate(() =>
          ['malachite-light', 'malachite-dark'].map(scheme => {
            document.documentElement.dataset.theme = scheme
            // A visually hidden name is clipped on purpose.
            const clipped = [...document.querySelectorAll<HTMLElement>('.settings *:not(.visually-hidden)')]
              .filter(element => element.getClientRects().length && element.scrollWidth > element.clientWidth + 1 && element.clientWidth > 0)
              .map(element => `${element.tagName.toLowerCase()}.${element.className}: ${element.textContent?.slice(0, 40)}`)
            const root = document.documentElement
            // Each control's box stays inside its panel.
            const outside = [...document.querySelectorAll<HTMLElement>('.settings .panel *:not(.visually-hidden)')].filter(element => {
              const panel = element.closest('.panel')!.getBoundingClientRect()
              const box = element.getBoundingClientRect()
              return box.width > 0 && (box.right > panel.right + 1 || box.left < panel.left - 1)
            }).map(element => `${element.tagName.toLowerCase()}.${element.className}: ${element.textContent?.slice(0, 40)}`)
            // A native select cuts its text without changing scrollWidth: compare it with a
            // copy holding only the chosen option, which takes the width that text needs.
            const cut = [...document.querySelectorAll<HTMLSelectElement>('.settings select')].filter(select => {
              if (!select.getClientRects().length) return false
              const copy = select.cloneNode(false) as HTMLSelectElement
              copy.append(new Option(select.selectedOptions[0]?.text ?? ''))
              Object.assign(copy.style, { position: 'absolute', visibility: 'hidden', width: 'max-content', maxWidth: 'none' })
              select.parentElement!.append(copy)
              const needed = copy.getBoundingClientRect().width
              copy.remove()
              return needed > select.getBoundingClientRect().width + 1
            }).map(select => `select: ${select.selectedOptions[0]?.text}`)
            return { scheme, overflow: { clipped: [...clipped, ...cut], outside, page: root.scrollWidth - root.clientWidth } }
          }))
        for (const { scheme, overflow } of layouts) {
          expect(overflow, `${lang} ${topic} ${scheme}`).toEqual({ clipped: [], outside: [], page: 0 })
        }
      }
      if (width === 320) {
        const nav = await page.evaluate(() => {
          document.documentElement.style.fontSize = '125%'
          return [...document.querySelectorAll<HTMLElement>('.rail nav a')].map(link =>
            Boolean(link.textContent?.trim()) && link.scrollWidth <= link.clientWidth + 1 &&
            link.getBoundingClientRect().bottom <= innerHeight + 1)
        })
        expect(nav, lang).toEqual([true, true, true, true])
      }
    }
  })
}

test('AI preferences save as they change, from the same account state, and a refused change is undone', async ({ page }) => {
  const server = await signedIn(page)
  // The AI tab's old address still leads to it.
  await page.goto('/quire/#/settings/insights')
  const ai = page.getByRole('region', { name: 'AI features' })
  await expect(ai).toBeFocused()
  const optIn = ai.getByRole('switch', { name: 'Enable AI insights and reader profiles' })
  await expect(optIn).toHaveAccessibleDescription(/configured AI provider/)
  await optIn.check()
  await expect.poll(() => server.puts.length).toBe(1)
  await ai.getByRole('combobox', { name: 'Tone' }).selectOption('scholarly')
  await ai.getByRole('combobox', { name: 'Insight language' }).selectOption('it')
  await ai.getByRole('combobox', { name: 'Provider' }).selectOption('careful')
  await expect.poll(() => server.preferences).toEqual({
    ai_enabled: true, provider_id: 'careful', style: { tone: 'scholarly', language: 'it' },
  })
  expect(server.puts.at(-1)).toMatchObject({ provider_id: 'careful' })
  await page.reload()
  const reloaded = page.getByRole('region', { name: 'AI features' })
  await expect(reloaded.getByRole('switch', { name: 'Enable AI insights and reader profiles' })).toBeChecked()
  await expect(reloaded.getByRole('combobox', { name: 'Tone' })).toHaveValue('scholarly')
  await expect(reloaded.getByRole('combobox', { name: 'Insight language' })).toHaveValue('it')
  await expect(reloaded.getByRole('combobox', { name: 'Provider' })).toHaveValue('careful')
})

test('an AI preference the server refuses goes back and says so', async ({ page }) => {
  await signedIn(page, { failPreferences: true })
  await page.goto('/quire/#/settings/ai')
  const ai = page.getByRole('region', { name: 'AI features' })
  await ai.getByRole('combobox', { name: 'Tone' }).selectOption('casual')
  await expect(ai.getByRole('alert')).toContainText('the previous setting is kept')
  await expect(ai.getByRole('combobox', { name: 'Tone' })).toHaveValue('neutral')
})

test('reading defaults set in settings are the ones the reader opens with', async ({ page }) => {
  await page.goto('/quire/#/library')
  await page.locator('input[type=file]').setInputFiles(book())
  await expect(page.getByRole('heading', { name: 'Settings Fixture' })).toBeVisible()
  await page.goto('/quire/#/settings/reading')
  const reading = page.getByRole('region', { name: 'Reading' })
  await reading.getByRole('combobox', { name: 'Font' }).selectOption('sans')
  await reading.getByRole('combobox', { name: 'Palette' }).selectOption('midnight-light')
  await reading.getByRole('slider', { name: 'Text size' }).fill('24')
  await expect(reading.locator('output').first()).toHaveText('24 px')
  await page.reload()
  await expect(page.getByRole('region', { name: 'Reading' }).getByRole('combobox', { name: 'Font' })).toHaveValue('sans')
  await expect(page.getByRole('region', { name: 'Reading' }).getByRole('slider', { name: 'Text size' })).toHaveValue('24')
  await page.goto('/quire/#/library')
  await page.getByRole('button', { name: /Settings Fixture/ }).first().click()
  await page.getByRole('button', { name: 'Read', exact: true }).click()
  await page.getByRole('button', { name: 'Appearance', exact: true }).click()
  await expect(page.getByLabel('Font')).toHaveValue('sans')
  await expect(page.getByLabel('Palette')).toHaveValue('midnight-light')
  await expect(page.getByLabel('Text size')).toHaveValue('24')
})

test('saved catalogs reorder and remove from settings through the account', async ({ page }) => {
  const server = await signedIn(page)
  await page.goto('/quire/#/settings/catalogs')
  const catalogs = page.getByRole('region', { name: 'Catalogs' })
  await expect(catalogs.getByRole('listitem')).toHaveCount(3)
  await catalogs.getByRole('button', { name: 'Move Home shelf up' }).click()
  await expect.poll(() => server.orders).toEqual([[
    '6c1f6a4e-0000-4000-8000-000000000001', '6c1f6a4e-0000-4000-8000-000000000003', '6c1f6a4e-0000-4000-8000-000000000002',
  ]])
  await expect(catalogs.getByRole('listitem').nth(1)).toContainText('Home shelf')
  await catalogs.getByRole('button', { name: 'Remove Project Gutenberg' }).click()
  await page.getByRole('alertdialog').getByRole('button', { name: 'Remove' }).click()
  await expect(catalogs.getByRole('listitem')).toHaveCount(2)
  expect(server.deletes).toEqual(['6c1f6a4e-0000-4000-8000-000000000001'])
  await page.reload()
  await expect(page.getByRole('region', { name: 'Catalogs' }).getByRole('listitem').first()).toContainText('Home shelf')
})

test('a catalog moves several places from the keyboard without finding its button again', async ({ page }) => {
  const server = await signedIn(page)
  await page.goto('/quire/#/settings/catalogs')
  const catalogs = page.getByRole('region', { name: 'Catalogs' })
  const down = catalogs.getByRole('button', { name: 'Move Project Gutenberg down' })
  await down.focus()
  await page.keyboard.press('Enter')
  await expect(catalogs.getByRole('listitem').nth(1)).toContainText('Project Gutenberg')
  await expect(down).toBeFocused()
  await page.keyboard.press('Enter')
  await expect(catalogs.getByRole('listitem').nth(2)).toContainText('Project Gutenberg')
  expect(server.orders).toHaveLength(2)
  // At the end of the list only the other arrow is left.
  await expect(catalogs.getByRole('button', { name: 'Move Project Gutenberg up' })).toBeFocused()
})

test('an on switch differs from an off one in high contrast colours', async ({ page, browserName }) => {
  test.skip(browserName !== 'chromium', 'Only Chromium draws emulated forced colours.')
  await signedIn(page)
  await page.emulateMedia({ forcedColors: 'active' })
  await page.goto('/quire/#/settings/ai')
  const toggle = page.getByRole('switch', { name: /Enable AI insights/ })
  const look = () => toggle.evaluate(element => {
    const track = getComputedStyle(element), thumb = getComputedStyle(element, '::after')
    return { track: track.backgroundColor, border: track.borderTopWidth, thumb: thumb.backgroundColor }
  })
  await expect(toggle).not.toBeChecked()
  const off = await look()
  expect(off.border).toBe('1px')
  expect(off.thumb).not.toBe(off.track)
  await toggle.check()
  await page.waitForTimeout(300)
  const on = await look()
  expect(on.track).not.toBe(off.track)
  expect(on.thumb).not.toBe(on.track)
})

test('books added from a file keep their files, synced or still waiting to upload', async ({ page }) => {
  const server = await signedIn(page)
  await page.goto('/quire/#/library')
  await page.locator('input[type=file]').setInputFiles(book('Synced Fixture'))
  await expect(page.getByRole('heading', { name: 'Synced Fixture' })).toBeVisible()
  await page.goto('/quire/#/library')
  // The server turns this upload down for now, so it waits in this browser.
  server.refuseUploads.add('Waiting Fixture')
  await page.locator('input[type=file]').setInputFiles(book('Waiting Fixture'))
  await expect(page.getByRole('heading', { name: 'Waiting Fixture' })).toBeVisible()
  await page.goto('/quire/#/settings/sync')
  await page.getByRole('region', { name: 'Sync' }).getByRole('button', { name: 'Sync now' }).click()
  await page.goto('/quire/#/settings/storage')
  await expect.poll(() => server.rows.map(row => row.title)).toEqual(['Synced Fixture'])
  const storage = page.getByRole('region', { name: 'Storage and offline' })
  await expect(storage.locator('dl.facts > div').filter({ hasText: 'Downloaded books' }).getByRole('definition')).toHaveText('2')
  // The account holds the synced book's details, not its file: neither file can come back.
  await expect(storage.getByRole('button', { name: 'Remove all', exact: true })).toHaveCount(0)
})

test('a book imported without an account is never offered for removal', async ({ page }) => {
  await page.goto('/quire/#/library')
  await page.locator('input[type=file]').setInputFiles(book('Local Fixture'))
  await expect(page.getByRole('heading', { name: 'Local Fixture' })).toBeVisible()
  await page.goto('/quire/#/settings/storage')
  const storage = page.getByRole('region', { name: 'Storage and offline' })
  await expect(storage.locator('dl.facts > div').filter({ hasText: 'Downloaded books' }).getByRole('definition')).toHaveText('1')
  await expect(storage.getByRole('button', { name: 'Remove all', exact: true })).toHaveCount(0)
})

test('a catalog order refused because the list changed elsewhere goes through on the next try', async ({ page }) => {
  const server = await signedIn(page, { listChangedElsewhere: true })
  await page.goto('/quire/#/settings/catalogs')
  const catalogs = page.getByRole('region', { name: 'Catalogs' })
  await catalogs.getByRole('button', { name: 'Move Home shelf up' }).click()
  await expect(catalogs.getByRole('alert')).toContainText('Quinio could not change the order')
  await expect(catalogs.getByRole('listitem')).toHaveCount(4)
  await catalogs.getByRole('button', { name: 'Move Home shelf up' }).click()
  await expect(catalogs.getByRole('listitem').nth(1)).toContainText('Home shelf')
  expect(server.orders.at(-1)).toHaveLength(4)
  await expect(catalogs.getByRole('alert')).toHaveCount(0)
})

test('the saved theme is on the page before the app itself loads', async ({ page }) => {
  await page.emulateMedia({ colorScheme: 'light' })
  await page.goto('/quire/#/settings')
  await page.evaluate(() => {
    localStorage.setItem('quire-ui:theme-mode', 'dark')
    localStorage.setItem('quire-ui:theme-dark', 'midnight')
  })
  // Without the app's code, only the page's own first lines can set the theme.
  await page.route('**/assets/*.js', route => route.abort())
  await page.reload()
  expect(await theme(page)).toBe('aegean-dark')
  await expect(page.locator('meta[name=theme-color]')).toHaveAttribute('content', '#132d42')
})

test('a server without AI shows no AI settings', async ({ page }) => {
  await signedIn(page, { noAi: true })
  await page.goto('/quire/#/settings')
  await expect(page.getByRole('link', { name: 'Catalogs', exact: true })).toBeVisible()
  await expect(page.getByRole('region', { name: 'AI features' })).toHaveCount(0)
  await expect(page.getByRole('link', { name: 'AI features' })).toHaveCount(0)
})

test('grouped settings open one topic, preserve deep links and return to the index', async ({page}) => {
  await signedIn(page)
  await page.goto('/quire/#/settings')
  const index = page.getByRole('navigation', {name: 'Settings sections'})
  await expect(index.getByRole('link', {name: 'Reading goal'})).toHaveAttribute('href', '#/profile/statistics')
  await index.getByRole('link', {name: 'Account', exact: true}).click()
  await expect(page.getByRole('region', {name: 'Account'})).toBeFocused()
  await expect(page.getByRole('button', {name: 'Sign out', exact: true})).toBeVisible()
  await expect(page.getByRole('region', {name: 'Appearance'})).toHaveCount(0)
  await page.getByRole('link', {name: 'Back', exact: true}).click()
  await index.getByRole('link', {name: 'What’s new'}).click()
  await expect(page.getByRole('heading', {name: 'What’s new'})).toBeVisible()
  await page.goBack()
  await expect(index).toBeVisible()
})

test('sync reports a lost connection and disables manual retries until the network returns', async ({page,context}) => {
  await signedIn(page)
  await page.goto('/quire/#/settings/sync')
  const sync = page.getByRole('button',{name:'Sync now',exact:true})
  const status = page.locator('.sync-summary')
  await expect(sync).toBeEnabled()
  await expect(status).toContainText('Last sync this session')
  await context.setOffline(true)
  await expect(status).toContainText('Offline')
  await expect(sync).toBeDisabled()
  await page.setViewportSize({width:375,height:720})
  await expect(page.locator('.mobile-state')).toHaveText('Offline')
  await context.setOffline(false)
  await expect(sync).toBeEnabled()
})
