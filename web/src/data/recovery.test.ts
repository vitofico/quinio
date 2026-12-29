// @vitest-environment node
import 'fake-indexeddb/auto'
import { afterEach, expect, it, vi } from 'vitest'
import { canSyncHighlight, EditionConflict, openReplica, type Highlight, type Progress, type Replica, type SyncTransport } from './index'
import { result, transaction } from './storage'
import { type Queued } from './wire'

const document = {content_hash: 'edition', metadata_id: 'same'}
const book = {key: 'edition', ...document, title: 'Book'}
const note: Highlight = {id: 'passage', document, locator: '{}', text: 'Quote', book_title: 'Book', colour: 'YELLOW', created_at: 1, updated_at: 1}
const point: Progress = {document, locator: 'page', percent: .2, client_updated_at: '2026-01-01T10:00:00Z'}
const later = {...point, locator: 'next', percent: .7, client_updated_at: '2026-01-02T10:00:00Z'}
const empty = (path: string) => Response.json(path.startsWith('/sync/v1/highlights?')
  ? {items: [], next_cursor: '0', has_more: false} : {items: []})
const stores: Replica[] = []
async function open(api?: SyncTransport, namespace: string = crypto.randomUUID(), connected = true) {
  const store = await openReplica(namespace, api, {syncEnabled: connected})
  stores.push(store)
  return store
}
afterEach(() => {
  for (const store of stores.splice(0)) store.close()
  vi.restoreAllMocks()
  vi.useRealTimers()
})

it('upgrades a populated version-one library and checks only matching candidates', async () => {
  const namespace = crypto.randomUUID()
  const request = indexedDB.open('quire-web:' + namespace, 1)
  request.onupgradeneeded = () => {
    for (const name of ['books','epubs','library','progress','highlights','localProgress','localHighlights','queue','settings']) {
      request.result.createObjectStore(name)
    }
  }
  const db = await result(request)
  await transaction(db, ['books', 'epubs', 'queue'], 'readwrite', async store => {
    store('books').put({book, localOnly: false}, book.key)
    store('epubs').put({bytes: new Uint8Array([9]).buffer, type: 'application/epub+zip'}, book.key)
    const entry: Queued = {kind: 'progress', value: point, key: 'progress:edition', timestamp: 'now', id: 'legacy'}
    store('queue').put(entry, entry.key)
    for (let i=0; i<5000; i++) store('books').put({book: {key: String(i), metadata_id: 'old'+i}, localOnly: false}, String(i))
  })
  db.close()
  const store = await open(undefined, namespace)
  const readAll = vi.spyOn(IDBObjectStore.prototype, 'getAll')
  expect(await store.importCandidate(book.key)).toMatchObject({hasDownload: true})
  await expect(store.putBook({...book, key: 'different', content_hash: 'different'})).rejects.toBeInstanceOf(EditionConflict)
  for (let i=0; i<100; i++) {
    const key = 'new' + i
    expect(await store.importCandidate(key)).toBeUndefined()
    await store.putBook({key, metadata_id: key, title: key})
  }
  expect(readAll.mock.instances.filter(instance => ['books', 'library'].includes((instance as IDBObjectStore).name))).toHaveLength(0)
  expect((await store.getEpub(book.key))?.size).toBe(1)
  expect(await store.snapshot()).toMatchObject({pending: 101, progress: [point]})
  const second = await open(undefined, namespace)
  await second.clear({discardPending:true})
  expect(await store.snapshot()).toMatchObject({books:[], pending:0, progress:[]})
}, 20000)

