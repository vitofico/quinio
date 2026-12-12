import {useEffect, useRef, useState} from 'react'
import {openEpub, type Epub} from './books/epub'
import type {Highlight, Replica, ShelfBook} from './data'
import {captureRange, parseLocator, resolveRange} from './reader/anchors'
import {mountChapter} from './reader/publication'
import {matchRange, searchableText} from './reader/search'

type Context = {before: string; after: string; verified?: boolean}
type Candidate = {
  source: Highlight
  context: Context
  matches: number
  destination?: Context & {locator: string; href: string}
}

function around(text: string, start: number, length: number): Context {
  const end = start + length
  return {before: text.slice(Math.max(start - 48, 0), start), after: text.slice(end, end + 48)}
}

async function sourceContext(epub: Epub, mark: Highlight): Promise<Context> {
  const locator = parseLocator(mark.locator)
  const fallback = {before: locator?.text?.before?.slice(-48) ?? '', after: locator?.text?.after?.slice(0, 48) ?? ''}
  if (!locator || !epub.spine.some(item => item.href === locator.href)) return fallback
  const doc = document.implementation.createHTMLDocument('')
  const release = mountChapter(doc, epub, locator.href, false)
  try {
    const range = await resolveRange(doc, locator, mark.text)
    if (!range) return fallback
    const {text, chunks} = searchableText(doc.body)
    const start = chunks.find(chunk => chunk.node === range.startContainer)
    return start ? {...around(text, start.start + range.startOffset, mark.text.length), verified:true} : fallback
  } finally { release() }
}

/** Ignore ambiguous text even across separate chapters. Never guess a target offset. */
export async function reviewCopies(from: Epub, to: Epub, marks: Highlight[], signal: AbortSignal) {
  const rows: Candidate[] = []
  for (const source of marks) {
    signal.throwIfAborted()
    rows.push({source, context: await sourceContext(from, source), matches: 0})
  }
  for (const [index, item] of to.spine.entries()) {
    signal.throwIfAborted()
    const doc = document.implementation.createHTMLDocument('')
    const release = mountChapter(doc, to, item.href, false)
    try {
      const {text, chunks} = searchableText(doc.body)
      for (const row of rows) {
        const quote = row.source.text
        if (!quote.trim() || row.matches > 1) continue
        for (let at = text.indexOf(quote); at >= 0; at = text.indexOf(quote, at + 1)) {
          const context = around(text, at, quote.length)
          const before = row.context.before.trimEnd().slice(-16)
          const after = row.context.after.trimStart().slice(0, 16)
          const anchored = (before.trim() && context.before.trimEnd().endsWith(before)) ||
            (after.trim() && context.after.trimStart().startsWith(after))
          if (!anchored && (!row.context.verified || before.trim() || after.trim())) continue
          if (++row.matches > 1) { row.destination = undefined; break }
          const range = matchRange(doc, chunks, {start: at, end: at + quote.length})
          if (!range || range.toString() !== quote) continue
          const fraction = at / Math.max(1, text.length)
          const locator = await captureRange(doc, {href: item.href, type: item.mediaType, locations: {
            progression: fraction, totalProgression: (index + fraction) / to.spine.length,
          }}, range, quote)
          if (locator) row.destination = {...context, href: item.href, locator: JSON.stringify(locator)}
        }
      }
    } finally { release() }
    if (index % 8 === 7) await new Promise(resolve => setTimeout(resolve, 0))
  }
  return rows
}

export default function EditionTransfer({storage, source, target, highlights, t}: {
  storage: Replica; source: ShelfBook; target: ShelfBook; highlights: Highlight[]; t: (key: string) => string
}) {
  const [results, setResults] = useState<Candidate[]>()
  const [copied, setCopied] = useState<string[]>([])
  const [busy, setBusy] = useState(false)
  const [failed, setFailed] = useState(false)
  const operation = useRef<AbortController | null>(null)
  const originals = highlights.filter(h => !h.deleted_at && h.document.content_hash === source.key)
  useEffect(() => {
    setResults(undefined)
    setCopied([])
    setBusy(false)
    return () => operation.current?.abort()
  }, [storage, source.key, target.key])
  async function run(action: (signal: AbortSignal) => Promise<void>) {
    const controller = new AbortController()
    operation.current = controller
    setBusy(true)
    setFailed(false)
    try {
      await action(controller.signal)
      const receipts = await storage.copiedPassages(target.key)
      if (!controller.signal.aborted) setCopied(receipts)
    } catch { if (!controller.signal.aborted) setFailed(true) }
    finally { if (!controller.signal.aborted) setBusy(false) }
  }
  async function review(signal: AbortSignal) {
    const read = async (book: ShelfBook) => {
      const file = await storage.getEpub(book.key)
      if (!file) throw new Error('Missing download')
      const epub = await openEpub(file)
      if (epub.identity.content_hash !== book.key) throw new Error('Edition mismatch')
      return epub
    }
    const rows = await reviewCopies(await read(source), await read(target), originals, signal)
    if (!signal.aborted) setResults(rows)
  }
  if (!originals.length && !results) return null
  return <section aria-busy={busy}>
    <button disabled={busy} onClick={() => void run(review)}>{t('Review highlights to copy')} · {source.title} ({source.key.slice(0,8)}) → {target.title} ({target.key.slice(0,8)})</button>
    {failed && <p role="alert">{t('Could not update these copies. Review the editions again.')}</p>}
    {results?.map(({source: mark, context, matches, destination}) =>
      <article key={mark.id}>
        <div className="edition-comparison">
          <p>{context.before}<mark>{mark.text}</mark>{context.after}</p>
          {destination ? <p>{destination.href} · {destination.before}<mark>{mark.text}</mark>{destination.after}</p> :
            <p>{t(matches > 1 ? 'Multiple matches' : 'No exact match')}</p>}
        </div>
        {mark.comment && <p>{mark.comment}</p>}
        {copied.includes(mark.id)
          ? <button disabled={busy} onClick={() => void run(() => storage.undoPassageCopy(target.key, mark.id))}>{t('Undo copy')}</button>
          : destination && <button disabled={busy} onClick={() => void run(() => storage.copyPassage(mark, target, destination.locator))}>
            {t('Copy highlight and note')}
          </button>}
      </article>)}
  </section>
}
