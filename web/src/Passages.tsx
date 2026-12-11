import { useCallback, useEffect, useRef, useState } from 'react'
import { type Highlight, type ShelfBook } from './data'
import type { DiscoveryRequest, DiscussLimits } from './discovery/api'
import { interpolate } from './discovery/translation'
import { Discussion } from './Discussion'
import { passagesOf } from './discuss'
import { notebook, passageSearch } from './notebook'
import { Icon } from './icons'

type Props = {
  passages: Highlight[]
  books: ShelfBook[]
  t: (key: string) => string
  open: (book: ShelfBook, highlight: Highlight) => void
  report: (message: string) => void
  /** Set when the server can think through highlights and the reader opted in to AI. */
  discuss?: { request: DiscoveryRequest; limits: DiscussLimits }
}

/** One group per book, in the order each book first appears in the list. */
const selectable = (h: Highlight) => !!h.text.trim()
const excerpt = (text: string) => (text.length > 60 ? text.slice(0, 60).trimEnd() + '…' : text)

function byBook(list: Highlight[]) {
  const groups = new Map<string, Highlight[]>()
  for (const h of list) {
    const group = groups.get(h.document.content_hash)
    if (group) group.push(h)
    else groups.set(h.document.content_hash, [h])
  }
  return [...groups.values()]
}