it('keeps shelf covers warm across offline turns, annotation and bookmark writes, then refreshes another tab', async () => {
  const namespace = crypto.randomUUID()
  const store = await open(undefined, namespace, false)
  const tab = await open(undefined, namespace, false)
  const db = await result(indexedDB.open('quire-web:' + namespace))
  await transaction(db, ['books'], 'readwrite', async get => {
    for (let i=0; i<2000; i++) get('books').put({book: {
      key: String(i), title: 'Book', cover: {type: 'image/png', bytes: new Uint8Array([i]).buffer},
    }, localOnly: true}, String(i))
  })
  db.close()
  await store.putBook(book)
  await store.setCatalogCover(book.key, new Blob(['one']))
  const first = await store.snapshot()
  const getAll = vi.spyOn(IDBObjectStore.prototype, 'getAll')
  for (let i=0; i<20; i++) {
    await tab.putProgress({...point, locator: 'page ' + i})
    const after = await store.snapshot()
    expect(after.books).toBe(first.books)
  }
  await tab.putHighlight(note)
  await tab.setBookmark('positions:edition', [])
  await tab.setPreference('reader', 'ink')
  const after = await store.snapshot()
  expect(after.books.at(-1)?.cover).toBe(first.books.at(-1)?.cover)
  expect(getAll.mock.instances.filter(instance => (instance as IDBObjectStore).name === 'books')).toHaveLength(0)
  expect(getAll.mock.calls.some(args => String((args[0] as IDBKeyRange)?.lower).startsWith('cover:'))).toBe(false)
  await tab.setCatalogCover(book.key, new Blob(['two']))
  expect(await ((await store.snapshot()).books.find(b => b.key === book.key)!.cover as Blob).text()).toBe('two')
  const reopened = await open(undefined, namespace, false)
  expect((await reopened.snapshot()).progress[0].locator).toBe('page 19')
}, 20000)

it('reads only the new image when a catalog cover is saved, here or in another tab', async () => {
  const namespace = crypto.randomUUID()
  const store = await open(undefined, namespace, false)
  const tab = await open(undefined, namespace, false)
  const keys = ['a', 'b', 'c']
  for (const key of keys) await store.putBook({...book, key, content_hash: key})
  for (const key of ['a', 'b']) await store.setCatalogCover(key, new Blob([key]))
  const cover = (shot: Awaited<ReturnType<typeof store.snapshot>>, key: string) => shot.books.find(b => b.key === key)!.cover as Blob
  const first = await store.snapshot()
  const getAll = vi.spyOn(IDBObjectStore.prototype, 'getAll')
  await tab.setCatalogCover('c', new Blob(['c']))
  await tab.setCatalogCover('b', new Blob(['replaced']))
  const after = await store.snapshot()
  expect(getAll.mock.calls.some(args => (args[0] as IDBKeyRange)?.lower === 'cover:')).toBe(false)
  expect(cover(after, 'a')).toBe(cover(first, 'a'))
  expect(await cover(after, 'b').text()).toBe('replaced')
  expect(await cover(after, 'c').text()).toBe('c')
  await tab.clear({discardPending: true})
  await tab.putBook({...book, key: 'a', content_hash: 'a'})
  await tab.setCatalogCover('a', new Blob(['after clearing']))
  expect(await cover(await store.snapshot(), 'a').text()).toBe('after clearing')
})

it('leaves the entire old notebook visible if the second reset page fails', async () => {
  const namespace = crypto.randomUUID()
  let phase = 'seed'
  const updated = {...note, comment: 'new'}
  const pending = {...note, id: 'unsent'}
  const api: SyncTransport = async (path, init) => {
    if (init?.method === 'POST') return Response.json({}, {status: 503})
    if (!path.startsWith('/sync/v1/highlights?')) return empty(path)
    if (phase === 'seed') return Response.json({items: [{...note, comment: 'old'}, {...note, id: 'removed'}], next_cursor: '15', has_more: false})
    if (path.includes('since=15')) return Response.json({detail: 'highlight_cursor_reset_required'}, {status: 409})
    if (path.includes('since=0')) return Response.json({items: [updated], next_cursor: '1', has_more: true})
    if (phase === 'fail') throw new Error('offline')
    return Response.json({items: [], next_cursor: '2', has_more: false})
  }
  const store = await open(api, namespace)
  await store.sync()
  await store.putHighlight(pending)
  phase = 'fail'
  await expect(store.sync()).rejects.toBeTruthy()
  store.close()
  const retry = await open(api, namespace)
  expect((await retry.snapshot()).highlights).toHaveLength(3)
  expect((await retry.snapshot()).highlights.find(h => h.id === note.id)?.comment).toBe('old')
  phase = 'ok'
  await expect(retry.sync()).rejects.toMatchObject({status: 503})
  expect((await retry.snapshot()).highlights).toEqual([updated, pending])
  expect(await retry.commentHistory(note.id)).toHaveLength(1)
})

