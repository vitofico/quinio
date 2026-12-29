import { samePause, writePause, type PauseSharing } from '../reader/pauseSharing'
import type { PauseBookmark } from '../reader/preferences'
import { detailsSignature, rollbackDetailsFields } from './detailsHistory'
import { type ReadingBatch, pushPlan, progressPullPlan, progressAcknowledgements, highlightAcknowledgements } from './replay'
import { clearStorage, openStorage, pausePending, prefixRange, result, transaction, type Store } from './storage'
import { EditionConflict, SyncError, type BookDetails, type CoverEdit, type CoverSelection, type Highlight, type LocalBook, type Progress, type ReadingRecording, type ReadingSession, type ReplicaSnapshot, type ShelfBook, type SyncTransport } from './types'
import {
  boundedRequest, compareTimestamps, libraryEntry, newerProgress, requestJson,
  type HighlightsPull, type HighlightsPush, type LibraryPull, type LibraryRow,
  type Mutation, type ProgressPull, type ProgressPush, type Queued,
} from './wire'

export * from './types'

export type DetailsHistoryEntry = {id: string; key: string; at: number; before?: BookDetails; after: BookDetails;
  beforeCover?: StoredBlob; afterCoverUrl?: string | null; beforeCoverUrl?: string | null
  beforeFollow?: boolean; appliedMutation?: string | null}

type StoredBlob = { bytes: ArrayBuffer; type: string }
type LocalHighlight = Highlight & {syncRefused?: boolean}
type StoredBook = Omit<LocalBook, 'cover'> & { cover?: LocalBook['cover'] | StoredBlob }
type LocalRecord = { book: StoredBook; localOnly: boolean; importedAt?: number; wordCount?: number }

async function encodeBlob(blob: Blob): Promise<StoredBlob> {
  return { bytes: await blob.arrayBuffer(), type: blob.type }
}

// Snapshot records retain object identity while the durable revision is unchanged.
const decoded = new WeakMap<StoredBlob, Blob>()
function decodeBlob(blob: StoredBlob | Blob): Blob {
  if (blob instanceof Blob) return blob
  let image = decoded.get(blob)
  if (!image) {
    image = new Blob([blob.bytes], {type: blob.type})
    decoded.set(blob, image)
  }
  return image
}

function decodeBook(book: StoredBook): LocalBook {
  const { cover, ...metadata } = book
  return { ...metadata, cover: cover && typeof cover === 'object' ? decodeBlob(cover) : cover }
}
type ImportedReading = { progress?: Progress; highlights: Highlight[] }
type BookOptions = { localOnly?: boolean; matchKey?: string; reading?: ImportedReading }
type Listener = () => void
export interface CommentVersion { comment: string; updated_at: number; retained_at: number }
type GetStore = (name: Store) => IDBObjectStore
const libraryRevision = 'library-revision'
const previousPosition = 'previous-position:'
const localPosition = 'local-position:'
/** What a shelf entry is made of, besides queued library and cover edits. */
const shelfStores: Store[] = ['books', 'epubs', 'library', 'settings']
type CatalogCovers = Map<string, {revision: string; image: StoredBlob}>
type ShelfRecords = {
  revisions: Map<string, string>; queue: Queued[]; downloads: IDBValidKey[]; library: LibraryRow[]; local: LocalRecord[]
  selectedCovers: CoverSelection[]; covers: CatalogCovers; details: Map<string, BookDetails>
  edits: {key: string; fields: ShelfBook['displayEdits']}[]
}
type PreviousPosition = {position: Progress; expires: number}
type PendingPause = {key: string; id: string; bookmark: PauseBookmark | null; revision: number; conflict?: boolean}

export function canSyncHighlight(h: Pick<Highlight,'locator'|'text'|'comment'> & Partial<Pick<Highlight, 'book_title' | 'book_author' | 'document'>>) {
  const valid = (value: string, limit: number) => value.length <= limit || Array.from(value).length <= limit
  return !!h.text?.trim() && !!h.locator?.trim() && valid(h.text, 262144) && valid(h.locator, 262144) &&
    valid(h.comment ?? '', 16384) && valid(h.book_title ?? '', 16384) && valid(h.book_author ?? '', 16384) &&
    (!h.document || (!!h.document.content_hash.trim() && valid(h.document.content_hash, 1024))) &&
    new TextEncoder().encode(JSON.stringify({items: [h]})).length <= 1048576
}

const epoch = '1970-01-01T00:00:00.000Z'
const libraryPageSize = 200
const highlightCursor = 'cursor:highlights'
const progressCursor = 'cursor:progress'
const sharedCoverPrefix = 'sharedCover:'
const coverPrefix = 'cover:'
const coverRevision = 'cover-revision:'
const sharedCoverImage = 'sharedCoverImage:'
const sharedCoverRange = () => IDBKeyRange.bound(sharedCoverPrefix, sharedCoverPrefix + '\uffff')
const readingRecordingKey = 'preference:reading-recording'
const readingActivityCutoff = 'preference:reading-activity-cutoff'
const readingSessionPrefix = 'reading-session:'
const readingSessionRange = () => IDBKeyRange.bound(readingSessionPrefix, readingSessionPrefix + '\uffff')

async function readRecording(settings: IDBObjectStore): Promise<ReadingRecording> {
  return await result(settings.get(readingRecordingKey)) ?? {enabled: true, generation: ''}
}

const historyKey = (id: string) => 'highlight-history:' + id
const historyLifetime = 30 * 24 * 60 * 60 * 1000
async function rememberComment(store: GetStore, previous: Highlight | undefined, incoming: Highlight) {
  const settings = store('settings'), key = historyKey(incoming.id)
  if (incoming.deleted_at != null) {
    await result(settings.delete(key))
    const undoKey = 'bookmark:relinks:' + incoming.document.content_hash
    const undo: Record<string, string> | undefined = await result(settings.get(undoKey))
    if (undo?.[incoming.id]) { delete undo[incoming.id]; await result(settings.put(undo, undoKey)) }
    return
  }
  if (!previous || previous.deleted_at != null || !previous.comment?.trim() || previous.comment === incoming.comment) return
  const now = Date.now()
  const history: CommentVersion[] = await result(settings.get(key)) ?? []
  const entry = {comment: previous.comment, updated_at: previous.updated_at, retained_at: now}
  await result(settings.put([entry, ...history.filter(row => row.retained_at > now - historyLifetime && row.comment !== entry.comment)].slice(0, 5), key))
}

function blockedEdition(entry: Queued | undefined): boolean {
  return Boolean(entry?.kind === 'library' && !entry.value.deleted && entry.value.editionConflict)
}

/** Cover images of books that left the library, here before removal took them along or on another device. */
async function dropOrphanedCovers(store: GetStore) {
  const settings = store('settings')
  const [covers, shared] = await Promise.all([coverPrefix, sharedCoverImage]
    .map(prefix => result(settings.getAllKeys(prefixRange(prefix)))))
  if (!covers.length && !shared.length) return
  const local = new Set(await result(store('books').getAllKeys()))
  const orphaned = async (key: string) => {
    if (local.has(key)) return false
    const row = await result<LibraryRow | undefined>(store('library').get(key))
    return !row || !!row.deleted_at
  }
  await Promise.all([
    ...covers.map(async id => {
      const key = String(id).slice(coverPrefix.length)
      if (await orphaned(key)) await Promise.all([result(settings.delete(id)), result(settings.delete(coverRevision + key))])
    }),
    ...shared.map(async id => {
      if (await orphaned(String(id).slice(sharedCoverImage.length))) await result(settings.delete(id))
    }),
  ])
}

