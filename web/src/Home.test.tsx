import { expect, it } from 'vitest'
import { homeSelection } from './Home'
import { searchLibrary } from './ShellTools'
import { empty } from './useReplica'
import type { Highlight, Progress, ShelfBook } from './data'
const book = (key: string): ShelfBook => ({
  key,
  title: key,
  hasDownload: true,
  localOnly: false,
  synced: true,
})
const progress = (key: string, day: number): Progress => ({
  locator: '',
  percent: 0.4,
  document: { content_hash: key },
  client_updated_at: new Date(day * 86400000).toISOString(),
})
it('promotes only active books and honors queue order and scheduled pauses', () => {
  const data = {
    ...empty,
    books: ['first', 'new', 'old', 'done', 'paused', 'queued'].map(book),
    progress: [
      progress('old', 1),
      progress('new', 2),
      { ...progress('done', 3), finished_at: '2026-01-03' },
      progress('paused', 4),
    ],
  }
  const picked = homeSelection(data, {
    queue: ['paused', 'done', 'queued', 'old', 'missing'],
    dates: { paused: { day: '2999-01-01', paused: true, note: '' } },
    collections: [],
    searches: [],
  })
  expect(picked.current.map((r) => r.book.key)).toEqual(['new', 'old'])
  expect(picked.queue.map((b) => b.key)).toEqual(['queued', 'first'])
})
it('does not resume an edition through an isolated identifier', () => {
  const row = progress('isolated', 1)
  row.document.metadata_id = 'same'
  const data = {
    ...empty,
    books: [{ ...book('other'), metadata_id: 'same' }],
    progress: [row],
    isolatedEditions: new Set(['isolated']),
  }
  expect(homeSelection(data).current).toEqual([])
})
it('finds accents, authors and series together while respecting deleted passages', () => {
  const note: Highlight = {
    id: 'n',
    text: 'words',
    comment: 'rare idea',
    locator: '',
    book_title: 'Memoir',
    created_at: 1,
    updated_at: 1,
    colour: 'GREEN',
    document: { content_hash: 'a' },
  }
  const data = {
    ...empty,
    books: [{ ...book('a'), author: 'Cortázar', series_name: 'Ficciones' }],
    highlights: [note, { ...note, id: 'deleted', deleted_at: 3 }],
  }
  expect(searchLibrary(data, 'ficciones cortaZar').books).toHaveLength(1)
  expect(searchLibrary(data, 'idea memoir').notes).toEqual([note])
})