it('keeps oversized, persisted and server-rejected passages local and syncs independent changes', async () => {
  const namespace = crypto.randomUUID()
  const sent: string[] = []
  const store = await open(async (path, init) => {
    if (init?.method !== 'POST') return empty(path)
    const items: Highlight[] = JSON.parse(String(init.body)).items
    sent.push(...items.map(h => h.id))
    if (items.some(h => h.id === 'refused')) return Response.json({}, {status: 422})
    return Response.json({results: items.map(item => ({item}))})
  }, namespace)
  const tooBig = {...note, locator: 'x'.repeat(262145)}
  expect(canSyncHighlight({...note, comment: '📕'.repeat(16384)})).toBe(true)
  expect(canSyncHighlight({...note, comment: '📕'.repeat(16385)})).toBe(false)
  await store.putHighlight(tooBig)
  await store.putHighlight({...note, id: 'ok'})
  await store.putHighlight({...note, id: 'ok2'})
  await store.putHighlight({...note, id: 'refused'})
  const db = await result(indexedDB.open('quire-web:' + namespace))
  await transaction(db, ['queue'], 'readwrite', async get => {
    get('queue').put({kind: 'highlight', key: 'highlight:old', value: {...tooBig,id: 'old'}, id: 'prior'}, 'highlight:old')
  })
  db.close()
  await store.sync()
  const count = sent.length
  await store.sync()
  expect(sent).toHaveLength(count)
  expect(sent).not.toContain('old')
  expect(sent).not.toContain('passage')
  const state = await store.snapshot()
  expect(state.highlights).toHaveLength(5)
  expect(state.unsyncedPassages).toHaveLength(3)
  expect(state.pending).toBe(3)
  expect(state.readyToSync).toBe(false)
  await expect(store.clear({discardPending:false})).rejects.toThrow('Changes are waiting to sync')
  await store.putHighlight(note)
  await store.sync()
  expect((await store.snapshot()).unsyncedPassages).toHaveLength(2)
  await store.clear({discardPending:true})
  expect((await store.snapshot()).pending).toBe(0)
})

it('never sends reading edits after removing a rejected edition, including after reload', async () => {
  const namespace = crypto.randomUUID()
  const sent: string[] = []
  const api: SyncTransport = async (path, init) => {
    if (init?.method === 'POST') {
      sent.push(path)
      return Response.json({detail: {error:'metadata_id_conflict'}}, {status:409})
    }
    return empty(path)
  }
  const store = await open(api, namespace)
  await store.putBook(book)
  await store.putProgress(point)
  await store.putHighlight(note)
  await expect(store.sync()).rejects.toMatchObject({status:409})
  store.close()
  const next = await open(api, namespace)
  await next.removeBook(book.key)
  await next.sync()
  expect(sent).toEqual(['/library/v1/sync'])
  expect(await next.snapshot()).toMatchObject({books: [], progress: [point], highlights: [note], pending: 0})
})