export function Passages({ passages, books, t, open, report, discuss }: Props) {
  const [query, setQuery] = useState('')
  const [includeNotes, setIncludeNotes] = useState(true)
  const [includeLocations, setIncludeLocations] = useState(true)
  const searchPassage = useRef(passageSearch()).current
  passages = passages.filter(item => item.deleted_at == null)
  const [selecting, setSelecting] = useState(false)
  const [selected, setSelected] = useState<Set<string>>(new Set())
  const [discussing, setDiscussing] = useState<Highlight[]>()
  const opener = useRef<HTMLButtonElement>(null)
  const wasDiscussing = useRef(false)
  const stop = useCallback(() => setDiscussing(undefined), [])
  const available = !!discuss
  useEffect(() => {
    // AI settings gone (an error, the opt-in withdrawn): leave selection and close the panel.
    if (available) return
    setDiscussing(undefined)
  }, [available])
  useEffect(() => {
    // Focus goes back to the button that opened the conversation.
    if (wasDiscussing.current && !discussing) opener.current?.focus()
    wasDiscussing.current = !!discussing
  }, [discussing])
  // Only highlights that still exist and have text count: one deleted elsewhere drops out.
  const chosen = passages.filter((h) => selected.has(h.id) && selectable(h))
  const max = discuss?.limits.max_highlights ?? 0
  const tooMany = !!discuss && chosen.length > max
  const normalizedQuery = query.toLocaleLowerCase()
  const filtered = passages.filter(item => searchPassage(item, normalizedQuery))
  const groups = byBook(filtered)
  const toggle = (id: string) =>
    setSelected((current) => {
      const next = new Set(current)
      if (!next.delete(id)) next.add(id)
      return next
    })
  const checking = selecting && !discussing
  function exportNotes(rows: Highlight[], format: 'json' | 'md') {
    const url = URL.createObjectURL(new Blob([notebook(rows, format, includeNotes, includeLocations)], {type: format === 'json' ? 'application/json' : 'text/markdown;charset=utf-8'}))
    const link = document.createElement('a')
    link.href = url
    link.download = 'quinio-notebook.' + format
    link.click()
    window.setTimeout(() => URL.revokeObjectURL(url), 1000)
  }
  const list = (
    <div>
      <h1>{t('Highlights')}</h1>
      {passages.length > 0 ? (
        <div className="tools">
          <label className="search">
            <Icon name="search" />
            <input
              type="search"
              aria-label={t('Search passages or comments')}
              placeholder={t('Search passages or comments')}
              value={query}
              onChange={(e) => setQuery(e.target.value)}
            />
          </label>
          {!selecting && (
            <button onClick={() => setSelecting(true)}>{t('Select')}</button>
          )}
        </div>
      ) : (
        <section className="empty">
          <span className="empty-icon">
            <Icon name="highlights" />
          </span>
          <h2>{t('No saved passages')}</h2>
          <p>{t('Select text while reading and choose Save highlight. Your passages and notes collect here.')}</p>
        </section>
      )}
      {passages.length > 0 && <details>
        <summary>{t('Export notebook')}</summary>
        <p>{t('Exports the selected passages, or the current search results.')}</p>
        <label><input type="checkbox" checked={includeNotes} onChange={event => setIncludeNotes(event.target.checked)} />{t('Include private comments')}</label>
        <label><input type="checkbox" checked={includeLocations} onChange={event => setIncludeLocations(event.target.checked)} />{t('Include locations')}</label>
        <div className="actions">
          <button onClick={() => exportNotes(checking ? chosen : filtered, 'md')} disabled={checking && !chosen.length}>{t('Export Markdown')}</button>
          <button onClick={() => exportNotes(checking ? chosen : filtered, 'json')} disabled={checking && !chosen.length}>{t('Export JSON')}</button>
        </div>
      </details>}
      {/* The live region stays in place; only its text changes. */}
      <div className={checking ? 'tools select-bar' : undefined}>
        <span role="status">
          {checking && interpolate(t, 'Selected: {count}', { count: chosen.length })}
          {checking && tooMany && <><br />{interpolate(t, 'Discussion accepts up to {max} passages.', { max })}</>}
        </span>
        {checking && (<>
          {discuss && <button
            ref={opener}
            className="primary"
            disabled={!chosen.length || tooMany}
            // Numbered in the order shown, across books.
            onClick={() => chosen.length && setDiscussing(byBook(chosen).flat())}
          >
            {t('Think it through')}
          </button>}
          <button
            className="ghost"
            onClick={() => {
              setSelecting(false)
              setSelected(new Set())
            }}
          >
            {t('Cancel')}
          </button>
        </>)}
      </div>
      {groups.map((group) => {
        const first = group[0]
        const book = books.find((b) => b.key === first.document.content_hash)
        const source = [first.book_title, first.book_author].filter(Boolean).join(', ')
        return (
          <section className="quote-group" key={first.document.content_hash}>
            <button className="ghost" aria-label={t('Export this book') + ': ' + (first.book_title || book?.title || '')} onClick={() => exportNotes(group, 'md')}>{t('Export this book')}</button>
            <h2>
              {first.book_title || book?.title}
              {first.book_author && <small>{first.book_author}</small>}
            </h2>
            {group.map((h) => (
              <article className="quote" key={h.id}>
                {checking && selectable(h) && (
                  <label className="check">
                    <input
                      type="checkbox"
                      checked={selected.has(h.id)}
                      aria-label={interpolate(t, 'Select: {passage}', { passage: excerpt(h.text) })}
                      onChange={() => toggle(h.id)}
                    />
                    {t('Select')}
                  </label>
                )}
                <blockquote>{h.text}</blockquote>
                {h.comment && <p>{h.comment}</p>}
                <div className="actions">
                  <button
                    className="ghost"
                    onClick={async () => {
                      try {
                        await navigator.clipboard.writeText(h.text + ' — ' + source)
                      } catch (e) {
                        report(String(e))
                      }
                    }}
                  >
                    {t('Copy as quote')}
                  </button>
                  {book && (
                    <button className="ghost" onClick={() => open(book, h)}>
                      {t(book.hasDownload ? 'Open passage' : 'Open your copy')}
                    </button>
                  )}
                </div>
              </article>
            ))}
          </section>
        )
      })}
      {passages.length > 0 && !filtered.length && (
        <p className="muted">{t('No matching passages')}</p>
      )}
    </div>
  )
  return (
    <div className={discuss && discussing ? 'discussing' : undefined}>
      {list}
      {discuss && discussing && (
        <Discussion
        request={discuss.request}
        limits={discuss.limits}
        passages={passagesOf(discussing, books)}
        t={t}
        close={stop}
        />
      )}
    </div>
  )
}