export async function openReplica(
  namespace: string, transport?: SyncTransport, options: { syncEnabled?: boolean } = {},
): Promise<Replica> {
  if (!namespace) throw new Error('Storage namespace is required')
  const db = await openStorage(namespace)
  try {
    await transaction(db, ['settings', 'books', 'library'], 'readwrite', async store => {
      const settings = store('settings')
      await dropOrphanedCovers(store)
      const range = prefixRange(previousPosition)
      const [old, keys] = await Promise.all([result<PreviousPosition[]>(settings.getAll(range)), result(settings.getAllKeys(range))])
      await Promise.all(keys.filter((_, i) => old[i].expires <= Date.now()).map(key => result(settings.delete(key))))
      const request = store('settings').openCursor(IDBKeyRange.bound('highlight-history:', 'highlight-history:\uffff'))
      let cursor = await result(request)
      while (cursor) {
        const history = cursor.value as CommentVersion[]
        const live = history.filter(row => row.retained_at > Date.now() - historyLifetime)
        if (!live.length) await result(cursor.delete())
        else if (live.length !== history.length) await result(cursor.update(live))
        cursor.continue()
        cursor = await result(request)
      }
    })
    return new Replica(namespace, db, transport, options.syncEnabled ?? Boolean(transport))
  } catch (error) { db.close(); throw error }
}

export class Replica {
  private readonly listeners = new Set<Listener>()
  private readonly readingListeners = new Set<Listener>()
  private readonly channel?: BroadcastChannel
  private readonly controller = new AbortController()
  private readonly lockName: string
  private running?: Promise<void>
  private coversSupported = true
  private readonly pauseRequests = new Map<string, AbortController>()
  private readonly snapshotCache = new Map<string, {revision: string; value: unknown}>()
  private shelfCache?: {revision: string; books: ShelfBook[]}

  constructor(
    namespace: string,
    private readonly db: IDBDatabase,
    private readonly transport: SyncTransport | undefined,
    private readonly syncEnabled: boolean,
  ) {
    this.lockName = `quire-web:sync:${namespace}`
    if (typeof BroadcastChannel !== 'undefined') {
      this.channel = new BroadcastChannel(`quire-web:data:${namespace}`)
      this.channel.onmessage = event => event.data === 'reading' ? this.notifyReading(false) : this.notify()
    }
    db.onversionchange = () => this.close()
  }

  private assertActive() {
    this.controller.signal.throwIfAborted()
  }

  private read<T>(names: Store[], action: (store: GetStore) => Promise<T>): Promise<T> {
    this.assertActive()
    return transaction(this.db, names, 'readonly', action)
  }

  private async write<T>(names: Store[], action: (store: GetStore) => Promise<T>, mutated: Store[] = names): Promise<T> {
    this.assertActive()
    const value = await transaction(this.db, [...new Set<Store>([...names, 'settings'])], 'readwrite', async store => {
      const output = await action(store)
      // Versions commit in the same transaction as data. Snapshot caches can be
      // reused across tabs only after checking these durable store revisions.
      const revision = crypto.randomUUID()
      await Promise.all(mutated.map(name => result(store('settings').put(revision, 'snapshot-revision:' + name))))
      return output
    })
    if (!this.controller.signal.aborted) {
      this.notify()
      this.channel?.postMessage(null)
    }
    return value
  }

  private notify = () => {
    for (const listener of this.listeners) listener()
  }

  // Local session edits do not invalidate the much larger shelf snapshot.
  subscribeReading(listener: Listener): () => void {
    this.readingListeners.add(listener)
    return () => { this.readingListeners.delete(listener) }
  }

  private notifyReading(broadcast = true) {
    if (this.controller.signal.aborted) return
    for (const listener of this.readingListeners) listener()
    if (broadcast) this.channel?.postMessage('reading')
  }

  subscribe(listener: Listener): () => void {
    this.listeners.add(listener)
    return () => { this.listeners.delete(listener) }
  }

  close(): void {
    this.controller.abort()
    this.forgetSnapshot()
    this.listeners.clear()
    this.readingListeners.clear()
    this.channel?.close()
    this.db.close()
  }

  async clear(options: { discardPending?: boolean } = {}): Promise<void> {
    this.assertActive()
    await this.exclusive(async () => {
      await clearStorage(this.db, options.discardPending ?? true)
      this.forgetSnapshot()
      this.notify()
      this.channel?.postMessage(null)
    })
  }

  private forgetSnapshot() {
    this.snapshotCache.clear()
    this.shelfCache = undefined
  }

  /** Catalog covers by book. Only the images saved since the previous read leave storage. */
  private async catalogCovers(settings: IDBObjectStore): Promise<CatalogCovers> {
    const range = prefixRange(coverPrefix), revisionRange = prefixRange(coverRevision)
    const [keys, revisionKeys, revisions] = await Promise.all([
      result(settings.getAllKeys(range)), result(settings.getAllKeys(revisionRange)), result<string[]>(settings.getAll(revisionRange)),
    ])
    const saved = new Map(revisionKeys.map((key, index) => [String(key).slice(coverRevision.length), revisions[index]]))
    const known = this.snapshotCache.get('settings:covers')?.value as CatalogCovers | undefined
    const all = known ? undefined : await result<StoredBlob[]>(settings.getAll(range))
    return new Map(await Promise.all(keys.map(async (id, index) => {
      const key = String(id).slice(coverPrefix.length), revision = saved.get(key) ?? ''
      const old = known?.get(key)
      return [key, old?.revision === revision ? old
        : {revision, image: all?.[index] ?? await result<StoredBlob>(settings.get(id))}] as const
    })))
  }

  private async exclusive(task: () => Promise<void>): Promise<void> {
    const locks = globalThis.navigator?.locks
    if (!locks) {
      if (!this.syncEnabled) return task()
      throw new Error('Cross-tab sync requires the Web Locks API')
    }
    await locks.request(this.lockName, { signal: this.controller.signal }, task)
  }

  async snapshot(): Promise<ReplicaSnapshot> {
    const data = await this.read(
      ['books', 'epubs', 'library', 'progress', 'highlights', 'localProgress', 'localHighlights', 'queue', 'settings'],
      async (store) => {
        const revisions = new Map<string, string>()
        const revisionKeys = IDBKeyRange.bound('snapshot-revision:', 'snapshot-revision:\uffff')
        const [keys, versions] = await Promise.all([
          result(store('settings').getAllKeys(revisionKeys)), result<string[]>(store('settings').getAll(revisionKeys)),
        ])
        keys.forEach((key, index) => revisions.set(String(key).slice('snapshot-revision:'.length), versions[index]))
        const cached = async <T>(name: Store, part: string, load: () => Promise<T>): Promise<T> => {
          const key = name + ':' + part, revision = revisions.get(name) ?? ''
          const old = this.snapshotCache.get(key)
          if (old?.revision === revision) return old.value as T
          const value = await load()
          this.snapshotCache.set(key, {revision, value})
          return value
        }
        const bookDetails = IDBKeyRange.bound('details:', 'details:\uffff')
        const [covers, detailKeys, detailRecords, selectedCovers, local, downloads, library, progress, highlights, localProgress, localHighlights, queue] = await Promise.all([
          cached('settings', 'covers', () => this.catalogCovers(store('settings'))),
          cached('settings', 'detailKeys', () => result(store('settings').getAllKeys(bookDetails))),
          cached('settings', 'details', () => result<BookDetails[]>(store('settings').getAll(bookDetails))),
          cached('settings', 'selectedCovers', () => result<CoverSelection[]>(store('settings').getAll(sharedCoverRange()))),
          cached('books', 'all', () => result<LocalRecord[]>(store('books').getAll())),
          cached('epubs', 'keys', () => result(store('epubs').getAllKeys())),
          cached('library', 'all', () => result<LibraryRow[]>(store('library').getAll())),
          cached('progress', 'all', () => result<Progress[]>(store('progress').getAll())),
          cached('highlights', 'all', () => result<Highlight[]>(store('highlights').getAll())),
          cached('localProgress', 'all', () => result<Progress[]>(store('localProgress').getAll())),
          cached('localHighlights', 'all', () => result<LocalHighlight[]>(store('localHighlights').getAll())),
          cached('queue', 'all', () => result<Queued[]>(store('queue').getAll())),
        ])
        const [edits, pauses, previous] = await Promise.all([
          cached('settings', 'displayEdits', () => result<{key: string; fields: ShelfBook['displayEdits']}[]>(store('settings').getAll(prefixRange('display-edits:')))),
          result<PendingPause[]>(store('settings').getAll(prefixRange(pausePending))),
          result<PreviousPosition[]>(store('settings').getAll(prefixRange(previousPosition))),
        ])
        const details = new Map(detailKeys.map((key, index) => [String(key).slice('details:'.length), detailRecords[index]]))
        return { revisions, pauses, previous, edits, covers, details, selectedCovers, local, downloads, library, progress, highlights, localProgress, localHighlights, queue }
      },
    )
    this.assertActive()
    const books = this.shelf(data)
    const blockedKeys = new Set(data.queue.filter(blockedEdition).map(entry => entry.key))
    const progress = new Map([...data.progress, ...data.localProgress].map((row) => [row.document.content_hash, row]))
    const highlights = new Map(data.highlights.map(row => [row.id, row]))
    for (const {syncRefused, ...row} of data.localHighlights) highlights.set(row.id, row)
    for (const entry of data.queue) {
      if (entry.kind === 'progress') {
        const { value } = entry
        const key = value.document.content_hash
        const current = progress.get(key)
        if (!current || compareTimestamps(value.client_updated_at, current.client_updated_at) >= 0) progress.set(key, value)
      }
      if (entry.kind === 'highlight') highlights.set(entry.value.id, entry.value)
    }
    const unsyncedPassages = data.localHighlights.filter(h => h.deleted_at == null && h.syncRefused)
    return {
      books,
      progress: [...progress.values()],
      isolatedEditions: new Set([...data.localProgress.map(row => row.document.content_hash),
        ...data.local.filter(row => row.localOnly).map(row => row.book.key),
        ...data.queue.filter(blockedEdition).map(row => row.key.slice('library:'.length))]),
      highlights: [...highlights.values()].filter((row) => row.deleted_at == null),
      unsyncedPassages,
      previousPositions: Object.fromEntries(data.previous.filter(row => row.expires > Date.now())
        .map(row => [row.position.document.content_hash, row.position])),
      pending: data.queue.length + data.pauses.length + unsyncedPassages.length,
      readyToSync: data.pauses.some(row => !row.conflict) || data.queue.some(entry => entry.kind === 'cover' ? this.coversSupported && !blockedKeys.has('library:' + entry.value.content_hash) : !blockedKeys.has(
        entry.kind === 'library' ? entry.key : `library:${entry.value.document.content_hash}`,
      )),
    }
  }

