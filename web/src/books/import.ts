import { EditionConflict, type LocalBook, type Replica } from '../data'
import { openEpub } from './epub'

export function publicAcquisition(href?: string | null) {
  if (!href) return undefined
  try {
    const u = new URL(href, location.origin)
    return !u.username &&
      !u.password &&
      !u.search &&
      !u.hash &&
      ['https:', 'http:'].includes(u.protocol)
      ? href
      : undefined
  } catch {
    return undefined
  }
}

export type ImportOptions = {
  acquisition?: string | null
  match?: string
  catalogCover?: Blob
  catalogId?: string | null
  conflict?: 'ask' | 'keep' | 'refuse'
  confirmEdition: () => Promise<boolean>
}
export class ImportCancelled extends Error {}

/** The atomic local import shared by files, catalogs and completed conversions. */
export async function importBook(replica: Replica, blob: Blob, options: ImportOptions) {
  const parsed = await openEpub(blob)
  const m = parsed.metadata
  const cover = m.coverHref && parsed.bytes(m.coverHref)
  const known = await replica.importCandidate(parsed.identity.content_hash)
  const fetched = publicAcquisition(options.acquisition)
  const record: LocalBook = {
    ...parsed.identity, key: parsed.identity.content_hash, title: m.title, authors: m.authors,
    language: m.language, isbn: m.isbn, series_name: m.series, series_index: m.seriesIndex,
    subjects: m.subjects, description: m.description, publisher: m.publisher, sizeBytes: blob.size,
    opds_href: fetched ?? known?.opds_href,
    catalog_id: fetched ? options.catalogId : known?.catalog_id,
    cover: cover ? new Blob([new Uint8Array(cover)], {
      type: parsed.mediaType(m.coverHref!) ?? 'image/jpeg',
    }) : options.catalogCover ?? known?.cover,
  }
  let localOnly = known?.localOnly ?? false
  try {
    await replica.putBook(record, blob, {matchKey: options.match})
  } catch (error) {
    if (!(error instanceof EditionConflict) || options.match || options.conflict === 'refuse') throw error
    if (options.conflict !== 'keep' && !(await options.confirmEdition())) throw new ImportCancelled()
    await replica.putBook(record, blob, {localOnly: true})
    localOnly = true
  }
  return {key: record.key, status: known?.hasDownload ? 'duplicate' as const : 'imported' as const,
    record, localOnly, hosted_book_id: known?.hosted_book_id, isbn: m.isbn}
}

export type ImportOutcome = {file: File} & (
  {status: 'imported' | 'duplicate'; key: string} |
  {status: 'failed' | 'cancelled' | 'not-attempted'; error?: unknown}
)

/** Bad input never strands later files; cancellation and exhausted storage stop deliberately. */
/** What to tell the reader about a book that was not stored. */
export function importFailure(error: unknown) {
  if (!(error instanceof Error || error instanceof DOMException)) return String(error)
  return error.name === 'QuotaExceededError' ? 'Storage is full. Free space before retrying.' : error.message
}

export async function importBatch(files: File[], acquire: (file: File) => Promise<{key: string; status: 'imported' | 'duplicate'}>, active = () => true) {
  const outcomes: ImportOutcome[] = []
  let stopped = false
  for (const file of files) {
    if (stopped || !active()) {
      outcomes.push({file, status: 'not-attempted'})
      continue
    }
    try {
      outcomes.push({file, ...await acquire(file)})
    } catch (error) {
      const cancelled = error instanceof ImportCancelled || (error instanceof DOMException && error.name === 'AbortError')
      outcomes.push({file, status: cancelled ? 'cancelled' : 'failed', error})
      stopped = cancelled || (error instanceof DOMException && error.name === 'QuotaExceededError')
    }
  }
  return outcomes
}
