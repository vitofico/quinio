import { useCallback, useEffect, useRef, useState } from 'react'
import { type Replica, type Highlight, type ShelfBook } from './data'
import type { DiscoveryRequest, DiscussLimits } from './discovery/api'
import { interpolate } from './discovery/translation'
import { Discussion } from './Discussion'
import { passagesOf } from './discuss'
import { notebook, passageSearch } from './notebook'
import { Icon } from './icons'
import './Passages.css'

type Props = {
  storage?: Replica
  passages: Highlight[]
  books: ShelfBook[]
  t: (key: string) => string
  open: (book: ShelfBook, highlight: Highlight) => void
  report: (message: string) => void
  /** Set when the server can think through highlights and the reader opted in to AI. */
  discuss?: { request: DiscoveryRequest; limits: DiscussLimits }
}

const selectable = (h: Highlight) => !!h.text.trim()
const excerpt = (text: string) => (text.length > 60 ? text.slice(0, 60).trimEnd() + '…' : text)

/** One group per book, in the order each book first appears in the list. */
function byBook(list: Highlight[]) {
  const groups = new Map<string, Highlight[]>()
  for (const h of list) {
    const group = groups.get(h.document.content_hash)
    if (group) group.push(h)
    else groups.set(h.document.content_hash, [h])
  }
  return [...groups.values()]
}

const foldPreference = 'notebook-book-disclosures'
type BookFolds = Record<string, boolean>

function useBookFolds(storage: Replica | undefined, report: Props['report']) {
  const [state, setState] = useState({ storage, folds: new Map<string, boolean>() })
  useEffect(() => {
    if (!storage) return
    let live = true
    async function restore(library: Replica) {
      try {
        const saved = await library.getPreference<BookFolds>(foldPreference)
        if (!live || !saved) return
        const entries = Object.entries(saved).filter(([, value]) => typeof value === 'boolean')
        // A click before IndexedDB resolves takes precedence over the stored value.
        setState(current => ({
          storage: library,
          folds: new Map([...entries, ...(current.storage === library ? current.folds : [])]),
        }))
      } catch {
        if (live) report('Storage is unavailable.')
      }
    }
    void restore(storage)
    return () => { live = false }
  }, [storage, report])

  const folds = state.storage === storage ? state.folds : new Map<string, boolean>()
  function change(patch: BookFolds) {
    setState(current => ({
      storage,
      folds: new Map([...(current.storage === storage ? current.folds : []), ...Object.entries(patch)]),
    }))
    // Update only the affected editions so concurrent tabs retain each other's choices.
    void storage?.updatePreference<BookFolds>(foldPreference, old => ({ ...old, ...patch }))
      .catch(() => report('Storage is unavailable.'))
  }
  return [folds, change] as const
}