  /** The same array while no book changed, so a page turn does not rebuild or re-render the shelf. */
  private shelf(data: ShelfRecords): ShelfBook[] {
    const queue = data.queue.filter(entry => entry.kind === 'library' || entry.kind === 'cover')
    const revision = JSON.stringify([shelfStores.map(name => data.revisions.get(name)), this.coversSupported,
      queue.map(entry => [entry.id, blockedEdition(entry)])])
    if (this.shelfCache?.revision === revision) return this.shelfCache.books
    const downloads = new Set(data.downloads)
    const library = new Map(data.library.map((row) => [row.content_hash, row]))
    const books = new Map<string, ShelfBook>()
    for (const row of library.values()) {
      if (!row.deleted_at) books.set(row.content_hash, {
        ...row, key: row.content_hash, hasDownload: downloads.has(row.content_hash), synced: true, localOnly: false,
      })
    }
    const pending = new Map(queue.filter((entry) => entry.kind === 'library').map((entry) => [entry.value.key, entry.value]))
    for (const { book: stored, localOnly, importedAt, wordCount } of data.local) {
      const book = decodeBook(stored)
      const remote = books.get(book.key)
      const mutation = pending.get(book.key)
      if (mutation?.deleted || (!localOnly && !mutation && library.get(book.key)?.deleted_at)) continue
      books.set(book.key, {
        ...remote, ...book, importedAt, wordCount,
        opds_href: book.opds_href ?? remote?.opds_href,
        catalog_id: book.catalog_id !== undefined ? book.catalog_id : remote?.catalog_id,
        hosted_book_id: remote?.hosted_book_id,
        hasDownload: downloads.has(book.key),
        synced: Boolean(remote),
        localOnly,
        editionConflict: !localOnly && mutation?.deleted === false && mutation.editionConflict === true,
      })
    }
    for (const cover of data.selectedCovers) {
      const book = books.get(cover.content_hash)
      if (book && !book.localOnly) book.sharedCover = cover.cover_url
    }
    for (const entry of queue) {
      if (entry.kind === 'library' && entry.value.deleted) books.delete(entry.value.key)
      if (this.coversSupported && entry.kind === 'cover') {
        const book = books.get(entry.value.content_hash)
        if (book && !book.localOnly) book.sharedCover = entry.value.cover_url
      }
    }
    for (const [key, {image}] of data.covers) {
      const book = books.get(key)
      if (book && !(book.cover instanceof Blob)) book.cover = decodeBlob(image)
    }
    for (const {key, fields} of data.edits) {
      const book = books.get(key)
      if (book) book.displayEdits = fields
    }
    for (const [key, details] of data.details) {
      const book = books.get(key)
      if (book) book.details = details
    }
    const shelf = [...books.values()]
    this.shelfCache = {revision, books: shelf}
    return shelf
  }

  /** The shelf fields an importer needs, without reading unrelated books or their covers. */
  importCandidate(key: string) {
    return this.read(['books', 'library', 'queue', 'epubs', 'settings'], async store => {
      const [local, row, pending, file, cover] = await Promise.all([
        result<LocalRecord | undefined>(store('books').get(key)),
        result<LibraryRow | undefined>(store('library').get(key)),
        result<Queued | undefined>(store('queue').get('library:' + key)),
        result(store('epubs').getKey(key)),
        result<StoredBlob | undefined>(store('settings').get('cover:' + key)),
      ])
      const mutation = pending?.kind === 'library' ? pending.value : undefined
      if (mutation?.deleted || (row?.deleted_at && !local?.localOnly && !mutation)) return
      const remote = row?.deleted_at ? undefined : row
      if (!remote && !local) return
      const book = local && decodeBook(local.book)
      return {
        opds_href: book?.opds_href ?? remote?.opds_href,
        catalog_id: book?.catalog_id !== undefined ? book.catalog_id : remote?.catalog_id,
        hosted_book_id: remote?.hosted_book_id,
        cover: book?.cover ?? (cover && decodeBlob(cover)),
        localOnly: local?.localOnly ?? false, hasDownload: file !== undefined,
      }
    })
  }

  async putBook(book: LocalBook, epub?: Blob, options: BookOptions = {}): Promise<void> {
    if (book.key !== (book.content_hash ?? book.key) || (options.matchKey && options.matchKey !== book.key)) {
      throw new Error('The EPUB identity does not match this library entry')
    }
    if (epub && !epub.size) throw new Error('The EPUB is empty')
    // WebKit cannot persist some imported File/Blob handles directly.
    // Materialize bytes before opening a transaction, then atomically store
    // the complete EPUB and its metadata.
    const [storedEpub, storedCover] = await Promise.all([
      epub && encodeBlob(epub),
      book.cover instanceof Blob ? encodeBlob(book.cover) : book.cover,
    ])
    await this.write(['books', 'epubs', 'library', 'queue', 'localProgress', 'localHighlights', 'progress', 'highlights'], async (store) => {
      const priorBook: LocalRecord | undefined = await result(store('books').get(book.key))
      const localOnly = options.localOnly ?? (priorBook?.localOnly || !this.syncEnabled)
      if (!localOnly && book.metadata_id) {
        const [local, remote] = await Promise.all([
          result<LocalRecord[]>(store('books').index('metadata').getAll(book.metadata_id)),
          result<LibraryRow[]>(store('library').index('metadata').getAll(book.metadata_id)),
        ])
        const otherEdition = (candidate: StoredBook) => candidate.key !== book.key && candidate.metadata_id === book.metadata_id
        const existing = local.find((row) => !row.localOnly && otherEdition(row.book))?.book ??
          remote.map((row) => ({ ...row, key: row.content_hash })).find(otherEdition)
        if (existing) throw new EditionConflict(decodeBook(existing))
      }
      await result(store('books').put({ book: { ...book, cover: storedCover }, localOnly,
        importedAt: priorBook ? priorBook.importedAt : Date.now(), wordCount: priorBook?.wordCount } satisfies LocalRecord, book.key))
      if (storedEpub) await result(store('epubs').put(storedEpub, book.key))
      if (localOnly) {
        await this.restoreLocalReading(store, book.key)
      } else {
        if (!priorBook || priorBook.localOnly) await result(store('settings').delete(progressCursor))
        // Covers and descriptions are local enrichment and never enter the outbox.
        const { cover: _cover, description: _description, ...mirror } = book
        const prior: Queued | undefined = await result(store('queue').get(`library:${book.key}`))
        const editionConflict = blockedEdition(prior) && prior?.kind === 'library' &&
          !prior.value.deleted && prior.value.book.metadata_id === book.metadata_id
        await this.enqueue(store, { kind: 'library', value: { key: book.key, book: mirror, deleted: false, editionConflict } }, book.key)
        if (options.reading) await this.importReading(store, book, options.reading)
      }
    })
  }

