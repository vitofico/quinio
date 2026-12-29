import { hashFile } from '../convert'
import { MAX_FILE } from './epub'
import { DiscoveryHttpError, discoveryJson, jsonBody, type DiscoveryRequest } from '../discovery/api'

/** `GET /books/v1/capabilities`. */
export type HostingCapabilities = { max_file_bytes: number; allowance_bytes: number; used_bytes: number }
/** A book record from `/books/v1/books`, the parts this client uses. */
type HostedBook = { id: string; state: 'pending' | 'ready' }
type Identity = { content_hash: string; identity_hash_version?: number }

/** What the reader is told when a book cannot be kept on the server: English keys for `t`. */
const keepProblems: Record<string, string> = {
  storage_allowance_exceeded: 'There is not enough space left on the server for this book. Remove a book from the server to make room.',
  book_too_large: 'This book is too large to keep on the server.',
  hosting_subscription_required: 'Keeping books on the server needs an active subscription.',
  content_conflict: 'The server already keeps a different file of this book. Remove it from the server first.',
}
export const keepFailed = 'Quinio could not keep this book on the server. Try again later.'
const downloadFailed = 'Quinio could not download this book from your library. Try again later.'
const removeFailed = 'Quinio could not remove this book from the server. Try again later.'

const fail = (fallback: string) => (error: unknown): never => {
  const detail = error instanceof DiscoveryHttpError ? error.detail : undefined
  throw new Error((typeof detail === 'string' && keepProblems[detail]) || fallback)
}

/**
 * Whether a book just added goes to the server on its own: one from a file or
 * a PDF conversion while the reader's setting is on. A book with a catalog
 * source, even opened from a file, or one from the server, can be fetched
 * again and would use up the allowance.
 */
export function keepsOnItsOwn(origin: 'file' | 'download', on: boolean, book: {
  localOnly?: boolean; hosted_book_id?: string | null; opds_href?: string | null
}) {
  return on && origin === 'file' && !book.localOnly && !book.hosted_book_id && !book.opds_href
}

/** Runs one task per key at a time: a second call for a key still running joins the first. */
export function joining(maxActive = 2) {
  let active = 0
  const queue: (() => void)[] = []
  const limited = async (task: () => Promise<void>) => {
    if (active >= maxActive) await new Promise<void>(resume => queue.push(resume))
    else active++
    try { await task() }
    finally {
      const next = queue.shift()
      if (next) next()
      else active--
    }
  }
  const running = new Map<string, Promise<void>>()
  return (key: string, task: () => Promise<void>) => {
    let job = running.get(key)
    if (!job) {
      job = limited(task).finally(() => running.delete(key))
      running.set(key, job)
    }
    return job
  }
}

export function hostingCapabilities(request: DiscoveryRequest) {
  return discoveryJson<HostingCapabilities>(request, '/books/v1/capabilities')
}

/**
 * Keeps `epub` on the server: its record first, then the file, unless the
 * server already holds it. Each failure is an Error whose message is a key for `t`.
 */
export async function keepOnServer(request: DiscoveryRequest, epub: Blob, identity: Identity): Promise<void> {
  const sha256 = await hashFile(epub)
  const book = await discoveryJson<HostedBook>(request, '/books/v1/books', jsonBody('POST', {
    content_hash: identity.content_hash, identity_hash_version: identity.identity_hash_version ?? 1,
    sha256, bytes: epub.size,
  })).catch(fail(keepFailed))
  if (book.state === 'ready') return
  await discoveryJson(request, `/books/v1/books/${encodeURIComponent(book.id)}/content`, {
    method: 'PUT', headers: { 'Content-Type': 'application/epub+zip' }, body: epub,
  }).catch((error) => {
    // Another tab sent it first.
    if (error instanceof DiscoveryHttpError && error.detail === 'already_uploaded') return
    fail(keepFailed)(error)
  })
}

/** The file the server keeps for `id`. */
export async function downloadHosted(request: DiscoveryRequest, id: string): Promise<Blob> {
  const response = await request(`/books/v1/books/${encodeURIComponent(id)}/content`).catch(fail(downloadFailed))
  if (!response.ok || Number(response.headers.get('Content-Length')) > MAX_FILE) fail(downloadFailed)(undefined)
  const epub = await response.blob().catch(fail(downloadFailed))
  // A server that sends no length says how large the file is only by sending it.
  if (epub.size > MAX_FILE) fail(downloadFailed)(undefined)
  return epub
}

export async function removeFromServer(request: DiscoveryRequest, id: string): Promise<void> {
  await discoveryJson(request, `/books/v1/books/${encodeURIComponent(id)}`, { method: 'DELETE' }).catch((error) => {
    // Already gone, as the reader wanted.
    if (error instanceof DiscoveryHttpError && error.status === 404) return
    fail(removeFailed)(error)
  })
}

/** Bytes as the reader reads them: 820 KB, 12.5 MB, 1.2 GB. */
export function size(bytes: number, lang?: string) {
  const [unit, scale] = bytes >= 1e9 ? ['gigabyte', 1e9] as const : bytes >= 1e6 ? ['megabyte', 1e6] as const : ['kilobyte', 1e3] as const
  return new Intl.NumberFormat(lang, { style: 'unit', unit, maximumFractionDigits: unit === 'kilobyte' ? 0 : 1 }).format(bytes / scale)
}
