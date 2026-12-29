import { describe, expect, it } from 'vitest'
import type { Highlight } from './data'
import { notebook, passageSearch } from './notebook'
const row = (id: string, patch: Partial<Highlight> = {}): Highlight => ({
  id, document: {content_hash: 'edition', metadata_id: 'book'}, book_title: 'È un libro', book_author: '作者',
  text: 'Una frase\n第二行', comment: 'Privato\nseconda riga', locator: '{"href":"chapter"}',
  colour: 'YELLOW', created_at: 10, updated_at: 20, ...patch,
})
describe('portable notebook', () => {
  it('exports live notes deterministically with Unicode, edition and locations', () => {
    const parsed = JSON.parse(notebook([row('b'), row('deleted', {deleted_at: 30}), row('a', {created_at: 1})], 'json'))
    expect(parsed.version).toBe(1)
    expect(parsed.passages.map((item: {id: string}) => item.id)).toEqual(['a', 'b'])
    expect(parsed.passages[0]).toMatchObject({text: 'Una frase\n第二行', author: '作者', comment: 'Privato\nseconda riga', edition: 'edition', locator: '{"href":"chapter"}'})
  })
  it('redacts private comments and location metadata in both formats', () => {
    for (const format of ['md', 'json'] as const) {
      const output = notebook([row('one')], format, false, false)
      expect(output).not.toContain('Privato')
      expect(output).not.toContain('chapter')
      expect(output).toContain('第二行')
    }
  })
  it('refreshes normalized fields after an edit and excludes deletions', () => {
    const matches = passageSearch(), original = row('one')
    expect(matches(original, 'privato')).toBe(true)
    expect(matches({...original, comment: 'changed', updated_at: 21}, 'privato')).toBe(false)
    expect(matches({...original, deleted_at: 22}, '')).toBe(false)
  })
})

import golden from '../../contracts/notebook.v1.json'

it('matches the Android quotation-only export verbatim as parsed JSON', () => {
  const item = row('a16daed0-0e91-4efb-9077-c009d2e90000', {
    book_title:'L’isola', book_author:'Ada Reader', text:'海 · Mañana 🌊', created_at:1,
    document:{content_hash:'0123456789abcdef0123456789abcdef'},
  })
  expect(JSON.parse(notebook([item], 'json', false, false))).toEqual(golden)
})

it('preserves bounded Unicode quote context only by explicit choice', () => {
  const items = Array.from({length:10}, (_, i) => row(crypto.randomUUID(), {
    created_at:i, locator:JSON.stringify({href:'café', text:{before:'🌊'.repeat(90) + i,after:'後'}}),
  }))
  const data = JSON.parse(notebook(items, 'jsonld', false, true))
  expect(data).toHaveLength(10)
  expect([...data[0].target.selector.prefix]).toHaveLength(64)
  expect(data[1].target.selector.prefix).not.toEqual(data[0].target.selector.prefix)
  expect(data[0].target.selector.exact).toContain('第二行')
  expect(data[0].target.source).toContain('#caf%C3%A9')
  const redacted = notebook(items, 'jsonld', false, false)
  expect(redacted).not.toMatch(/prefix|suffix|Privato|caf%C3/)
})

it('matches cross-field terms and preserves order inside a quoted phrase', () => {
  const test = passageSearch(), item = row('one')
  expect(test(item, '  seconda   libro ')).toBe(true)
  expect(test(item, '"seconda riga" libro')).toBe(true)
  expect(test(item, '"riga seconda"')).toBe(false)
})

it('requires a quoted phrase to occur within one field', () => {
  const match = passageSearch(), note = row('a',{text:'end',comment:'start'})
  expect(match(note,'"end start"')).toBe(false)
  expect(match(note,'end start')).toBe(true)
})

it('writes each book once in the Markdown file, in title order, with its passages below', () => {
  const passage = (id: string, title: string, text: string) =>
    row(id, {book_title: title, text, comment: null, locator: '', document: {content_hash: title === 'Zadig' ? 'a' : 'b'}})
  const text = notebook([passage('1', 'Zadig', 'one'), passage('2', 'Émile', 'two'), passage('3', 'Zadig', 'three'), passage('4', 'Émile', 'four')], 'md')
  expect(text).toBe('# Quinio\n\n## Émile — 作者\n\nEdition: b\n\n> two\n\n> four\n\n---\n\n## Zadig — 作者\n\nEdition: a\n\n> one\n\n> three\n')
})

it('finds an accented name from plain letters, also inside a quoted phrase', () => {
  const match = passageSearch(), note = row('a', {book_author: 'Gabriel García Márquez'})
  expect(match(note, 'garcia')).toBe(true)
  expect(match(note, '"garcia marquez"')).toBe(true)
  expect(match(row('b', {book_author: 'Garcia'}), 'García')).toBe(true)
})