  /** Local indexing data stays beside the file and out of the library sync payload. */
  setWordCount(key: string, wordCount: number): Promise<void> {
    if (!Number.isSafeInteger(wordCount) || wordCount < 1) throw Error('Invalid word count')
    return this.write(['books'], async store => {
      const row = await result<LocalRecord | undefined>(store('books').get(key))
      if (row) await result(store('books').put({...row, wordCount}, key))
    })
  }

  keepLocalEdition(key: string): Promise<void> {
    return this.write(['books', 'queue', 'localProgress', 'localHighlights'], async (store) => {
      const record: LocalRecord | undefined = await result(store('books').get(key))
      if (!record) throw new Error('This edition is unavailable on this device')
      await result(store('books').put({ ...record, localOnly: true }, key))
      await this.restoreLocalReading(store, key)
    })
  }

  private async restoreLocalReading(store: GetStore, key: string): Promise<void> {
    await result(store('queue').delete(`library:${key}`))
    await result(store('queue').delete(`cover:${key}`))
    for (const entry of await result<Queued[]>(store('queue').getAll())) {
      if (entry.kind === 'library' || entry.kind === 'cover' || entry.value.document.content_hash !== key) continue
      if (entry.kind === 'progress') {
        const current: Progress | undefined = await result(store('localProgress').get(key))
        await result(store('localProgress').put(newerProgress(current, entry.value), key))
      } else {
        const current: Highlight | undefined = await result(store('localHighlights').get(entry.value.id))
        if (!current || entry.value.updated_at >= current.updated_at) {
          await result(store('localHighlights').put(entry.value, entry.value.id))
        }
      }
      await result(store('queue').delete(entry.key))
    }
  }

  private async importReading(store: GetStore, book: LocalBook, reading: ImportedReading): Promise<void> {
    const document = { content_hash: book.key, metadata_id: book.metadata_id, identity_hash_version: book.identity_hash_version ?? 1 }
    const { progress } = reading
    if (progress && progress.document.content_hash === book.key) {
      const saved: Progress | undefined = await result(store('progress').get(book.key))
      const queued: Queued | undefined = await result(store('queue').get(`progress:${book.key}`))
      const latest = queued?.kind === 'progress' ? newerProgress(saved, queued.value) : saved
      if (!latest || compareTimestamps(progress.client_updated_at, latest.client_updated_at) > 0) {
        await this.enqueue(store, { kind: 'progress', value: { ...progress, document } }, book.key)
      }
    }
    for (const highlight of reading.highlights) {
      if (highlight.document.content_hash !== book.key || highlight.deleted_at != null) continue
      const saved: Highlight | undefined = await result(store('highlights').get(highlight.id))
      const queued: Queued | undefined = await result(store('queue').get(`highlight:${highlight.id}`))
      const latest = Math.max(saved?.updated_at ?? -1, queued?.kind === 'highlight' ? queued.value.updated_at : -1)
      if (latest < highlight.updated_at) await this.enqueue(store, {kind: 'highlight', value: {...highlight, document}}, highlight.id)
    }
  }

  async getEpub(key: string): Promise<Blob | undefined> {
    const stored = await this.read(['epubs'], (store) => result<StoredBlob | Blob | undefined>(store('epubs').get(key)))
    this.assertActive()
    return stored && decodeBlob(stored)
  }

  /** Drop the book's file only: its pause bookmark and note stay for when the same file comes back. */
  removeDownload(key: string): Promise<void> {
    return this.write(['epubs'], async (store) => {
      await result(store('epubs').delete(key))
    })
  }

  async removeBook(key: string): Promise<void> {
    await this.write(['books', 'epubs', 'library', 'queue', 'settings', 'localProgress', 'localHighlights'], async (store) => {
      const [local, remote] = await Promise.all([
        result<LocalRecord | undefined>(store('books').get(key)),
        result<LibraryRow | undefined>(store('library').get(key)),
      ])
      const admission = await result<Queued | undefined>(store('queue').get('library:' + key))
      // Removing an unadmitted local edition cannot implicitly approve its edits.
      const unadmitted = admission?.kind === 'library' && !admission.value.deleted &&
        (blockedEdition(admission) || !remote || !!remote.deleted_at)
      if (unadmitted) await this.restoreLocalReading(store, key)
      if (this.syncEnabled && !blockedEdition(admission) && (!local?.localOnly || remote)) {
        const version = Math.max(local?.book.identity_hash_version ?? 1, remote?.identity_hash_version ?? 1)
        await this.enqueue(store, { kind: 'library', value: { key, deleted: true, identity_hash_version: version } }, key)
      }
      await Promise.all([
        result(store('books').delete(key)), result(store('epubs').delete(key)),
        result(store('settings').delete(previousPosition + key)),
        result(store('settings').delete(localPosition + key)),
        result(store('settings').delete(pausePending + key)),
        result(store('settings').delete(`bookmark:${key}`)),
        result(store('settings').delete(`bookmark:positions:${key}`)),
        result(store('settings').delete(`bookmark:relinks:${key}`)),
        result(store('settings').delete(`bookmark:pause-sync:${key}`)), result(store('settings').delete(`details:${key}`)),
        result(store('settings').delete(`display-edits:${key}`)),
        result(store('settings').delete(`foundCover:${key}`)),
        result(store('settings').delete(coverPrefix + key)), result(store('settings').delete(coverRevision + key)),
        result(store('settings').delete(sharedCoverImage + key)),
        result(store('settings').delete(`preference:reader-edition:${key}`)),
      ])
      const history = await result<DetailsHistoryEntry[] | undefined>(store('settings').get('details-history'))
      if (history) await result(store('settings').put(history.filter(entry => entry.key !== key), 'details-history'))
    })
  }

  putProgress(progress: Progress): Promise<void> {
    const key = progress.document.content_hash
    return this.write(['books', 'localProgress', 'progress', 'queue'], async (store) => {
      const local: LocalRecord | undefined = await result(store('books').get(key))
      const queued: Queued | undefined = await result(store('queue').get(`progress:${key}`))
      const destination = !this.syncEnabled || local?.localOnly ? 'localProgress' : 'progress'
      const current: Progress | undefined = queued?.kind === 'progress' ? queued.value : await result(store(destination).get(key))
      // A second explicit change in the same millisecond must still win the server comparison.
      const previous = current?.client_updated_at
      const value = previous && compareTimestamps(progress.client_updated_at, previous) <= 0
        ? { ...progress, client_updated_at: new Date(Date.parse(previous) + 1).toISOString() }
        : progress
      if (destination === 'localProgress') await result(store(destination).put(value, key))
      else {
        await this.enqueue(store, { kind: 'progress', value }, key)
        await result(store('settings').put(value.client_updated_at, localPosition + key))
      }
      await result(store('settings').delete(previousPosition + key))
    }, ['queue', 'localProgress'])
  }

