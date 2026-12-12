import { Blob as NodeBlob } from 'node:buffer'
import { zipSync } from 'fflate'
import { expect, it } from 'vitest'
import { openEpub } from '../books/epub'
import { bookSearch } from './bookSearch'

const strToU8 = (text: string) => new Uint8Array(new TextEncoder().encode(text))

it('retains a bounded amount of expanded artwork and serves evicted images offline', async () => {
  const count = 48
  const files: Record<string, Uint8Array> = {
    'META-INF/container.xml': strToU8('<container xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="package.opf"/></rootfiles></container>'),
    'unused.jpg': new Uint8Array(256 * 1024),
  }
  let manifest = '', spine = ''
  for (let i = 0; i < count; i++) {
    files[i + '.xhtml'] = strToU8('<html xmlns="http://www.w3.org/1999/xhtml"><body>Book ' + i + '<img src="' + i + '.jpg"/></body></html>')
    files[i + '.jpg'] = new Uint8Array(256 * 1024).fill(i + 1)
    manifest += '<item id="c' + i + '" href="' + i + '.xhtml" media-type="application/xhtml+xml"/><item id="a' + i + '" href="' + i + '.jpg" media-type="image/jpeg"/>'
    spine += '<itemref idref="c' + i + '"' + (i === 1 ? ' linear="no"' : '') + '/>'
  }
  files['package.opf'] = strToU8('<package><metadata/><manifest>' + manifest + '</manifest><spine>' + spine + '</spine></package>')
  const epub = await openEpub(new NodeBlob([new Uint8Array(zipSync(files, {level: 1}))]) as unknown as Blob)
  const artwork = Array.from({length: count}, (_, i) => epub.bytes(i + '.jpg')!)
  // Count original expanded buffers still returned by the reader, without promoting older entries first.
  let retained = epub.bytes('unused.jpg')?.length ?? 0
  for (let i = count - 1; i >= 0; i--) {
    const current = epub.bytes(i + '.jpg')!
    expect(current[0]).toBe(i + 1)
    if (current === artwork[i]) retained += current.byteLength
  }
  console.info('Retained original expanded image bytes', retained)
  expect(retained).toBeLessThanOrEqual(8 * 1024 * 1024)
  expect(epub.bytes('unused.jpg')).toBeUndefined()
  expect(epub.spine[1].linear).toBe(false)
  expect(bookSearch(epub).chapter(11, 'Book 11', 1)).toHaveLength(1)
}, 15000)
