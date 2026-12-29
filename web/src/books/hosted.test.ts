// @vitest-environment node
import { createHash } from 'node:crypto'
import { describe, expect, it, vi } from 'vitest'
import { downloadHosted, joining, keepOnServer, keepsOnItsOwn, removeFromServer, size } from './hosted'

const epub = new Blob(['PK an epub'], { type: 'application/epub+zip' })
const sha256 = createHash('sha256').update('PK an epub').digest('hex')
const identity = { content_hash: 'abc123', identity_hash_version: 1 }
const json = (body: unknown, status = 200) => Response.json(body, { status })

/** `/books/v1` answering `create` to the POST and `upload` to the PUT. */
function server(create: Response, upload: Response = json({ id: 'b1', state: 'ready' })) {
  const calls: Array<{ method: string; path: string; body?: unknown }> = []
  const request = vi.fn(async (path: string, init?: RequestInit) => {
    const method = init?.method ?? 'GET'
    calls.push({ method, path, body: typeof init?.body === 'string' ? JSON.parse(init.body) : init?.body })
    return method === 'POST' ? create : upload
  })
  return { request, calls }
}

describe('keeping a book on the server', () => {
  it('creates the record with the checksum and size, then sends the file', async () => {
    const { request, calls } = server(json({ id: 'b1', state: 'pending' }, 201))
    await keepOnServer(request, epub, identity)
    expect(calls).toEqual([
      { method: 'POST', path: '/books/v1/books', body: { ...identity, sha256, bytes: epub.size } },
      { method: 'PUT', path: '/books/v1/books/b1/content', body: epub },
    ])
  })

  it('sends nothing more when the server already holds the file', async () => {
    const { request, calls } = server(json({ id: 'b1', state: 'ready' }))
    await keepOnServer(request, epub, identity)
    expect(calls.map((call) => call.method)).toEqual(['POST'])
  })

  it('sends the file to a record the server already had waiting for it', async () => {
    const { request, calls } = server(json({ id: 'b1', state: 'pending' }))
    await keepOnServer(request, epub, identity)
    expect(calls.map((call) => call.method)).toEqual(['POST', 'PUT'])
  })

  it('reports an upload another tab is still sending as one to try again', async () => {
    const { request } = server(json({ id: 'b1', state: 'pending' }, 201), json({ detail: 'upload_in_progress' }, 409))
    await expect(keepOnServer(request, epub, identity)).rejects.toThrow('Quinio could not keep this book on the server. Try again later.')
  })

  it('takes a file another tab sent first as kept', async () => {
    const { request } = server(json({ id: 'b1', state: 'pending' }, 201), json({ detail: 'already_uploaded' }, 409))
    await expect(keepOnServer(request, epub, identity)).resolves.toBeUndefined()
  })

  it.each([
    [403, 'storage_allowance_exceeded', 'There is not enough space left on the server for this book. Remove a book from the server to make room.'],
    [413, 'book_too_large', 'This book is too large to keep on the server.'],
    [403, 'hosting_subscription_required', 'Keeping books on the server needs an active subscription.'],
    [409, 'content_conflict', 'The server already keeps a different file of this book. Remove it from the server first.'],
    [503, 'unavailable', 'Quinio could not keep this book on the server. Try again later.'],
  ])('tells the reader in plain words when the server answers %i %s', async (status, detail, message) => {
    const { request, calls } = server(json({ detail }, status))
    await expect(keepOnServer(request, epub, identity)).rejects.toThrow(message)
    expect(calls).toHaveLength(1)
  })

  it('reports a failed upload as one to try again', async () => {
    const { request } = server(json({ id: 'b1', state: 'pending' }, 201), json({ detail: 'checksum_mismatch' }, 422))
    await expect(keepOnServer(request, epub, identity)).rejects.toThrow('Try again later.')
  })
})