  putHighlight(highlight: Highlight, previousLocator?: string | null): Promise<void> {
    return this.write(['books', 'localHighlights', 'highlights', 'queue', 'settings'], async (store) => {
      const local: LocalRecord | undefined = await result(store('books').get(highlight.document.content_hash))
      const queued: Queued | undefined = await result(store('queue').get(`highlight:${highlight.id}`))
      const destination = !this.syncEnabled || local?.localOnly ? 'localHighlights' : 'highlights'
      const override = await result<LocalHighlight | undefined>(store('localHighlights').get(highlight.id))
      if (override) delete override.syncRefused
      const mirrored = destination === 'highlights'
        ? await result<Highlight | undefined>(store('highlights').get(highlight.id)) : undefined
      const current = queued?.kind === 'highlight' ? queued.value : override ?? mirrored
      const updated_at = Math.max(highlight.updated_at, (current?.updated_at ?? -1) + 1, (mirrored?.updated_at ?? -1) + 1)
      let value = {...current, ...highlight, updated_at}
      // A refused local relink can still have a server copy. Delete with its last accepted payload.
      if (value.deleted_at != null && mirrored && !canSyncHighlight(value)) {
        value = {...mirrored, deleted_at: value.deleted_at, updated_at}
      }
      if (previousLocator !== undefined && value.deleted_at == null) {
        const key = 'bookmark:relinks:' + value.document.content_hash
        const undo: Record<string, string> = await result(store('settings').get(key)) ?? {}
        if (previousLocator === null) delete undo[value.id]
        else undo[value.id] = previousLocator
        await result(store('settings').put(undo, key))
      }
      await rememberComment(store, current, value)
      if (destination === 'localHighlights') await result(store(destination).put(value, highlight.id))
      else if (!canSyncHighlight(value)) {
        await result(store('localHighlights').put({...value, syncRefused: true}, highlight.id))
        await result(store('queue').delete('highlight:' + highlight.id))
      } else {
        await result(store('localHighlights').delete(highlight.id))
        await this.enqueue(store, { kind: 'highlight', value }, highlight.id)
      }
    }, ['queue', 'localHighlights'])
  }

  async dismissPreviousPosition(key: string) {
    await this.write(['settings'], async store => { await result(store('settings').delete(previousPosition + key)) }, [])
  }

  async commentHistory(id: string): Promise<CommentVersion[]> {
    this.assertActive()
    return transaction(this.db, ['settings'], 'readwrite', async store => {
      const settings = store('settings'), key = historyKey(id)
      const history: CommentVersion[] = await result(settings.get(key)) ?? []
      const live = history.filter(row => row.retained_at > Date.now() - historyLifetime)
      if (live.length !== history.length) await result(settings.put(live, key))
      return live
    })
  }
  clearCommentHistory(id: string): Promise<void> {
    return this.write(['settings'], async store => { await result(store('settings').delete(historyKey(id))) })
  }

  private async enqueue(store: GetStore, mutation: Mutation, key: string): Promise<void> {
    const queueKey = `${mutation.kind}:${key}`
    const entry = { ...mutation, key: queueKey, id: crypto.randomUUID(), timestamp: new Date().toISOString() }
    await result(store('queue').put(entry, queueKey))
  }

  getPreference<T>(key: string): Promise<T | undefined> {
    return this.read(['settings'], (store) => result(store('settings').get(`preference:${key}`)))
  }

  async readReadingRecording(): Promise<ReadingRecording> {
    this.assertActive()
    return transaction(this.db, ['settings'], 'readwrite', async store => {
      const settings = store('settings')
      const recording = await readRecording(settings)
      if (!recording.generation) {
        recording.generation = crypto.randomUUID()
        await result(settings.put(recording, readingRecordingKey))
      }
      return recording
    })
  }

  readingStatistics(): Promise<[ReadingRecording, ReadingSession[]]> {
    return this.read(['settings'], store => {
      const settings = store('settings')
      return Promise.all([readRecording(settings), result(settings.getAll(readingSessionRange()))])
    })
  }

  async removeReadingSessions(ids: string[]): Promise<void> {
    this.assertActive()
    await transaction(this.db, ['settings'], 'readwrite', async store => {
      const settings = store('settings')
      for (const id of new Set(ids)) {
        await result(settings.delete(readingSessionPrefix + id))
        await result(settings.put(true, 'removed-session:' + id))
      }
    })
    this.notifyReading()
  }

  async saveReadingSession(session: ReadingSession, generation: string): Promise<void> {
    this.assertActive()
    await transaction(this.db, ['settings'], 'readwrite', async store => {
      const settings = store('settings')
      const recording = await readRecording(settings)
      const cutoff = await result(settings.get(readingActivityCutoff)) as number | undefined
      const removed = await result(settings.get('removed-session:' + session.id))
      if (!removed && recording.enabled && recording.generation === generation && session.startedAt > (cutoff ?? 0)) {
        await result(settings.put(session, readingSessionPrefix + session.id))
      }
    })
    this.notifyReading()
  }

  async applyReadingActivityReset(cutoff: number): Promise<void> {
    this.assertActive()
    await transaction(this.db, ['settings'], 'readwrite', async store => {
      const settings = store('settings')
      const previous = await result(settings.get(readingActivityCutoff)) as number | undefined
      if (cutoff <= (previous ?? 0)) return
      const sessions: ReadingSession[] = await result(settings.getAll(readingSessionRange()))
      for (const row of sessions) {
        if (row.startedAt <= cutoff) await result(settings.delete(readingSessionPrefix + row.id))
      }
      await result(settings.put(cutoff, readingActivityCutoff))
    })
    this.notifyReading()
  }

  async updateReadingRecording(changes: {enabled?: boolean; clear?: boolean}): Promise<ReadingRecording> {
    this.assertActive()
    const updated = await transaction(this.db, ['settings'], 'readwrite', async store => {
      const settings = store('settings')
      const current = await readRecording(settings)
      const next = {enabled: changes.enabled ?? current.enabled, generation: crypto.randomUUID()}
      if (changes.clear) await result(settings.delete(readingSessionRange()))
      await result(settings.put(next, readingRecordingKey))
      return next
    })
    this.notifyReading()
    return updated
  }

  /** Apply a local list edit atomically, even with multiple browser tabs open. */
  async updatePreference<T>(key: string, edit: (previous: T | undefined) => T): Promise<T> {
    this.assertActive()
    return transaction(this.db, ['settings'], 'readwrite', async store => {
      const settings = store('settings')
      const id = 'preference:' + key
      const next = edit(await result(settings.get(id)))
      await result(settings.put(next, id))
      return next
    })
  }

  setPreference<T>(key: string, value: T): Promise<void> {
    return this.setSetting(`preference:${key}`, value)
  }

  /** A catalog's cover for a book whose EPUB is not in this browser. Local only, like every cover. */
  async setCatalogCover(key: string, cover: Blob): Promise<void> {
    const image = await encodeBlob(cover)
    await this.write(['settings'], async store => {
      await result(store('settings').put(image, coverPrefix + key))
      await result(store('settings').put(crypto.randomUUID(), coverRevision + key))
    })
  }

  /**
   * Found and tidied details of a book, and `cover`, the image behind
   * `details.cover_url`. Local only, like every cover. The image is kept apart
   * so a snapshot does not load every one.
   */
  private async coverState(store: GetStore, key: string) {
    const remote = await result<CoverSelection | undefined>(store('settings').get(sharedCoverPrefix + key))
    const pending = await result<Queued | undefined>(store('queue').get('cover:' + key))
    const current = pending?.kind === 'cover' ? pending.value : remote
    const queue = async (edit: CoverEdit) => {
      if (!this.syncEnabled || (await result<LocalRecord | undefined>(store('books').get(key)))?.localOnly) return null
      const mutation_id = crypto.randomUUID()
      const changed_at = Math.max(Date.now(), (remote?.changed_at ?? 0) + 1, (current?.changed_at ?? 0) + 1)
      await this.enqueue(store, {kind: 'cover', value: {
        content_hash: key, cover_url: edit.url, follow_painting: !!edit.followPainting, changed_at, mutation_id,
      }}, key)
      return mutation_id
    }
    return {current, queue}
  }

