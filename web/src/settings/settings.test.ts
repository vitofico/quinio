// @vitest-environment node
import { describe, expect, it } from 'vitest'
import { readBackgroundStyle, readThemeChoice, resolveTheme, themeFamilies } from './theme'
import { settingsLabels } from './labels'
import { removableDownloads } from './Storage'
import { palettes, sanitizePreferences } from '../reader/preferences'

const from = (values: Record<string, string>) => (key: string) => values[key] ?? null

describe('app theme', () => {
  it('starts on System with Paper / Ink and the original artwork', () => {
    expect(readThemeChoice(from({}))).toEqual({ mode: 'system', family: 'paper-ink' })
    expect(readBackgroundStyle(null)).toBe('original')
  })

  it('keeps saved artwork choices and gives the legacy switch its original meaning', () => {
    expect(['on', 'off', 'original', 'curves', 'plain', 'unknown'].map(readBackgroundStyle))
      .toEqual(['original', 'plain', 'original', 'curves', 'plain', 'original'])
  })

  it('maps the earlier picker values to current appearance', () => {
    expect(readThemeChoice(from({ theme: 'Sage' }))).toEqual({ mode: 'light', family: 'aegean' })
    expect(readThemeChoice(from({ theme: 'Midnight' }))).toEqual({ mode: 'dark', family: 'aegean' })
    expect(readThemeChoice(from({ theme: 'Midnight', 'theme-light': 'paper' })))
      .toEqual({ mode: 'dark', family: 'aegean' })
    expect(readThemeChoice(from({ theme: 'System' }))).toEqual({ mode: 'system', family: 'paper-ink' })
  })

  it('keeps the fixed mode of a mixed pair and replaces retired palettes with Aegean', () => {
    const mixed = { 'theme-light': 'paper', 'theme-dark': 'midnight' }
    expect(readThemeChoice(from({ ...mixed, 'theme-mode': 'light' }))).toEqual({ mode: 'light', family: 'paper-ink' })
    expect(readThemeChoice(from({ ...mixed, 'theme-mode': 'dark' }))).toEqual({ mode: 'dark', family: 'aegean' })
    expect(readThemeChoice(from({ ...mixed, 'theme-mode': 'system' }))).toEqual({ mode: 'system', family: 'aegean' })
    expect(readThemeChoice(from({ 'theme-light': 'midnight-light', 'theme-mode': 'light' })))
      .toEqual({ mode: 'light', family: 'aegean' })
    expect(readThemeChoice(from({ 'theme-light': 'malachite-light', 'theme-dark': 'malachite-dark' })))
      .toEqual({ mode: 'system', family: 'malachite' })
  })

  it('prefers the stored family and ignores invalid values', () => {
    expect(readThemeChoice(from({ 'theme-family': 'malachite', 'theme-mode': 'dark', 'theme-dark': 'midnight' })))
      .toEqual({ mode: 'dark', family: 'malachite' })
    expect(readThemeChoice(from({ 'theme-family': 'toString', 'theme-mode': 'sepia', 'theme-light': 'ink', 'theme-dark': 'paper' })))
      .toEqual({ mode: 'system', family: 'paper-ink' })
  })

  it('uses the right variant for all families and modes', () => {
    for (const [family, { light, dark }] of Object.entries(themeFamilies)) {
      const choice = { mode: 'system', family: family as keyof typeof themeFamilies } as const
      expect(resolveTheme(choice, false)).toBe(light)
      expect(resolveTheme(choice, true)).toBe(dark)
      expect(resolveTheme({ ...choice, mode: 'light' }, true)).toBe(light)
      expect(resolveTheme({ ...choice, mode: 'dark' }, false)).toBe(dark)
    }
  })
})

it('opens a saved Sage reading palette in Daybreak', () => {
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
