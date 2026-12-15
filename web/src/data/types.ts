export interface DocumentIdentity {
  metadata_id?: string | null
  content_hash: string
  identity_hash_version?: number
}

export interface Progress {
  document: DocumentIdentity
  locator: string
  percent: number
  client_updated_at: string
  finished_at?: string | null
  abandoned_at?: string | null
}

export interface ReadingSession {
  id: string
  bookId: string
  title: string
  startedAt: number
  utcOffsetMinutes: number
  seconds: number
  words?: number
  /** Local forward page turns as a fraction of the book. Never inferred from a seek. */
  progressionRead?: number
  difficulty?: 'advanced'|'standard'|'light'
}

export interface ReadingRecording {
  enabled: boolean
  generation: string
}

export interface Highlight {
  id: string
  document: DocumentIdentity
  locator: string
  text: string
  colour: 'YELLOW' | 'GREEN' | 'PINK'
  book_title: string
  book_author?: string | null
  created_at: number
  updated_at: number
  deleted_at?: number | null
  comment?: string | null
}

export interface LocalBook {
  key: string
  title: string
  author?: string | null
  authors?: string[]
  metadata_id?: string | null
  content_hash?: string
  identity_hash_version?: number
  series_name?: string | null
  series_index?: number | null
  language?: string | null
  subjects?: string[]
  isbn?: string | null
  opds_href?: string | null
  /** The saved catalog `opds_href` belongs to; null for the server's own catalog. */
  catalog_id?: string | null
  sizeBytes?: number
  publisher?: string | null
  description?: string | null
  cover?: Blob | string | null
}

/** `ai` rewrote the book's own value; `ai_written` wrote one where none existed. */
export type DetailsOrigin = 'file' | 'catalog' | 'openlibrary' | 'ai' | 'ai_written'

export interface DetailsFields {
  title: string
  authors: string[]
  series_name: string | null
  series_index: number | null
  description: string | null
  subjects: string[]
  language: string | null
  isbn: string | null
  year: number | null
  publisher: string | null
}

/** The server's answer from `/details/v1/lookup` or `/details/v1/tidy`. */
export interface DetailsAnswer {
  key: string
  book: DetailsFields
  origins: Partial<Record<keyof DetailsFields | 'cover', DetailsOrigin>>
  cover: {
    source: 'file' | 'catalog' | 'openlibrary' | 'generated' | null
    url?: string | null
    generated: boolean
    /** Artwork for this drawn cover is being painted: a later lookup answers with a new `url`. */
    painting?: boolean
    painted?: boolean
  }
  tidy: 'done' | 'not_needed' | 'quota_exceeded' | 'failed'
  cached: boolean
  openlibrary_url?: string | null
}

/** Found and tidied details of one book, kept in this browser only. */
export interface BookDetails {
  /** When the last lookup was tried, in ms. */
  attempted_at: number
  /** A failed lookup, an unfinished tidy or a cover not yet downloaded is tried again only after this, in ms. */
  retry_at?: number
  answer?: DetailsAnswer
  /** The `answer.cover.url` whose image is kept in this browser, so it shows offline. */
  cover_url?: string
  /** Answers in a row that said the cover was still being painted. */
  painting_checks?: number
  /** The reader chose to see the book's own details instead. */
  original?: boolean
  /** The book's own fields the answer was asked for: a field the book changed since shows the book's value again. */
  basis?: DetailsFields
  /** The improvements the reader accepted in the preview; without it, all of them. */
  accepted?: TidiedField[]
  /** The cover the reader chose in the preview; without it, `keep`. */
  cover_choice?: CoverChoice
  /** The key of a record the reader rejected in the preview: served again, it shows none of its improvements. */
  declined?: string
}

/** What `cover_choice` asks the server for: the book's own cover, Open Library's, Quinio's drawn one or a painted one. */
export type CoverChoice = 'keep' | 'find' | 'draw' | 'paint'
/** The improvements a reader accepts or rejects one by one. */
export type TidiedField = 'title' | 'authors' | 'series' | 'description'

export type CoverSelection = {
  content_hash: string
  cover_url: string | null
  follow_painting: boolean
  painted?: boolean
  changed_at: number
  mutation_id: string
}

export type CoverEdit = { url: string | null; followPainting?: boolean }

export interface ShelfBook extends LocalBook {
  /** Browser-only index. Older and server-only copies may have neither value. */
  importedAt?: number
  wordCount?: number
  /** Browser-only display changes. Never part of the underlying import or remote lookup. */
  displayEdits?: { title?: string; authors?: string[] }
  hasDownload: boolean
  synced: boolean
  localOnly: boolean
  editionConflict?: boolean
  details?: BookDetails
  /** Undefined before any shared choice, null after choosing Original. */
  sharedCover?: string | null
  /** The account's copy of this file on the server, from the library item. */
  hosted_book_id?: string | null
}

export interface ReplicaSnapshot {
  books: ShelfBook[]
  progress: Progress[]
  highlights: Highlight[]
  pending: number
  readyToSync: boolean
  unsyncedPassages?: Highlight[]
  previousPositions?: Record<string, Progress>
  isolatedEditions?: ReadonlySet<string>
}

export type SyncTransport = (path: string, init?: RequestInit) => Promise<Response>

export class EditionConflict extends Error {
  constructor(readonly existing: LocalBook) {
    super('An edition with this identifier already exists')
    this.name = 'EditionConflict'
  }
}

export class SyncError extends Error {
  constructor(readonly status: number, readonly code?: string, readonly bookKey?: string) {
    super(code ? `Sync failed (${status}, ${code})` : `Sync failed (${status})`)
    this.name = 'SyncError'
  }
}

export function bookDocument(book: LocalBook & { localOnly?: boolean }): DocumentIdentity {
  return {
    metadata_id: book.localOnly === true ? null : book.metadata_id,
    content_hash: book.content_hash ?? book.key,
    identity_hash_version: book.identity_hash_version ?? 1,
  }
}