  setDisplayEdits(key: string, fields?: ShelfBook['displayEdits']): Promise<void> {
    return this.write(['settings'], async store => {
      const id = 'display-edits:' + key
      if (fields?.title || fields?.authors?.length) await result(store('settings').put({key, fields}, id))
      else await result(store('settings').delete(id))
    }, ['settings'])
  }

  async setDetails(key: string, details: BookDetails, cover?: Blob, edit?: CoverEdit): Promise<void> {
    const image = cover && await encodeBlob(cover)
    await this.write(['settings', 'queue', 'books'], async (store) => {
      const before = await result<BookDetails | undefined>(store('settings').get(`details:${key}`))
      const selection = await this.coverState(store, key)
      const appliedMutation = edit ? await selection.queue(edit) : null
      if (detailsSignature(before) !== detailsSignature(details)) {
        const history = await result<DetailsHistoryEntry[] | undefined>(store('settings').get('details-history')) ?? []
        const beforeCoverUrl = selection.current?.cover_url
        history.unshift({id: crypto.randomUUID(), key, at: Date.now(), before, after: details,
          beforeCover: await result<StoredBlob | undefined>(store('settings').get(`foundCover:${key}`)),
          beforeCoverUrl, afterCoverUrl: edit ? edit.url : beforeCoverUrl, appliedMutation, beforeFollow: selection.current?.follow_painting})
        // Bounded local undo history, including enough cover bytes for offline restoration.
        let coverBytes = 0
        const bounded = history.slice(0, 50).filter(entry => {
          coverBytes += entry.beforeCover?.bytes.byteLength ?? 0
          return coverBytes <= 16 * 1024 * 1024
        })
        await result(store('settings').put(bounded, 'details-history'))
      }
      await result(store('settings').put(details, `details:${key}`))
      if (image) await result(store('settings').put(image, `foundCover:${key}`))
      else if (!details.cover_url) await result(store('settings').delete(`foundCover:${key}`))
    }, ['settings', 'queue'])
  }

  detailsHistory(): Promise<DetailsHistoryEntry[]> {
    return this.read(['settings'], async store => await result(store('settings').get('details-history')) ?? [])
  }

  /** Revert matching fields atomically; later field and cover selections stay authoritative. */
  rollbackDetails(id: string): Promise<void> {
    return this.write(['settings', 'queue', 'books'], async store => {
      const history = await result<DetailsHistoryEntry[] | undefined>(store('settings').get('details-history')) ?? []
      const entry = history.find(entry => entry.id === id)
      if (!entry) return
      const {key} = entry
      const current = await result<BookDetails | undefined>(store('settings').get(`details:${key}`))
      if (!current) return
      const restored = rollbackDetailsFields(current, entry.before, entry.after)
      const restoreCover = current.cover_url === entry.after.cover_url && current.cover_choice === entry.after.cover_choice &&
        current.original === entry.after.original
      if (restoreCover) {
        restored.cover_url = entry.before?.cover_url
        restored.cover_choice = entry.before?.cover_choice
        if (entry.beforeCover) await result(store('settings').put(entry.beforeCover, `foundCover:${key}`))
        else await result(store('settings').delete(`foundCover:${key}`))
        const selection = await this.coverState(store, key)
        const owns = entry.appliedMutation === undefined
          ? selection.current?.cover_url === entry.afterCoverUrl && entry.afterCoverUrl !== entry.beforeCoverUrl
          : !!entry.appliedMutation && selection.current?.mutation_id === entry.appliedMutation
        if (owns) await selection.queue({url: entry.beforeCoverUrl ?? null, followPainting: entry.beforeFollow})
      }
      await result(store('settings').put(restored, `details:${key}`))
      await result(store('settings').put(history.filter(entry => entry.id !== id), 'details-history'))
    }, ['settings', 'queue'])
  }

  /** The image `setDetails` kept for a book. */
  async getFoundCover(key: string): Promise<Blob | undefined> {
    const stored = await this.read(['settings'], (store) => result<StoredBlob | undefined>(store('settings').get(`foundCover:${key}`)))
    return stored && decodeBlob(stored)
  }

  async getSharedCover(key: string, url: string, fetch: (url: string, signal: AbortSignal) => Promise<Blob | undefined>) {
    const cacheKey = sharedCoverImage + key
    const cached = await this.read(['settings'], async (store) => {
      const settings = store('settings')
      const image = await result<{ url: string; blob: StoredBlob } | undefined>(settings.get(cacheKey))
      if (image?.url === url) return decodeBlob(image.blob)
      const details = await result<BookDetails | undefined>(settings.get(`details:${key}`))
      const local = details?.cover_url === url && await result<StoredBlob | undefined>(settings.get(`foundCover:${key}`))
      return local ? decodeBlob(local) : undefined
    })
    if (cached) return cached
    const blob = await fetch(url, this.controller.signal)
    if (blob) {
      const stored = await encodeBlob(blob)
      this.assertActive()
      await transaction(this.db, ['settings'], 'readwrite', async (store) => {
        await result(store('settings').put({ url, blob: stored }, cacheKey))
      })
    }
    return blob
  }

  getBookmark<T>(key: string): Promise<T | undefined> {
    return this.read(['settings'], (store) => result(store('settings').get(`bookmark:${key}`)))
  }

  updateBookmark<T>(key: string, edit: (previous: T | undefined) => T): Promise<T> {
    return this.write(['settings'], async store => {
      const settings = store('settings')
      const next = edit(await result(settings.get('bookmark:' + key)))
      await result(settings.put(next, 'bookmark:' + key))
      return next
    }, [])
  }

  setBookmark<T>(key: string, value: T | null, onlyIfSharing = false): Promise<void> {
    const sharingKey = key.startsWith('pause-sync:') ? key.slice('pause-sync:'.length) : undefined
    if (sharingKey && !(value as PauseSharing | null)?.enabled) this.pauseRequests.get(sharingKey)?.abort()
    return this.write(['settings'], async store => {
      const settings = store('settings')
      if (sharingKey && onlyIfSharing) {
        const previous = await result<PauseSharing | undefined>(settings.get('bookmark:' + key))
        if (!previous?.enabled || previous.revision > (value as PauseSharing).revision) return
      }
      if (value == null) await result(settings.delete('bookmark:' + key))
      else await result(settings.put(value, 'bookmark:' + key))
      if (sharingKey) {
        const sharing = value as PauseSharing | null
        const local = await result<PauseBookmark | undefined>(settings.get('bookmark:' + sharingKey))
        if (!sharing?.enabled || samePause(local ?? null, sharing.baseline)) {
          await result(settings.delete(pausePending + sharingKey))
        } else {
          await result(settings.put({key: sharingKey, id: crypto.randomUUID(), bookmark: local ?? null,
            revision: sharing.revision}, pausePending + sharingKey))
        }
      } else if (!key.includes(':')) {
        const sharing = await result<PauseSharing | undefined>(settings.get('bookmark:pause-sync:' + key))
        if (sharing?.enabled) {
          const pending: PendingPause = {key, id: crypto.randomUUID(), bookmark: value as PauseBookmark | null, revision: sharing.revision}
          await result(settings.put(pending, pausePending + key))
        }
      }
    }, [])
  }