it('bounds a stalled response body and releases the lock for another tab without losing writes', async () => {
  const namespace = crypto.randomUUID()
  let start!: () => void
  const started = new Promise<void>(resolve => { start = resolve })
  const store = await open(async () => {
    start()
    return new Response(new ReadableStream({start() {}}))
  }, namespace)
  await store.putHighlight(note)
  vi.useFakeTimers({toFake: ['setTimeout','clearTimeout']})
  const blocked = expect(store.sync()).rejects.toMatchObject({name: 'TimeoutError'})
  await started
  await vi.advanceTimersByTimeAsync(90001)
  await blocked
  vi.useRealTimers()
  const other = await open(async (path, init) => init?.method === 'POST' ? Response.json({results: [{item: note}]}) : empty(path), namespace)
  expect((await other.snapshot()).pending).toBe(1)
  await other.sync()
  expect((await other.snapshot()).pending).toBe(0)
})

it.each([null, {note:'edited', locator:'a', passage:'quote'}])('replays a shared pause edit after closing the reader, including deletion (%j)', async edit => {
  const namespace = crypto.randomUUID()
  const original = {locator:'a',note:'first',passage:'quote'}
  const offline = await open(undefined, namespace)
  await offline.setBookmark(book.key, original)
  await offline.setBookmark('pause-sync:' + book.key, {enabled:true, baseline:original, revision:4})
  await offline.setBookmark(book.key, edit)
  await expect(offline.clear({discardPending:false})).rejects.toThrow('Changes are waiting to sync')
  offline.close()
  const saves: unknown[] = []
  const online = await open(async (path, init) => {
    if (init?.method !== 'PUT') return empty(path)
    saves.push(JSON.parse(String(init.body)))
    return Response.json({revision:5, bookmark:edit})
  }, namespace)
  await online.sync()
  await online.sync()
  expect(saves).toEqual([{bookmark: edit, expected_revision: 4}])
  expect(await online.getBookmark('pause-sync:' + book.key)).toEqual({enabled:true,baseline:edit,revision:5})
})

it('stops pause retries at conflicts and cancels unsent work after opt out', async () => {
  let saves = 0
  const store = await open(async (path, init) => {
    if (init?.method !== 'PUT') return empty(path)
    saves++
    return Response.json({detail:'pause_conflict', current:{revision:7,bookmark:null}}, {status:409})
  })
  const baseline = {enabled:true, revision:2, baseline:null}
  const key = 'pause-sync:' + book.key
  await store.setBookmark(key, baseline)
  const local = {locator:'a',note:'local',passage:'quote'}
  await store.setBookmark(book.key, local)
  await store.sync()
  await store.sync()
  expect(await store.getBookmark(book.key)).toEqual(local)
  expect((await store.snapshot()).readyToSync).toBe(false)
  await store.setBookmark(book.key, {...local,note:'another'})
  await store.setBookmark(key, {...baseline,enabled:false})
  await store.setBookmark(key, {...baseline,revision:8}, true)
  expect(await store.getBookmark(key)).toMatchObject({enabled:false})
  await store.sync()
  expect(saves).toBe(1)
  expect((await store.snapshot()).pending).toBe(0)
})

it('retains a superseded local locator only in its own account without creating a new edit', async () => {
  const namespace = crypto.randomUUID()
  let posts = 0
  const store = await open(async (path, init) => {
    if (init?.method === 'POST') {
      posts++
      return Response.json({results:[{status:'stale',document,server_client_updated_at:later.client_updated_at}]})
    }
    return path.startsWith('/sync/v1/progress?') ? Response.json({items:[later]}) : empty(path)
  }, namespace)
  await store.putProgress(point)
  await store.sync()
  const reopened = await open(undefined, namespace)
  expect(await reopened.snapshot()).toMatchObject({progress:[later],previousPositions:{edition:point}, pending:0})
  expect((await (await open()).snapshot()).previousPositions).toEqual({})
  await reopened.dismissPreviousPosition(book.key)
  await store.sync()
  expect(posts).toBe(1)
  expect((await store.snapshot()).previousPositions).toEqual({})
})