export function Passages({ storage, passages, books, t, open, report, discuss }: Props) {
  const [query, setQuery] = useState('')
  const [exporting, setExporting] = useState<string>()
  // Search can be folded independently, and each new search reveals all matches.
  const [booksOpen, changeBooks] = useBookFolds(storage, report)
  const [matchesOpen, setMatchesOpen] = useState(new Map<string, boolean>())
  function search(value: string) {
    if (exporting?.startsWith('book:')) setExporting(undefined)
    setQuery(value)
    setMatchesOpen(new Map())
  }
  const searchPassage = useRef(passageSearch()).current
  passages = passages.filter(item => item.deleted_at == null)
  const [selection, setSelection] = useState<'general' | 'chat'>()
  const chat = selection === 'chat' && !!discuss
  const selecting = !!selection
  const [selected, setSelected] = useState<Set<string>>(new Set())
  const [discussing, setDiscussing] = useState<Highlight[]>()
  const opener = useRef<HTMLButtonElement>(null)
  const wasDiscussing = useRef(false)
  const stop = useCallback(() => setDiscussing(undefined), [])
  const available = !!discuss
  useEffect(() => {
    // Revoking AI leaves ordinary notebook selection available.
    if (available) return
    setDiscussing(undefined)
    setSelection(mode => mode === 'chat' ? 'general' : mode)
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
  const normalizedQuery = query.trim().toLocaleLowerCase()
  const filtered = normalizedQuery ? passages.filter(item => searchPassage(item, normalizedQuery)) : passages
  const groups = byBook(filtered)
  const byKey = new Map(books.map(book => [book.key, book]))
  const expanded = normalizedQuery ? matchesOpen : booksOpen
  function setExpanded(patch: BookFolds) {
    if (exporting?.startsWith('book:') && patch[exporting.slice(5)] === false) setExporting(undefined)
    if (normalizedQuery) setMatchesOpen(current => new Map([...current, ...Object.entries(patch)]))
    else changeBooks(patch)
  }
  const defaultOpen = !!normalizedQuery || groups.length === 1
  const isOpen = (group: Highlight[]) => expanded.get(group[0].document.content_hash) ?? defaultOpen
  const expandAll = (open: boolean) => setExpanded(Object.fromEntries(groups.map(group => [group[0].document.content_hash, open])))
  function choose(rows: Highlight[], checked: boolean) {
    setSelection(mode => mode ?? 'general')
    setSelected(current => {
      const next = new Set(current)
      for (const { id } of rows) {
        if (checked) next.add(id)
        else next.delete(id)
      }
      return next
    })
  }
  function exportPanel(scope: string, title: string, rows: Highlight[]) {
    const expanded = exporting === scope
    return <>
      <button type="button" className="export-toggle" aria-expanded={expanded}
        onClick={() => setExporting(expanded ? undefined : scope)}>{title} ({rows.length})</button>
      {expanded && <div className="export-choices"><ExportChoices rows={rows} t={t} /></div>}
    </>
  }
  const checking = selecting && !discussing
  const list = (
    <div>
      <h1>{t('Notebook')}</h1>
      {passages.length > 0 ? (
        <div className="tools">
          <label className="search">
            <Icon name="search" />
            <input
              type="search"
              aria-label={t('Search passages or comments')}
              placeholder={t('Search')}
              value={query}
              onChange={(e) => search(e.target.value)}
            />
          </label>
          {!selecting && <>
            <button onClick={() => setSelection('general')}>{t('Select')}</button>
            {discuss && <button className="primary" disabled={!filtered.some(selectable)}
              onClick={() => { setExporting(undefined); setSelection('chat') }}>
              {t('Think it through')}
            </button>}
          </>}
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
      {passages.length > 0 && <div className="actions notebook-actions">
        {query && <button onClick={() => search('')}>{t('Show all passages')}</button>}
        {!chat && !discussing && storage && <ReviewCards storage={storage} t={t} passages={checking ? chosen : filtered} />}
        {!chat && !discussing && exportPanel('notebook', t('Export notebook'), checking ? chosen : filtered)}
        {groups.length > 1 && <div className="book-folds">
          <button type="button" className="ghost" disabled={groups.every(isOpen)} onClick={() => expandAll(true)}>{t('Expand all')}</button>
          <button type="button" className="ghost" disabled={!groups.some(isOpen)} onClick={() => expandAll(false)}>{t('Collapse all')}</button>
        </div>}
      </div>}
      {/* The live region stays in place; only its text changes. */}
      <div className={checking ? 'tools select-bar' : undefined}>
        <span role="status">
          {checking && chat && !chosen.length && <>{t('Choose passages from one or more books.')}<br /></>}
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
              setSelection(undefined)
              setExporting(undefined)
              setSelected(new Set())
            }}
          >
            {t('Cancel')}
          </button>
        </>)}
      </div>
      {/* A query replaces the full notebook in one DOM operation. Refined queries reuse matching rows. */}
      <div key={query.trim() ? 'matches' : 'notebook'}>
      {groups.map((group, groupIndex) => {
        const first = group[0]
        const key = first.document.content_hash
        const book = byKey.get(key)
        const title = first.book_title || book?.title || t('Untitled book')
        const author = first.book_author || book?.authors?.join(', ') || book?.author
        const source = [first.book_title, first.book_author].filter(Boolean).join(', ')
        const visible = isOpen(group)
        const scope = 'book:' + key
        const showSelection = checking || (!discussing && (exporting === 'notebook' || exporting === scope))
        const choices = showSelection ? group.filter(selectable) : []
        const picked = choices.filter(h => selected.has(h.id))
        return (
          <section className="quote-group" key={key}>
            <h2>
              <button type="button" className="book-disclosure" aria-expanded={visible}
                onClick={() => setExpanded({ [key]: !visible })}>
                <span id={`notebook-title-${groupIndex}`}>{title}{' '}{author && <small>{author}</small>}</span>{' '}
                <span className="passage-count">
                  {group.length === 1 ? t('1 passage') : interpolate(t, '{count} passages', { count: group.length })}
                  {' '}{picked.length > 0 && <small>{interpolate(t, 'Selected: {count}', { count: picked.length })}</small>}
                </span>
              </button>
            </h2>
            {visible && <>
              {!chat && !discussing && exportPanel(scope, t('Export this book') + ' · ' + title, checking ? picked : group)}
              {choices.length > 0 && <label className="check notebook-select-book">
                <input type="checkbox" checked={picked.length === choices.length}
                  aria-describedby={`notebook-title-${groupIndex}`}
                  ref={node => { if (node) node.indeterminate = picked.length > 0 && picked.length < choices.length }}
                  onChange={event => choose(choices, event.target.checked)} />
                {t('Select all shown passages in this book')}
              </label>}
              {group.map((h, index) => (
                <article className="quote" key={h.id}>
                  {showSelection && selectable(h) && (
                    <label className="check">
                      <input
                        type="checkbox"
                        checked={selected.has(h.id)}
                        aria-label={interpolate(t, 'Select: {passage}', { passage: excerpt(h.text) })}
                        onChange={event => choose([h], event.target.checked)}
                      />
                      {t('Select')}
                    </label>
                  )}
                  <blockquote>{h.text}</blockquote>
                  {h.comment && <p>{h.comment}</p>}
                  <div className="actions">
                    <button
                      className="ghost"
                      aria-label={[t('Copy as quote'), excerpt(h.text), groupIndex + 1, index + 1].join(' · ')}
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
                      <button className="ghost" aria-label={[t(book.hasDownload ? 'Open passage' : 'Open your copy'), excerpt(h.text), groupIndex + 1, index + 1].join(' · ')}
                        onClick={() => open(book, h)}>
                        {t(book.hasDownload ? 'Open passage' : 'Open your copy')}
                      </button>
                    )}
                  </div>
                </article>
              ))}
            </>}
          </section>
        )
      })}
      </div>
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