  private async flushPause(transport: SyncTransport, row: PendingPause) {
    if (row.conflict) return
    const stop = new AbortController()
    this.pauseRequests.set(row.key, stop)
    try {
      const current = await this.read(['settings'], store => result<PendingPause | undefined>(store('settings').get(pausePending + row.key)))
      if (current?.id !== row.id || stop.signal.aborted) return
      const reply = await boundedRequest(this.controller.signal, signal => {
        signal.addEventListener('abort', () => stop.abort(signal.reason), {once: true})
        return writePause(transport, row.key, row.bookmark, row.revision, stop.signal)
      })
      if (stop.signal.aborted) return
      await this.write(['settings'], async store => {
        const settings = store('settings')
        const pending = await result<PendingPause | undefined>(settings.get(pausePending + row.key))
        if (pending?.id !== row.id) return
        if (reply.conflict && !samePause(reply.state.bookmark, row.bookmark)) {
          await result(settings.put({...pending, conflict: true}, pausePending + row.key))
          return
        }
        await result(settings.put({enabled: true, baseline: reply.state.bookmark, revision: reply.state.revision},
          'bookmark:pause-sync:' + row.key))
        await result(settings.delete(pausePending + row.key))
      }, [])
    } finally { this.pauseRequests.delete(row.key) }
  }

  private setSetting(key: string, value: unknown): Promise<void> {
    return this.write(['settings'], async (store) => {
      if (value == null) await result(store('settings').delete(key))
      else await result(store('settings').put(value, key))
    }, [])
  }

  sync(): Promise<void> {
    this.assertActive()
    const transport = this.transport
    if (!transport || !this.syncEnabled) return Promise.resolve()
    this.running ??= this.exclusive(() => this.syncNow(transport)).finally(() => { this.running = undefined })
    return this.running
  }

  private async syncNow(transport: SyncTransport): Promise<void> {
    const send = <T>(path: string, item?: unknown, idempotencyKey?: string) =>
      requestJson<T>(transport, path, this.controller.signal, item, idempotencyKey)
    const queue = await this.read(['queue'], (store) => result<Queued[]>(store('queue').getAll()))
    let failure: unknown
    const attempt = async (action: () => Promise<void>) => {
      try {
        this.assertActive()
        await action()
      } catch (error) {
        this.assertActive()
        if (error instanceof DOMException && error.name === 'TimeoutError') throw error
        if (error instanceof SyncError && [401, 403].includes(error.status)) throw error
        failure ??= error
      }
    }
    const pushedProgress: Array<{ entry: Extract<Queued, { kind: 'progress' }>; ack: ProgressPush['results'][number] }> = []
    const pushedLibrary = new Map<string, string>()
    // A progress push resolves metadata_id ahead of content_hash. Send the
    // library writes first so a rejected edition cannot overwrite the position
    // of the edition the server already knows.
    const plan = pushPlan(queue)
    for (const entry of plan.library) {
      await attempt(async () => {
        const current = await this.read(['queue'], store => result<Queued | undefined>(store('queue').get(entry.key)))
        if (current?.id !== entry.id || blockedEdition(current)) return
        try {
          await send('/library/v1/sync', libraryEntry(entry.value, entry.timestamp), entry.id)
        } catch (error) {
          if (entry.value.deleted || !(error instanceof SyncError) || error.status !== 409 || error.code !== 'metadata_id_conflict') throw error
          await this.write(['queue'], async store => {
            const latest: Queued | undefined = await result(store('queue').get(entry.key))
            if (latest?.id === entry.id && latest.kind === 'library' && !latest.value.deleted) {
              await result(store('queue').put({...latest, value: {...latest.value, editionConflict: true}}, latest.key))
            }
          })
          throw new SyncError(error.status, error.code, entry.value.key)
        }
        pushedLibrary.set(entry.key, entry.id)
      })
    }
    const quarantine = async (entries: Extract<Queued, {kind: 'highlight'}>[]) => {
      if (!entries.length) return
      await this.write(['queue', 'localHighlights'], async store => {
        for (const entry of entries) {
          const latest = await result<Queued | undefined>(store('queue').get(entry.key))
          if (latest?.id !== entry.id) continue
          await result(store('localHighlights').put({...entry.value, syncRefused: true}, entry.value.id))
          await result(store('queue').delete(entry.key))
        }
      })
    }
    const pushReading = async (batch: ReadingBatch): Promise<void> => {
      // Recheck every mutation after admission and immediately before sending.
      const eligible = await this.read(['queue'], async store => {
        const ids = new Set<string>()
        for (const entry of batch.entries) {
          const current: Queued | undefined = await result(store('queue').get(entry.key))
          if (current?.id !== entry.id) continue
          const library: Queued | undefined = await result(store('queue').get('library:' + entry.value.document.content_hash))
          if (blockedEdition(library) || library?.kind === 'library' && !library.value.deleted && pushedLibrary.get(library.key) !== library.id) continue
          ids.add(entry.id)
        }
        return ids
      })
      if (!eligible.size) return
      if (batch.kind === 'progress') {
        const entries = batch.entries.filter(entry => eligible.has(entry.id))
        try {
          const response = await send<ProgressPush>('/sync/v1/progress', entries.map(entry => entry.value))
          pushedProgress.push(...progressAcknowledgements(entries, response))
        } catch (error) {
          if (!(error instanceof SyncError) || error.status !== 409 || error.code !== 'metadata_id_conflict') throw error
          const rejected = entries.find(entry => entry.value.document.content_hash === error.bookKey)
          if (!rejected) throw error
          const hash = rejected.value.document.content_hash
          await this.write(['queue', 'books', 'localProgress', 'localHighlights'], async store => {
            const latest = await result<Queued | undefined>(store('queue').get(rejected.key))
            if (latest?.id !== rejected.id) return
            const local = await result<LocalRecord | undefined>(store('books').get(hash))
            if (!local || local.localOnly) return this.restoreLocalReading(store, hash)
            const {cover, description, ...book} = local.book
            await this.enqueue(store, {kind: 'library', value: {key: hash, deleted: false, editionConflict: true, book}}, hash)
          }, ['queue', 'localProgress', 'localHighlights'])
          failure ??= error
          await pushReading({kind: 'progress', entries: entries.filter(entry => entry !== rejected)})
        }
      } else {
        const candidates = batch.entries.filter(entry => eligible.has(entry.id))
        const entries = candidates.filter(entry => canSyncHighlight(entry.value))
        await quarantine(candidates.filter(entry => !entries.includes(entry)))
        if (!entries.length) return
        let response: HighlightsPush
        try {
          response = await send<HighlightsPush>('/sync/v1/highlights', entries.map(entry => entry.value))
        } catch (error) {
          if (!(error instanceof SyncError) || ![413, 422].includes(error.status)) throw error
          if (entries.length === 1) return quarantine(entries)
          const half = Math.floor(entries.length / 2)
          await pushReading({kind: 'highlight', entries: entries.slice(0, half)})
          return pushReading({kind: 'highlight', entries: entries.slice(half)})
        }
        const acknowledgements = highlightAcknowledgements(entries, response)
        if (acknowledgements.some(({entry, winner}) => entry.value.comment !== undefined && !Object.hasOwn(winner, 'comment'))) {
          throw new SyncError(409, 'highlight_comments_unsupported')
        }
        await this.write(['highlights', 'queue', 'settings'], async store => {
          for (const {entry, winner} of acknowledgements) {
            await rememberComment(store, entry.value, winner)
            await result(store('highlights').put(winner, winner.id))
            await this.acknowledge(store, entry)
          }
        }, ['highlights', 'queue'])
      }
    }
    for (const batch of plan.reading) await attempt(() => pushReading(batch))

    await attempt(async () => {
      const savedCursor = await this.read(['settings'], store => result<string | undefined>(store('settings').get(progressCursor)))
      const submittedByHash = new Map(pushedProgress.map(({entry}) => [entry.value.document.content_hash, entry.value]))
      const pull = progressPullPlan(savedCursor, pushedProgress.some(({ack}) => ack.status === 'stale'))
      let repaired = pull.cursor === 'start'
      let response: ProgressPull
      try {
        response = await send<ProgressPull>(pull.path)
      } catch (error) {
        if (pull.cursor === 'start' || !(error instanceof SyncError) || error.code !== 'progress_cursor_reset_required') throw error
        response = await send<ProgressPull>(pull.repair)
        repaired = true
      }
      if (!repaired && pushedProgress.length) {
        const rows = new Map(response.items.map(row => [row.document.content_hash, row]))
        const incomplete = pushedProgress.some(({ack}) => {
          const winner = rows.get(ack.document.content_hash)
          return !winner || compareTimestamps(winner.client_updated_at, ack.server_client_updated_at) < 0
        })
        if (incomplete) response = await send<ProgressPull>(pull.repair)
      }
      if (response.next_cursor !== undefined && !/^v1:\d{1,19}$/.test(response.next_cursor)) throw new Error('Invalid progress cursor')
      await this.write(['progress', 'queue', 'settings'], async (store) => {
        for (const row of response.items) {
          const key = row.document.content_hash
          const current = await result<Progress | undefined>(store('progress').get(key))
          const submitted = submittedByHash.get(key)
          const candidate = submitted ?? current
          if (candidate && candidate.locator !== row.locator && compareTimestamps(candidate.client_updated_at, row.client_updated_at) <= 0) {
            const authored = await result<string | undefined>(store('settings').get(localPosition + key))
            if (authored && compareTimestamps(authored, candidate.client_updated_at) === 0) {
              await result(store('settings').put({position: candidate, expires: Date.now() + 7 * 86400000}, previousPosition + key))
              await result(store('settings').delete(localPosition + key))
            }
          }
          await result(store('progress').put(newerProgress(current, row), key))
        }
        const activeCursor = await result<string | undefined>(store('settings').get(progressCursor))
        if (response.next_cursor && activeCursor === savedCursor) await result(store('settings').put(response.next_cursor, progressCursor))
        else await result(store('settings').delete(progressCursor))
        const byHash = new Map(response.items.map((row) => [row.document.content_hash, row]))
        for (const { entry, ack } of pushedProgress) {
          const winner = byHash.get(ack.document.content_hash)
          if (winner && compareTimestamps(winner.client_updated_at, ack.server_client_updated_at) >= 0) {
            await this.acknowledge(store, entry)
          }
        }
      }, ['progress', 'queue'])
    })

    await attempt(async () => {
      // Only a stable, complete scan can validate future short reads.
      const known = !plan.library.length && await this.read(['settings'], store => result<string | undefined>(store('settings').get(libraryRevision)))
      let stable: string | undefined
      for (let offset = 0; ; offset += libraryPageSize) {
        const token = offset === 0 && known ? known : 'start'
        const page = await send<LibraryPull>(`/library/v1/items?since=${epoch}&limit=${libraryPageSize}&offset=${offset}&known_revision=${encodeURIComponent(token)}`)
        if (page.unchanged) {
          if (offset === 0 && known && page.revision === known) return
          throw new Error('Invalid library revision')
        }
        if (offset === 0) stable = page.revision
        else if (stable !== page.revision) stable = undefined
        await this.write(['library'], async (store) => {
          for (const row of page.items) {
            const key = row.content_hash
            const current = await result<LibraryRow | undefined>(store('library').get(key))
            if (!current || compareTimestamps(row.updated_at, current.updated_at) >= 0) {
              await result(store('library').put(row, key))
            }
          }
        })
        if (page.items.length < libraryPageSize) break
      }
      await this.write(['queue'], async (store) => {
        if (stable) await result(store('settings').put(stable, libraryRevision))
        else await result(store('settings').delete(libraryRevision))
        for (const entry of queue) {
          if (pushedLibrary.get(entry.key) === entry.id) await this.acknowledge(store, entry)
        }
      })
    })

    await attempt(async () => {
      let cursor = await this.read(['settings'], (store) => result<string | undefined>(store('settings').get(highlightCursor))) ?? '0'
      let reset = false
      // Keep old rows and cursor intact until the last reset page arrives.
      const staged = new Map<string, Highlight>()
      for (;;) {
        let page: HighlightsPull
        try {
          page = await send<HighlightsPull>(`/sync/v1/highlights?since=${cursor}&limit=500`)
        } catch (error) {
          if (reset || cursor === '0' || !(error instanceof SyncError) || error.code !== 'highlight_cursor_reset_required') throw error
          cursor = '0'
          reset = true
          continue
        }
        if (!/^\d{1,19}$/.test(page.next_cursor) || (page.has_more && BigInt(page.next_cursor) <= BigInt(cursor))) {
          throw new Error('Highlight cursor did not advance')
        }
        if (reset) {
          for (const row of page.items) staged.set(row.id, row)
          if (page.has_more) { cursor = page.next_cursor; continue }
        }
        await this.write(['highlights', 'settings', 'queue'], async (store) => {
          if (reset) {
            for (const key of await result(store('highlights').getAllKeys())) {
              if (!staged.has(String(key))) await result(store('highlights').delete(key))
            }
          }
          for (const row of reset ? staged.values() : page.items) {
            const previous: Highlight | undefined = await result(store('highlights').get(row.id))
            await rememberComment(store, previous, row)
            const queued: Queued | undefined = await result(store('queue').get(`highlight:${row.id}`))
            if (queued?.kind === 'highlight') await rememberComment(store, queued.value, row)
            await result(store('highlights').put(row, row.id))
          }
          await result(store('settings').put(page.next_cursor, highlightCursor))
        }, ['highlights'])
        if (!page.has_more) break
        cursor = page.next_cursor
      }
    })

    const pauses = await this.read(['settings'], store => result<PendingPause[]>(store('settings').getAll(prefixRange(pausePending))))
    for (const pause of pauses) await attempt(() => this.flushPause(transport, pause))
    await attempt(() => this.syncCoversNow(transport))
    if (failure) throw failure
  }

