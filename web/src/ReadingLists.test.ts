// @vitest-environment node
import 'fake-indexeddb/auto'
import { expect, it } from 'vitest'
import { type Progress, type ShelfBook, openReplica } from './data'
import { membership, move, verifyFile } from './ReadingLists'
import { findProgress, indexProgress } from './Shelf'
import { pullActivity } from './discovery/useReadingActivitySync'

const book: ShelfBook = {
  key: 'local', title: 'Libraries', metadata_id: 'id', localOnly: false, synced: false, hasDownload: false,
}
const position: Progress = {
  document: { metadata_id: 'id', content_hash: 'other' }, client_updated_at: '2026-01-01T10:00:00Z',
  locator: 'one', percent: 0.1,
}

it('keeps hash priority, first metadata match and strict local edition matching', () => {
  const duplicate = { ...position, locator: 'two' }
  const exact = { ...position, document: { content_hash: book.key }, locator: 'hash' }
  for (const rows of [[position, duplicate], [position, exact, duplicate], []]) {
    const lookup = indexProgress(rows)
    for (const localOnly of [true, false]) {
      const row = { ...book, localOnly }
      expect(lookup(row)).toBe(findProgress(row, rows))
    }
  }
})

it('persists queue order across two tabs and reopening without writing progress', async () => {
  const id = crypto.randomUUID()
  const a = await openReplica(id), b = await openReplica(id)
  try {
    await Promise.all([a, b].map((replica, i) => replica.updatePreference<string[]>('list', old => [...old ?? [], String(i)])))
    await a.updatePreference<string[]>('list', old => move([...old!, 'third'], 'third', -1))
  } finally { a.close(); b.close() }
  const c = await openReplica(id)
  try {
    const saved = await c.getPreference<string[]>('list')
    expect(saved).toHaveLength(3)
    expect(saved?.[1]).toBe('third')
    expect((await c.snapshot()).progress).toEqual([])
    expect(await verifyFile(c, book)).toBe(false)
  } finally { c.close() }
})

it('removing a collection membership leaves other collections untouched', () => {
  const lists = membership(membership([], 'A', ['one'], true), 'B', ['one', 'two'], true)
  expect(membership(lists, 'A', ['one'], false)).toEqual([{ name: 'B', keys: ['one', 'two'] }])
})

it('reuses unchanged activity only for the same revision and rejects torn snapshots', async () => {
  const signal = new AbortController().signal
  const page = { sessions: [], cleared_before: 0, revision: 4, removed: ['a'], next: null }
  const first = await pullActivity(async () => Response.json(page), signal)
  const idle = await pullActivity(async url => {
    expect(url).toContain('known_revision=4')
    return Response.json({ ...page, unchanged: true })
  }, signal, first)
  expect(idle).toBe(first)
  await expect(pullActivity(async url => Response.json(url.includes('after=') ?
    { ...page, revision: 5 } : { ...page, next: 'more' }), signal)).rejects.toThrow('changed')
})

it('a deleted activity cannot be restored by a late write from another tab', async () => {
  const id = crypto.randomUUID()
  const a = await openReplica(id), b = await openReplica(id)
  try {
    const { generation } = await a.readReadingRecording()
    const row = { id: 'a', bookId: 'b', title: 'Book', startedAt: 1234, utcOffsetMinutes: 0, seconds: 100 }
    await a.saveReadingSession(row, generation)
    await a.saveReadingSession({...row, id: 'b'}, generation)
    await b.removeReadingSessions(['a'])
    await a.saveReadingSession(row, generation)
    expect((await b.readingStatistics())[1].map(s => s.id)).toEqual(['b'])
  } finally { a.close(); b.close() }
})
