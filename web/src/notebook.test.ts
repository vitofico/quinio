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