  /** Refresh artwork for a visible shelf without re-pulling its reading data. */
  async syncCovers(): Promise<void> {
    const transport = this.transport
    if (transport && this.syncEnabled && this.coversSupported) {
      await this.exclusive(() => this.syncCoversNow(transport))
    }
  }

  private async syncCoversNow(transport: SyncTransport) {
    if (!this.coversSupported) return
    const send = <T>(path: string, edit?: CoverSelection) =>
      requestJson<T>(transport, path, this.controller.signal, edit)
    const queue = await this.read(['queue'], store => result<Queued[]>(store('queue').getAll()))
    const blocked = new Set(queue.filter(blockedEdition).map(row => row.key))
    const pending = queue.filter((entry): entry is Extract<Queued, {kind: 'cover'}> => entry.kind === 'cover' && !blocked.has('library:' + entry.value.content_hash))
    const selections = new Map<string, CoverSelection>()
    let after: string | undefined
    try {
      for (const entry of pending) await send('/library/v1/covers', entry.value)
      do {
        const page: { items: CoverSelection[]; next?: string } = await send(
          '/library/v1/covers' + (after ? `?after=${encodeURIComponent(after)}` : ''),
        )
        for (const item of page.items) selections.set(item.content_hash, item)
        if (page.next && page.next === after) throw new Error('Cover selection cursor did not advance')
        after = page.next
      } while (after)
    } catch (error) {
      if (!(error instanceof SyncError) || error.status !== 404) throw error
      // An older server still shows the local choices. Keep any unsent edits.
      this.coversSupported = false
      this.notify()
      return
    }
    if (!pending.length) {
      const changed = await this.read(['settings'], async store => {
        if (!selections.size) return false
        const local = await result<CoverSelection[]>(store('settings').getAll(sharedCoverRange()))
        const saved = new Map(local.map(item => [item.content_hash, item]))
        return [...selections.values()].some(item => {
          const old = saved.get(item.content_hash)
          return !old || old.mutation_id !== item.mutation_id || old.cover_url !== item.cover_url ||
            old.changed_at !== item.changed_at || old.follow_painting !== item.follow_painting || old.painted !== item.painted
        })
      })
      if (!changed) return
    }
    await this.write(['settings', 'queue'], async (store) => {
      for (const item of selections.values()) {
        await result(store('settings').put(item, sharedCoverPrefix + item.content_hash))
      }
      for (const entry of pending) await this.acknowledge(store, entry)
    })
  }

  private async acknowledge(store: GetStore, entry: Queued): Promise<void> {
    const current = await result<Queued | undefined>(store('queue').get(entry.key))
    if (current?.id === entry.id) await result(store('queue').delete(entry.key))
  }
}