it('uses a delta after an accepted write and repairs only a missing winner', async () => {
  let omit = false
  let winner = point
  const cursors: string[] = []
  const store = await open(async (path, init) => {
    if (init?.method === 'POST') {
      winner = JSON.parse(String(init.body)).items[0]
      return Response.json({results:[{status:'accepted',document,server_client_updated_at:winner.client_updated_at}]})
    }
    if (path.startsWith('/sync/v1/progress?')) {
      const cursor = new URL(path,'https://example.test').searchParams.get('cursor')!
      cursors.push(cursor)
      return Response.json({items:omit && cursor!=='start' ? [] : [winner],next_cursor:'v1:'+cursors.length})
    }
    return empty(path)
  })
  await store.sync()
  await store.putProgress(point)
  await store.sync()
  omit = true
  await store.putProgress(later)
  await store.sync()
  expect(cursors).toEqual(['start','v1:1','v1:2','start'])
  expect((await store.snapshot()).pending).toBe(0)
})

it('trusts library revisions only after a stable full scan and only when no admission is pending', async () => {
  const tokens: string[] = []
  let mixed = false
  const store = await open(async path => {
    if (!path.startsWith('/library/v1/items?')) return empty(path)
    const params = new URL(path, 'https://example.test').searchParams
    const token = params.get('known_revision')!
    tokens.push(token)
    if (token === 'a' && !mixed) return Response.json({items:[],unchanged:true,revision:'a'})
    const rows = Array.from({length:200}, (_,i) => ({...book, content_hash:'hash'+i,updated_at:'2026-01-01', metadata_id:null}))
    return params.get('offset') === '0' ? Response.json({items:rows,revision:'a'})
      : Response.json({items:[],revision:mixed ? 'b':'a'})
  })
  await store.sync()
  await store.sync()
  mixed = true
  await store.sync()
  mixed = false
  await store.sync()
  await store.putBook(book)
  await store.sync()
  expect(tokens).toEqual(['start','start','a','a','start','start','start','start','start'])
})

it('isolates a rejected progress row after the server rolls back the batch', async () => {
  let reject = false
  let winner: Progress | undefined
  const store = await open(async (path, init) => {
    if (path === '/sync/v1/progress' && init?.method === 'POST') {
      const sent: Progress[] = JSON.parse(String(init.body)).items
      if (sent.some(row => row.document.content_hash === 'edition')) {
        reject = true
        return Response.json({detail: {error:'metadata_id_conflict', incoming_identity_hash:'edition'}}, {status:409})
      }
      winner = sent[0]
      return Response.json({results:[{status:'accepted',document:winner.document,server_client_updated_at:winner.client_updated_at}]})
    }
    if (path.startsWith('/sync/v1/progress?') && winner) return Response.json({items:[winner]})
    return empty(path)
  })
  await store.putBook(book)
  await store.putProgress(point)
  await store.putProgress({...point,document:{content_hash:'other'}})
  await expect(store.sync()).rejects.toMatchObject({status:409})
  expect(reject).toBe(true)
  expect(winner?.document.content_hash).toBe('other')
  expect(await store.snapshot()).toMatchObject({pending:2,books:[{editionConflict:true}], readyToSync:false})
})

it('undo of Original restores the painting choice, and unchanged cover refreshes do not write', async () => {
  const url = '/details/v1/covers/k?v=1'
  let selected = {content_hash:'edition',cover_url:url,follow_painting:true,changed_at:100,mutation_id:'one'}
  const store = await open(async (path, init) => {
    if (path !== '/library/v1/covers') return empty(path)
    if (init?.method === 'POST') {
      selected = JSON.parse(String(init.body)).items[0]
      return Response.json(null)
    }
    return Response.json({items:[selected]})
  })
  await store.putBook(book)
  await store.syncCovers()
  await store.setDetails('edition',{attempted_at:1,original:true},undefined,{url:null})
  const [reset] = await store.detailsHistory()
  await store.syncCovers()
  await store.rollbackDetails(reset.id)
  await store.syncCovers()
  expect(selected).toMatchObject({cover_url:url,follow_painting:true})
  const writes = vi.spyOn(IDBObjectStore.prototype, 'put')
  await store.syncCovers()
  expect(writes).not.toHaveBeenCalled()
  selected = {...selected,cover_url:'/details/v1/covers/k?v=2'}
  await store.syncCovers()
  expect((await store.snapshot()).books[0].sharedCover).toBe(selected.cover_url)
})

