import {useEffect, useState} from 'react'
import {openEpub} from './books/epub'
import type {Highlight, Replica} from './data'
import {parseLocator, resolveRange} from './reader/anchors'
import {mountChapter} from './reader/publication'
import type {PauseBookmark} from './reader/preferences'

/** Only resolve anchors against a detached copy of the exact edition. */
export async function recap(storage: Replica, key: string, raw: string, highlights: Highlight[]) {
  const blob = await storage.getEpub(key)
  const position = parseLocator(raw)
  if (!blob || !position) return []
  const epub = await openEpub(blob)
  if (epub.identity.content_hash !== key) return []
  const index = new Map(epub.spine.map((item, i) => [item.href, i]))
  const current = index.get(position.href)
  if (current === undefined) return []
  const pause = await storage.getBookmark<PauseBookmark>(key)
  const parts: string[] = []
  const note = parseLocator(pause?.locator)
  if (pause?.note && note && (pause.locator === raw || (index.get(note.href) ?? Infinity) < current)) parts.push(pause.note)
  const candidates = highlights.flatMap(h => {
    const target = parseLocator(h.locator)
    const chapter = target && index.get(target.href)
    return !h.deleted_at && h.document.content_hash === key && chapter !== undefined && chapter <= current && target
      ? [{target, chapter, text:h.text}] : []
  })
  const chapters = [...new Set([current, ...candidates.map(c => c.chapter)])].sort((a,b) => b-a)
  for (const chapter of chapters) {
    const doc = document.implementation.createHTMLDocument('')
    const release = mountChapter(doc, epub, epub.spine[chapter].href, false)
    try {
      const cursor = chapter === current ? await resolveRange(doc, position) : undefined
      if (chapter === current && !cursor) continue
      if (cursor) {
        const previous = doc.createRange()
        previous.selectNodeContents(doc.body)
        previous.setEnd(cursor.startContainer, cursor.startOffset)
        const snippet = Array.from(previous.toString().trim()).slice(-320).join('')
        if (snippet) parts.push(snippet)
      }
      let last: Range | undefined
      for (const candidate of candidates) {
        if (candidate.chapter !== chapter) continue
        const range = await resolveRange(doc, candidate.target, candidate.text)
        if (!range || (cursor && cursor.comparePoint(range.endContainer, range.endOffset) !== -1)) continue
        if (!last || last.compareBoundaryPoints(Range.END_TO_END, range) < 0) last = range
      }
      if (last) { parts.push(last.toString()); break }
    } finally { release() }
  }
  return parts
}

export function Recap({storage, bookId, locator, highlights, t}: {
  storage: Replica; bookId: string; locator: string; highlights: Highlight[]; t: (s:string) => string
}) {
  const [lines, setLines] = useState<string[]>()
  useEffect(() => {
    let live = true
    void recap(storage, bookId, locator, highlights).catch(() => []).then(value => {if (live) setLines(value)})
    return () => {live = false}
  }, [storage, bookId, locator, highlights])
  return lines?.length ? <>{lines.map((line,i) => <blockquote key={i}>{line}</blockquote>)}</> :
    <p>{t(lines ? 'No earlier passage verified' : 'Checking…')}</p>
}