describe('the server copy', () => {
  it('downloads the file the server keeps', async () => {
    const request = vi.fn(async () => new Response(epub))
    const blob = await downloadHosted(request, 'b1')
    expect(await blob.text()).toBe('PK an epub')
    expect(request).toHaveBeenCalledWith('/books/v1/books/b1/content')
  })

  it('refuses a missing book and one larger than this browser opens', async () => {
    const message = 'Quinio could not download this book from your library. Try again later.'
    await expect(downloadHosted(async () => json({ detail: 'book_not_found' }, 404), 'b1')).rejects.toThrow(message)
    await expect(downloadHosted(async () => new Response('x', { headers: { 'Content-Length': String(129 * 1024 * 1024) } }), 'b1'))
      .rejects.toThrow(message)
    await expect(downloadHosted(async () => { throw new TypeError('offline') }, 'b1')).rejects.toThrow(message)
    const unannounced = new Response('x')
    vi.spyOn(unannounced, 'blob').mockResolvedValue({ size: 129 * 1024 * 1024 } as Blob)
    await expect(downloadHosted(async () => unannounced, 'b1')).rejects.toThrow(message)
  })

  it('says so in words when the connection breaks halfway through the file', async () => {
    const body = new ReadableStream<Uint8Array>({
      start(controller) {
        controller.enqueue(new Uint8Array([80, 75]))
        controller.error(new TypeError('network error'))
      },
    })
    await expect(downloadHosted(async () => new Response(body), 'b1'))
      .rejects.toThrow('Quinio could not download this book from your library. Try again later.')
  })

  it('removes it, and takes one already gone as removed', async () => {
    const request = vi.fn(async () => new Response(null, { status: 204 }))
    await removeFromServer(request, 'b1')
    expect(request).toHaveBeenCalledWith('/books/v1/books/b1', { method: 'DELETE' })
    await expect(removeFromServer(async () => json({ detail: 'book_not_found' }, 404), 'b1')).resolves.toBeUndefined()
    await expect(removeFromServer(async () => json({ detail: 'unavailable' }, 503), 'b1'))
      .rejects.toThrow('Quinio could not remove this book from the server. Try again later.')
  })
})

describe('keeping new books on its own', () => {
  it('keeps a book from a file or a conversion only while the setting is on', () => {
    expect(keepsOnItsOwn('file', true, {})).toBe(true)
    expect(keepsOnItsOwn('file', false, {})).toBe(false)
  })

  it('never keeps a download, a book kept only in this browser or one already on the server', () => {
    expect(keepsOnItsOwn('download', true, {})).toBe(false)
    expect(keepsOnItsOwn('file', true, { localOnly: true })).toBe(false)
    expect(keepsOnItsOwn('file', true, { hosted_book_id: 'b1' })).toBe(false)
  })

  it('never keeps a catalog book opened from a file: the catalog has it', () => {
    expect(keepsOnItsOwn('file', true, { opds_href: 'https://books.example.org/opds/download/7/epub/' })).toBe(false)
  })
})

describe('one upload per book', () => {
  it('joins a second ask while the first runs, and runs again once it ended', async () => {
    const once = joining()
    let finish!: () => void
    const task = vi.fn(() => new Promise<void>((resolve) => { finish = resolve }))
    const first = once('abc', task), second = once('abc', task)
    expect(second).toBe(first)
    await expect(once('other', async () => { throw new Error('other') })).rejects.toThrow('other')
    expect(task).toHaveBeenCalledTimes(1)
    finish()
    await first
    void once('abc', task)
    expect(task).toHaveBeenCalledTimes(2)
  })
})

it('shows sizes in the units a reader expects', () => {
  expect(size(820_000, 'en')).toBe('820 kB')
  expect(size(12_500_000, 'en')).toBe('12.5 MB')
  expect(size(1_073_741_824, 'en')).toBe('1.1 GB')
})

it('bounds simultaneous uploads before loading any files while joining duplicate keys', async () => {
  const queue = joining()
  let active = 0, peak = 0
  let release!: () => void
  const gate = new Promise<void>(yes => {release = yes})
  const task = vi.fn(async () => {
    peak = Math.max(peak, ++active)
    await gate
    active--
  })
  const tasks = Array.from({length: 10}, (_, key) => queue(String(key), task))
  expect(queue('8', task)).toBe(tasks[8])
  expect(task).toHaveBeenCalledTimes(2)
  release()
  await Promise.all(tasks)
  expect(peak).toBe(2)
  expect(task).toHaveBeenCalledTimes(10)
})
