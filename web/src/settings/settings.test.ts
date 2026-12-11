import { describe, expect, it } from 'vitest'
import { readBackgroundStyle, readThemeChoice, resolveTheme } from './theme'
import { settingsLabels } from './labels'
import { removableDownloads } from './Storage'
import { palettes, sanitizePreferences } from '../reader/preferences'

const from = (values: Record<string, string>) => (key: string) => values[key] ?? null

describe('app theme', () => {
  it('starts on System, with Malachite in both modes and the original artwork', () => {
    expect(readThemeChoice(from({}))).toEqual({ mode: 'system', light: 'malachite-light', dark: 'malachite-dark' })
    expect(readBackgroundStyle(null)).toBe('original')
  })

  it('keeps saved artwork choices and gives the legacy switch its original meaning', () => {
    expect(['on', 'off', 'original', 'curves', 'plain', 'unknown'].map(readBackgroundStyle))
      .toEqual(['original', 'plain', 'original', 'curves', 'plain', 'original'])
  })

  it('maps the earlier picker values to current appearance', () => {
    expect(readThemeChoice(from({ theme: 'Sage' }))).toEqual({ mode: 'light', light: 'midnight-light', dark: 'ink' })
    expect(readThemeChoice(from({ theme: 'Midnight' }))).toEqual({ mode: 'dark', light: 'paper', dark: 'midnight' })
    expect(readThemeChoice(from({ theme: 'System' }))).toEqual({ mode: 'system', light: 'paper', dark: 'ink' })
  })

  it('prefers the stored choice, and ignores values it does not know', () => {
    expect(readThemeChoice(from({ theme: 'Ink', 'theme-mode': 'system', 'theme-light': 'sage', 'theme-dark': 'midnight' })))
      .toEqual({ mode: 'system', light: 'midnight-light', dark: 'midnight' })
    expect(readThemeChoice(from({ 'theme-mode': 'sepia', 'theme-light': 'ink', 'theme-dark': 'paper' })))
      .toEqual({ mode: 'system', light: 'malachite-light', dark: 'malachite-dark' })
  })

  it('in System follows the device with the chosen light and dark theme', () => {
    const choice = { mode: 'system', light: 'midnight-light', dark: 'midnight' } as const
    expect(resolveTheme(choice, false)).toBe('midnight-light')
    expect(resolveTheme(choice, true)).toBe('midnight')
    expect(resolveTheme({ ...choice, mode: 'light' }, true)).toBe('midnight-light')
    expect(resolveTheme({ ...choice, mode: 'dark' }, false)).toBe('midnight')
  })
})

it('opens a saved Sage reading palette in Midnight Light', () => {
  expect(palettes).not.toHaveProperty('sage')
  expect(sanitizePreferences({ palette: 'sage', size: 23 })).toMatchObject({
    palette: 'midnight-light', size: 23,
  })
})

describe('settings text', () => {
  it('has every string in Spanish, Italian, French and German, without long dashes', () => {
    for (const [english, translations] of Object.entries(settingsLabels)) {
      expect(translations, english).toHaveLength(4)
      for (const text of [english, ...translations]) {
        expect(text.trim(), english).not.toBe('')
        expect(text, english).not.toContain('—')
      }
      for (const placeholder of english.match(/\{\w+\}/g) ?? []) {
        for (const text of translations) expect(text, english).toContain(placeholder)
      }
    }
  })
})

describe('removing all downloads', () => {
  it('clears only files Quinio can fetch again from a catalog', () => {
    const book = (key: string, synced: boolean, localOnly: boolean, opds_href?: string, hasDownload = true) =>
      ({ key, synced, localOnly, opds_href, hasDownload })
    const catalog = 'https://books.example.org/opds/download/7/epub/'
    const books = [
      book('from a catalog', true, false, catalog),
      book('added from a file, details synced', true, false),
      book('imported here, never uploaded', false, true),
      book('waiting to upload', false, false, catalog),
      book('kept in this browser beside the account edition', true, true, catalog),
      book('not downloaded', true, false, catalog, false),
    ]
    expect(removableDownloads(books).map((b) => b.key)).toEqual(['from a catalog'])
  })

  it('also clears books the server keeps, while it offers them', () => {
    const books = [
      { key: 'kept on the server', synced: true, localOnly: false, hasDownload: true, hosted_book_id: 'b1' },
      { key: 'only here', synced: true, localOnly: false, hasDownload: true, hosted_book_id: null },
    ]
    expect(removableDownloads(books, true).map((b) => b.key)).toEqual(['kept on the server'])
    expect(removableDownloads(books)).toEqual([])
  })
})
