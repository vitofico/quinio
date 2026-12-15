// @vitest-environment node
import 'fake-indexeddb/auto'
import { expect, it } from 'vitest'
import { openReplica } from './data'
import { detailsBody, withDetails } from './details'

it('keeps display edits local, out of lookups, reversible and tied to the stored copy', async () => {
  const name = crypto.randomUUID()
  const scope = await openReplica(name)
  const other = await openReplica(crypto.randomUUID())
  const book = { key: 'copy', title: 'Source', authors: ['Original author'] }
  const add = () => scope.putBook(book, new Blob(['epub']))
  try {
    await add()
    await other.putBook(book, new Blob(['epub']))
    const before = await scope.snapshot()
    await scope.setDisplayEdits(book.key, { title: 'My title', authors: ['My author'] })
    const after = await scope.snapshot()
    expect(after.pending).toEqual(before.pending)
    expect(after.books[0].title).toBe('Source')
    expect(withDetails(after.books[0])).toMatchObject({ title: 'My title', authors: ['My author'] })
    expect(detailsBody(after.books[0])).toEqual(detailsBody(before.books[0]))
    expect(withDetails((await other.snapshot()).books[0]).title).toBe('Source')
    await scope.setDisplayEdits(book.key)
    expect(withDetails((await scope.snapshot()).books[0]).title).toBe('Source')
    await scope.setDisplayEdits(book.key, { title: 'Mine' })
    await scope.removeBook(book.key)
    await add()
    expect(withDetails((await scope.snapshot()).books[0]).title).toBe('Source')
  } finally {
    scope.close()
    other.close()
  }
})

it('indexes a local import only once and retains its measured length without adding sync work', async () => {
  const db = await openReplica(crypto.randomUUID())
  const book = { key: 'indexed', title: 'Example' }
  try {
    await db.putBook(book, new Blob(['one']))
    const before = await db.snapshot()
    expect(before.books[0].importedAt).toBeGreaterThan(0)
    await db.setWordCount('indexed', 500)
    expect((await db.snapshot()).pending).toBe(before.pending)
    await db.putBook(book, new Blob(['one']))
    expect((await db.snapshot()).books[0]).toMatchObject({
      importedAt: before.books[0].importedAt,
      wordCount: 500,
    })
    await db.removeBook('indexed')
    await db.setWordCount('indexed', 900)
    expect((await db.snapshot()).books).toEqual([])
  } finally {
    db.close()
  }
})