it('keeps a legacy metadata-only acknowledgement from retiring a different edition', async () => {
  const other = {content_hash:'other',metadata_id:'same'}
  const store = await open(async (path, init) => {
    if (path === '/sync/v1/progress' && init?.method === 'POST') {
      return Response.json({results:[{status:'accepted',document:other,server_client_updated_at:point.client_updated_at}]})
    }
    if (path.startsWith('/sync/v1/progress?')) return Response.json({items:[{...point,document:other}]})
    return empty(path)
  })
  await store.putBook(book)
  await store.putProgress(point)
  await expect(store.sync()).rejects.toMatchObject({code:'metadata_id_conflict'})
  expect(await store.snapshot()).toMatchObject({pending:2, books:[{editionConflict:true}], readyToSync:false})
})

it('recovers the losing locator even when both devices have the same timestamp', async () => {
  const store = await open(async (path, init) => {
    if (init?.method === 'POST') {
      return Response.json({results:[{status:'stale',document,server_client_updated_at:point.client_updated_at}]})
    }
    if (path.startsWith('/sync/v1/progress?')) return Response.json({items:[{...later,client_updated_at:point.client_updated_at}]})
    return empty(path)
  })
  await store.putProgress(point)
  await store.sync()
  expect((await store.snapshot()).previousPositions?.edition).toEqual(point)
})

it('preserves local annotations on removal while the rejected admission is in flight', async () => {
  let release!: () => void, start!: () => void
  const started = new Promise<void>(ready => {start = ready})
  const gate = new Promise<void>(done => {release = done})
  const sent: string[] = []
  const store = await open(async (path, init) => {
    if (init?.method !== 'POST') return empty(path)
    sent.push(path)
    if (sent.length !== 1) return Response.json({})
    start()
    await gate
    return Response.json({detail:{error:'metadata_id_conflict'}}, {status:409})
  })
  await store.putBook(book)
  await store.putProgress(point)
  await store.putHighlight(note)
  const first = expect(store.sync()).rejects.toMatchObject({status:409})
  await started
  await store.removeBook(book.key)
  release()
  await first
  await store.sync()
  expect(sent).toEqual(['/library/v1/sync','/library/v1/sync'])
  expect(await store.snapshot()).toMatchObject({books:[],progress:[point],highlights:[note],pending:0})
})

it('rolls back metadata, file and outbox atomically when storing an EPUB exceeds quota', async () => {
  const store = await open()
  const put = IDBObjectStore.prototype.put
  vi.spyOn(IDBObjectStore.prototype, 'put').mockImplementation(function(this:IDBObjectStore, value:unknown, key?: IDBValidKey) {
    if (this.name === 'epubs') throw new DOMException('Full', 'QuotaExceededError')
    return put.call(this, value, key)
  })
  await expect(store.putBook(book, new Blob(['epub']))).rejects.toMatchObject({name:'QuotaExceededError'})
  expect(await store.importCandidate(book.key)).toBeUndefined()
  expect(await store.getEpub(book.key)).toBeUndefined()
  expect(await store.snapshot()).toMatchObject({books:[], pending:0})
})

it('reconciles an explicit remote re-add without promoting a local-only edition or sending a heartbeat', async () => {
  let phase = 0
  let pushes = 0
  const store = await open(async (path, init) => {
    if (init?.method === 'POST') pushes++
    if (path.startsWith('/library/v1/items?')) {
      const updated_at = '2026-01-0' + ++phase + 'T00:00:00Z'
      const row = {...book, updated_at, deleted_at: phase === 2 ? updated_at : null}
      return Response.json({items:phase === 3 ? [] : [row]})
    }
    return empty(path)
  })
  await store.putBook(book, undefined, {localOnly:true})
  for (const synced of [true,false,false,true]) {
    await store.sync()
    expect(await store.snapshot()).toMatchObject({books:[{key:book.key,localOnly:true,synced}]})
  }
  expect(pushes).toBe(0)
})