function ExportChoices({rows, t}: {rows: Highlight[]; t: Props['t']}) {
  const [includeNotes, setIncludeNotes] = useState(false)
  const [includeLocations, setIncludeLocations] = useState(false)
  function exportNotes(rows: Highlight[], format: 'json' | 'md' | 'jsonld') {
    const url = URL.createObjectURL(new Blob([notebook(rows, format, includeNotes, includeLocations)], {type: format === 'jsonld' ? 'application/ld+json' : format === 'json' ? 'application/json' : 'text/markdown;charset=utf-8'}))
    const link = document.createElement('a')
    link.href = url
    link.download = 'quinio-notebook.' + format
    link.click()
    window.setTimeout(() => URL.revokeObjectURL(url), 1000)
  }
  return <>
    <p>{t('Exports the selected passages, or the current search results.')}</p>
    <label><input type="checkbox" checked={includeNotes} onChange={event => setIncludeNotes(event.target.checked)} />
      {t('Include private comments')} ({rows.filter(row => row.comment).length})</label>
    <label><input type="checkbox" checked={includeLocations} onChange={event => setIncludeLocations(event.target.checked)} />{t('Include locations')}</label>
    <button onClick={() => {setIncludeLocations(false); setIncludeNotes(false)}}>{t('Quotations only')}</button>
    <div className="actions">
      <button onClick={() => exportNotes(rows, 'md')} disabled={!rows.length}>{t('Export Markdown')}</button>
      <button onClick={() => exportNotes(rows, 'json')} disabled={!rows.length}>{t('Export JSON')}</button>
      <button onClick={() => exportNotes(rows, 'jsonld')} disabled={!rows.length}>Web Annotation (JSON-LD)</button>
    </div>
  </>
}

function ReviewCards({storage, passages, t}: {storage: Replica; passages: Highlight[]; t: Props['t']}) {
  const [ids, setIds] = useState<string[]>()
  const [reveal, setReveal] = useState(false)
  const [failed, setFailed] = useState(false)
  const [busy, setBusy] = useState(false)
  const card = ids?.map(id => passages.find(p => p.id === id)).find(Boolean)
  const key = 'passage-review'
  const dialog = useRef<HTMLDialogElement>(null)
  const reviewing = ids !== undefined
  useEffect(() => {
    const node = dialog.current
    if (!node || !reviewing) return
    node.showModal()
    return () => node.close()
  }, [reviewing])
  async function review(delay?: number) {
    setFailed(false)
    setBusy(true)
    setReveal(false)
    try {
      if (delay === undefined) {
        const due = await storage.getPreference<Record<string, number>>(key)
        setIds(passages.filter(p => p.text.trim() && (due?.[p.id] ?? 0) <= Date.now()).slice(0,5).map(p => p.id))
      } else if (card) {
        await storage.updatePreference<Record<string, number>>(key, old => ({...old, [card.id]: Date.now() + delay}))
        setIds(ids => ids?.filter(id => id !== card.id))
      }
    } catch { setFailed(true) } finally { setBusy(false) }
  }
  return <section>
    <button disabled={busy} onClick={() => void review()}>{t('Review up to five passages')}</button>
    {!ids && failed && <p role="alert">{t('shelf.unavailable')}</p>}
    {ids && <dialog ref={dialog} className="ask" aria-label={t('Review up to five passages')}
      onCancel={event => {event.preventDefault(); if (!busy) setIds(undefined)}}>
      {card ? <>
        <blockquote aria-live="polite">{card.text}</blockquote>
        {reveal && <p>{card.book_title} · {card.comment}</p>}
        <button disabled={busy} onClick={() => setReveal(true)}>{t('Reveal')}</button>
        <button disabled={busy} onClick={() => void review(600_000)}>{t('Again in 10 minutes')}</button>
        <button disabled={busy} onClick={() => void review(86_400_000)}>{t('Tomorrow')}</button>
      </> : <p>{t('No more cards due')}</p>}
      <button disabled={busy} onClick={() => setIds(undefined)}>{t('Close')}</button>
      {failed && <p role="alert">{t('shelf.unavailable')}</p>}
    </dialog>}
  </section>
}
