import { expect, it } from 'vitest'
import { bookFile } from './download'

it('names a download after its book and falls back without a usable title', () => {
  const name = (title?: string | null) => bookFile(title, ' - notes.md', 'quinio-notebook.md')
  expect(name('Dune')).toBe('Dune - notes.md')
  expect(name('AC/DC: "Live"\n1992')).toBe('AC DC Live 1992 - notes.md')
  expect(name('😀'.repeat(150))).toBe('😀'.repeat(100) + ' - notes.md')
  for (const empty of [undefined, null, '', ' / ']) expect(name(empty)).toBe('quinio-notebook.md')
})
