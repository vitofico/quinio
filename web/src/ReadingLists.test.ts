// @vitest-environment node
import 'fake-indexeddb/auto'
import { expect, it } from 'vitest'
import { type Progress, type ShelfBook, openReplica } from './data'
import { membership, move, verifyFile } from './ReadingLists'
import { findProgress, indexProgress } from './Shelf'
import { pullActivity, pushActivity } from './discovery/useReadingActivitySync'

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

it('keeps its own uploads without a new download only when no other device wrote in between', async () => {
  const signal = new AbortController().signal
  const row = { id: 'a', bookId: 'b', title: 'Book', startedAt: 1234, utcOffsetMinutes: 60, seconds: 100 }
  const answer = (revision?: string) => async () =>
    new Response(null, { status: 204, headers: revision ? { 'X-Reading-Activity-Revision': revision } : {} })
  const history = await pullActivity(async () =>
    Response.json({ sessions: [], cleared_before: 0, revision: 0, removed: [], next: null }), signal)
  await pushActivity(answer('1'), signal, history, [row])
  await pushActivity(answer('2'), signal, history, [{ ...row, id: 'b', words: 20 }])
  expect(history.revision).toBe(2)
  expect([...history.remote.values()]).toEqual([row, { ...row, id: 'b', words: 20 }])
  for (const revision of ['4', '5', undefined]) await pushActivity(answer(revision), signal, history, [{ ...row, id: 'c' }])
  expect(history.revision).toBe(2)
  expect(history.remote.has('c')).toBe(false)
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

it('never lends an isolated edition position to another file sharing its metadata ID', () => {
  const isolated = new Set([position.document.content_hash])
  const legacy = {...position, document: {...position.document, content_hash:'legacy'}}
  const rows = [position, legacy]
  const lookup = indexProgress(rows, isolated)
  expect(lookup(book)).toBe(legacy)
  expect(findProgress(book, rows, isolated)).toBe(legacy)
  expect(lookup({...book,editionConflict:true})).toBeUndefined()
  expect(lookup({...book,key:'other',localOnly:true})).toBe(position)
  expect(findProgress(book,[position],isolated)).toBeUndefined()
})

import {mergeLists, parseLists} from './ReadingLists'
import {nextVolume} from './Shelf'

it('merges portable queue and collection entries by normalized edition, retaining gaps', () => {
  const keys = ['a'.repeat(32), 'b'.repeat(32), 'c'.repeat(32)]
  const incoming = parseLists(JSON.stringify({
    format:'quinio-reading-lists', version:1, queue:[...keys, keys[1].toUpperCase()],
    collections:[{name:'Islands', keys}], searches:[],
  }))
  expect(mergeLists(incoming, incoming)).toEqual({...incoming, queue:keys})
  expect(() => parseLists(JSON.stringify({version:1, queue:['file:///private']}))).toThrow()
})

it('selects fractional volumes first, retaining ties and skipping unknown positions', () => {
  const series = [1,1.5,2,2,null].map((series_index, i) => ({
    book: {...book, key:String(i), series_name:'Quinio', series_index},
    p: i ? undefined : {...position, finished_at: '2026-01-01'},
  }))
  expect(nextVolume(series).map(b=>b.key)).toEqual(['1'])
  expect(nextVolume(series.filter(b=>b.book.series_index!==1.5)).map(b=>b.key)).toEqual(['2','3'])
})

it('matches indexed and direct progress results for 5000 rows', () => {
  const rows = Array.from({length:5000}, (_,i) => ({...position, document:{content_hash:String(i)}}))
  const lookup = indexProgress(rows)
  expect(rows.every(p => {
    const b = {...book, key:p.document.content_hash}
    return lookup(b) === findProgress(b, rows)
  })).toBe(true)
})

it('merges reordered facets as the same search', () => {
  const lists = (facets: {author:string; language:string}) => parseLists(JSON.stringify({
    format:'quinio-reading-lists',version:1,queue:[],collections:[],
    searches:[{sort:'Title',filter:'Unread',search:'x',facets}],
  }))
  const merged = mergeLists(lists({author:'A',language:'en'}),lists({language:'en',author:'A'}))
  expect(merged.searches).toHaveLength(1)
})