it('retains the local relink history and sends a valid deletion for the mirrored passage', async () => {
  const sent: Highlight[] = []
  const store = await open(async (path, init) => {
    if (init?.method !== 'POST') return empty(path)
    const items: Highlight[] = JSON.parse(String(init.body)).items
    sent.push(...items)
    return Response.json({results:items.map(item => ({item}))})
  })
  await store.putHighlight(note)
  await store.sync()
  const relinked = {...note,locator:'x'.repeat(262145),comment:'first',updated_at:2}
  await store.putHighlight(relinked,note.locator)
  await store.putHighlight({...relinked,comment:'second',updated_at:3})
  expect((await store.commentHistory(note.id))[0].comment).toBe('first')
  expect(await store.getBookmark('relinks:edition')).toEqual({passage:note.locator})
  await store.putHighlight({...relinked,deleted_at:4,updated_at:4})
  await store.sync()
  expect(sent).toHaveLength(2)
  expect(sent[1]).toMatchObject({deleted_at:4,locator:note.locator})
  expect((await store.snapshot()).pending).toBe(0)
})

it('commits relink undo only together with the passage change', async () => {
  const store = await open()
  await store.putHighlight({...note,locator:'second'},'first')
  const invalid = {...note,locator:'third',bad:()=>{}}
  await expect(store.putHighlight(invalid,'second')).rejects.toThrow()
  expect(await store.getBookmark('relinks:edition')).toEqual({passage:'first'})
  expect((await store.snapshot()).highlights[0].locator).toBe('second')
})

it('removes a book’s cover images and typography with it, and on opening those of books already gone', async () => {
  const namespace = crypto.randomUUID()
  const store = await open(undefined, namespace, false)
  const other = {...book, key: 'other', content_hash: 'other'}
  const image = new Blob(['image'])
  for (const kept of [book, other]) {
    await store.putBook(kept)
    await store.setCatalogCover(kept.key, image)
    await store.getSharedCover(kept.key, '/cover', async () => image)
    await store.setPreference('reader-edition:' + kept.key, {size: 20})
  }
  const db = await result(indexedDB.open('quire-web:' + namespace))
  const about = async (key: string) => (await transaction(db, ['settings'], 'readonly', store => result(store('settings').getAllKeys())))
    .filter(id => String(id).endsWith(':' + key)).sort()
  const all = (key: string) => ['cover-revision:' + key, 'cover:' + key, 'preference:reader-edition:' + key, 'sharedCoverImage:' + key]
  expect(await about('edition')).toEqual(all('edition'))
  await store.removeBook('edition')
  expect(await about('edition')).toEqual([])
  expect(await about('other')).toEqual(all('other'))

  await transaction(db, ['library'], 'readwrite', async store => {
    const row = {metadata_id: null, title: 'Synced', updated_at: point.client_updated_at}
    await result(store('library').put({...row, content_hash: 'synced', deleted_at: null}, 'synced'))
    await result(store('library').put({...row, content_hash: 'deleted', deleted_at: point.client_updated_at}, 'deleted'))
  })
  for (const key of ['synced', 'deleted', 'unknown']) {
    await store.setCatalogCover(key, image)
    await store.getSharedCover(key, '/cover', async () => image)
  }
  await open(undefined, namespace, false)
  expect(await about('synced')).toEqual(['cover-revision:synced', 'cover:synced', 'sharedCoverImage:synced'])
  expect(await about('deleted')).toEqual([])
  expect(await about('unknown')).toEqual([])
  expect(await about('other')).toEqual(all('other'))
  db.close()
})
