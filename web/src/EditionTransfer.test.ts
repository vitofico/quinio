import 'fake-indexeddb/auto'
import {webcrypto} from 'node:crypto'
import {afterEach, expect, it, vi} from 'vitest'
import type {Epub} from './books/epub'
import {reviewCopies} from './EditionTransfer'
import {captureRange, resolveRange, parseLocator} from './reader/anchors'
import {mountChapter} from './reader/publication'
import {openReplica, type Highlight} from './data'

afterEach(() => vi.unstubAllGlobals())

function epub(chapters: string[]): Epub {
  return {
    spine: chapters.map((_, i) => ({href:String(i),mediaType:'application/xhtml+xml'})),
    text: (href: string) => '<html xmlns="http://www.w3.org/1999/xhtml"><body><p>'+chapters[Number(href)]+'</p></body></html>',
    metadata: {language: 'en'},
  } as Epub
}

it('uses the original anchor context, shows ties and omissions, and copies only after approval', async () => {
  vi.stubGlobal('crypto', webcrypto)
  const text = 'It was a peaceful summer morning. Quiet. The river slowly turned north.'
  const source = epub([text])
  const destination = epub(['An unrelated passage. Quiet. Elsewhere.',text])
  const doc = document.implementation.createHTMLDocument('')
  const release = mountChapter(doc, source, '0', false)
  const range = doc.createRange()
  const at = text.indexOf('Quiet.')
  const node = doc.querySelector('p')!.firstChild!
  range.setStart(node, at); range.setEnd(node, at + 6)
  const locator = await captureRange(doc, {href:'0'}, range, 'Quiet.')
  expect(locator).toBeTruthy()
  release()
  const mark: Highlight = {id:'original', document:{content_hash:'old'}, colour:'YELLOW', text:'Quiet.', comment:'Remember', book_title:'Original',
    locator:JSON.stringify(locator), created_at:1, updated_at:1}
  const signal = new AbortController().signal
  const inspect = async (target: Epub) => (await reviewCopies(source, target, [mark], signal))[0]
  expect((await inspect(epub([text, text]))).matches).toBe(2)
  expect((await inspect(epub(['Tranquillo.']))).destination).toBeUndefined()
  expect((await inspect(epub(['Quiet. Another book.']))).destination).toBeUndefined()
  const unverified = {...mark, locator: JSON.stringify({href: 'missing'})}
  expect((await reviewCopies(source, destination, [unverified], signal))[0].destination).toBeUndefined()
  const row = await inspect(destination)
  expect(row.matches).toBe(1)
  expect(row.destination?.href).toBe('1')
  const targetDoc = document.implementation.createHTMLDocument('')
  const cleanup = mountChapter(targetDoc, destination, '1', false)
  expect((await resolveRange(targetDoc, parseLocator(row.destination!.locator)!, mark.text))?.toString()).toBe('Quiet.')
  cleanup()
  const storage = await openReplica(crypto.randomUUID())
  const target = {key:'new', title:'New', localOnly:true, hasDownload:true, synced:false}
  try {
    await storage.putBook(target, {arrayBuffer: async () => new ArrayBuffer(10),size:10} as Blob)
    await storage.putHighlight(mark)
    expect((await storage.snapshot()).highlights).toEqual([mark])
    await storage.copyPassage(mark, target, row.destination!.locator)
    expect(await storage.copiedPassages('new')).toEqual(['original'])
    const copy = (await storage.snapshot()).highlights.find(h=>h.id!==mark.id)!
    expect(copy).toMatchObject({text:mark.text,comment:mark.comment,document:{content_hash:'new'}})
    expect(copy.locator).toBe(row.destination!.locator)
    await storage.undoPassageCopy('new','original')
    expect(await storage.snapshot()).toMatchObject({highlights:[mark],progress:[]})
  } finally { storage.close() }
})
