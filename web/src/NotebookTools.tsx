import { useEffect, useRef, useState } from 'react'
import type { Highlight, Replica } from './data'
import { FormattedNote } from './FormattedNote'
import { QuoteCard } from './QuoteCard'
import { ask } from './ask'
import {
  colourNames, colours, emptyOrganisation, linkedIds, organisationKey, setTags, tagsOf, toggleLink,
  type Filters, type Organisation,
} from './notebookOrganisation'

type Translate = (key: string) => string
type Edit = (edit: (old: Organisation) => Organisation) => Promise<void>
export type StoreHighlight = (item: Highlight) => Promise<void>

export function useOrganisation(storage?: Replica) {
  const [state, setState] = useState<{storage: Replica; data: Organisation} | null>(null)
  const [failure, setFailure] = useState<Replica>()
  useEffect(() => {
    if (!storage) return
    let live = true
    storage.getPreference<Organisation>(organisationKey).then(value => {
      if (!live) return
      setFailure(undefined)
      setState({storage, data: value?.links && value.legend && value.tags ? value : emptyOrganisation})
    }, () => { if (live) setFailure(storage) })
    return () => { live = false }
  }, [storage])
  const edit: Edit = async change => {
    if (!storage) return
    const data = await storage.updatePreference<Organisation>(organisationKey, old => change(old ?? emptyOrganisation))
    setState({storage, data})
  }
  const available = !!state && state.storage === storage
  return {data: available ? state.data : emptyOrganisation, edit: available ? edit : undefined, failed: !!storage && storage === failure}
}

export function NotebookFilters({rows, filters, change, data, t}: {
  rows: Highlight[]; filters: Filters; change: (next: Filters) => void; data: Organisation; t: Translate
}) {
  const books = new Map(rows.map(h => [h.document.content_hash, h.book_title || t('Untitled book')]))
  const authors = [...new Set(rows.map(h => h.book_author).filter((a): a is string => !!a))].sort()
  const tags = [...new Set(rows.flatMap(h => tagsOf(data, h.id)))].sort()
  function dropdown(field: keyof Filters, title: string, values: [string, string][]) {
    return <label>{title}
      <select value={filters[field]} onChange={event => change({...filters, [field]: event.target.value})}>
        <option value="">{t('Any')}</option>
        {values.map(([id, name]) => <option key={id} value={id}>{name}</option>)}
      </select>
    </label>
  }
  return <section className="notebook-filters" aria-label={t('Filters')}>
    {dropdown('book', t('Book'), [...books].sort((a,b) => a[1].localeCompare(b[1])))}
    {dropdown('author', t('Author'), authors.map(a => [a,a]))}
    {dropdown('colour', t('Highlight colour'), colours.map(c => [c,[t(colourNames[c]),data.legend[c]].filter(Boolean).join(' · ')]))}
    {dropdown('notes', t('Comments'), [['yes',t('With comments')],['no',t('Without comments')]])}
    {tags.length > 0 && dropdown('tag', t('Tag'), tags.map(a => [a,a]))}
    <label>{t('Saved from')}<input type="date" value={filters.after} max={filters.before}
      onChange={e => change({...filters, after:e.target.value})} /></label>
    <label>{t('Saved until')}<input type="date" value={filters.before} min={filters.after}
      onChange={e => change({...filters, before:e.target.value})} /></label>
  </section>
}

/** What the dialog must ask about before it goes away. */
type Unsaved = { current: { comment: boolean; labels: boolean } }

function EditComment({item, save, unsaved, t}: {item: Highlight; save: StoreHighlight; unsaved: Unsaved; t: Translate}) {
  const [original, setOriginal] = useState(item.comment ?? '')
  const [text, setText] = useState(original)
  const [busy, setBusy] = useState(false)
  const [failed, setFailed] = useState(false)
  const conflict = original !== (item.comment ?? '')
  useEffect(() => { unsaved.current.comment = text !== original }, [unsaved, text, original])
  async function submit() {
    setFailed(false)
    setBusy(true)
    try {
      const comment = text.trim()
      await save({...item, comment: comment || null, updated_at: Math.max(Date.now(),item.updated_at + 1)})
      setOriginal(comment)
      setText(comment)
    } catch { setFailed(true) } finally { setBusy(false) }
  }
  return <div>
    <label>{t('Private comment')}
      <textarea maxLength={4000} rows={4} value={text} disabled={busy} onChange={e => setText(e.target.value)} />
    </label>
    <small>{t('Use **bold**, *italic*, - lists and https links.')}</small>
    {text && <FormattedNote text={text} />}
    {conflict && !busy && <p role="alert">{t('Comment changed. Reopen to edit the latest version.')}</p>}
    {failed && <p role="alert">{t('Storage is unavailable.')}</p>}
    <button disabled={busy || conflict || text === original} onClick={submit}>{t('Save comment')}</button>
  </div>
}

function Organise({item, data, edit, rows, show, unsaved, t}: {
  unsaved: Unsaved; item: Highlight; data: Organisation; edit: Edit; rows: Highlight[]; show: (id:string) => void; t: Translate
}) {
  const [terms, setTerms] = useState('')
  const [tags, changeTags] = useState(tagsOf(data, item.id).join(', '))
  const [meaning, changeMeaning] = useState(data.legend[item.colour] ?? '')
  const [failed, setFailed] = useState(false)
  const [busy, setBusy] = useState(false)
  const links = new Set(linkedIds(data, item.id))
  const candidates = terms.trim() ? rows.filter(row => row.id !== item.id && !links.has(row.id) &&
    [row.book_title,row.book_author,row.text,row.comment].join(' ').toLocaleLowerCase().includes(terms.trim().toLocaleLowerCase())).slice(0,8) : []
  async function apply(change: Parameters<Edit>[0]) {
    setFailed(false)
    setBusy(true)
    try { await edit(change) } catch { setFailed(true) } finally { setBusy(false) }
  }
  const dirtyTags = tagsOf(data,item.id).join(', ') !== tags
  const dirtyLegend = (data.legend[item.colour] ?? '') !== meaning
  useEffect(() => { unsaved.current.labels = dirtyTags || dirtyLegend }, [unsaved, dirtyTags, dirtyLegend])
  return <div className="notebook-organise">
    <small>{t('Tags, colour meanings and links stay in this browser.')}</small>
    <label>{t('Tags, separated by commas')}
      <input maxLength={500} value={tags} disabled={busy} onChange={e => changeTags(e.target.value)} />
    </label>
    <label>{t('Meaning for all highlights of this colour')} · {t(colourNames[item.colour])}
      <input maxLength={50} value={meaning} disabled={busy} onChange={e => changeMeaning(e.target.value)} />
    </label>
    <button disabled={busy || !(dirtyTags || dirtyLegend)} onClick={() => {
      void apply(old => {
        const updated = dirtyTags ? setTags(old,item.id,tags) : old
        return dirtyLegend ? {...updated, legend:{...old.legend, [item.colour]:meaning.trim()}} : updated
      })
      changeTags(tagsOf(setTags(emptyOrganisation,item.id,tags), item.id).join(', '))
      changeMeaning(meaning.trim())
    }}>{t('Save labels')}</button>
    <h3>{t('Linked passages')}</h3>
    {rows.filter(row => links.has(row.id)).map(row => <div className="actions" key={row.id}>
      <button onClick={() => show(row.id)}>{row.book_title} · {row.text.slice(0,100)}</button>
      <button disabled={busy} onClick={() => void apply(old => toggleLink(old,item.id,row.id,false))}>{t('Unlink')}</button>
    </div>)}
    <label>{t('Find a passage to link')}<input type="search" value={terms} onChange={e => setTerms(e.target.value)} /></label>
    {terms.trim() && !candidates.length && <small>{t('No matching passages')}</small>}
    {candidates.map(row => <button key={row.id} disabled={busy} onClick={() => void apply(old => toggleLink(old,item.id,row.id,true))}>
      {t('Link passage')} · {row.book_title} · {row.text.slice(0,100)}
    </button>)}
    {failed && <p role="alert">{t('Storage is unavailable.')}</p>}
  </div>
}

export function PassageDialog({item, rows, data, edit, save, show, close, t}: {
  item: Highlight; rows: Highlight[]; data: Organisation; edit?: Edit; save?: StoreHighlight
  show: (id: string) => void; close: () => void; t: Translate
}) {
  const dialog = useRef<HTMLDialogElement>(null)
  const [card, setCard] = useState(false)
  const unsaved = useRef({comment: false, labels: false})
  const asking = useRef(false), answered = useRef(false)
  async function leave(action: () => void) {
    if (unsaved.current.comment || unsaved.current.labels) {
      asking.current = true
      const discard = await ask(t('Discard what you wrote and did not save?'),
        {confirm: t('Discard'), cancel: t('Keep editing'), destructive: true})
      asking.current = false
      if (!discard) return
    }
    action()
  }
  useEffect(() => {
    const node = dialog.current!
    node.showModal()
    return () => node.close()
  }, [])
  return <dialog ref={dialog} className="ask passage-dialog" aria-label={t('Passage details')}
    onCancel={event => {
      event.preventDefault()
      // One Escape can reach both the question and this dialog: then it was the answer.
      if (asking.current) answered.current = !event.cancelable
      else if (event.cancelable) void leave(close)
    }}
    // On a repeated Escape a browser may close the dialog without letting the page object: open it again and ask.
    onClose={() => {
      dialog.current?.showModal()
      if (!answered.current) void leave(close)
      answered.current = false
    }}>
    <div className="actions"><button onClick={() => void leave(close)}>{t('Close')}</button></div>
    <h2>{item.book_title || t('Untitled book')}</h2>
    <small>{[item.book_author, new Date(item.created_at).toLocaleDateString(document.documentElement.lang || 'en')].filter(Boolean).join(' · ')}</small>
    <blockquote>{item.text}</blockquote>
    <button aria-expanded={card} onClick={() => setCard(!card)}>{t('Quotation card')}</button>
    {card && <QuoteCard item={item} t={t} />}
    {save ? <EditComment item={item} save={save} unsaved={unsaved} t={t} /> : item.comment && <FormattedNote text={item.comment} />}
    {edit && <Organise {...{item, rows, data, edit, unsaved, t}} show={id => void leave(() => show(id))} />}
  </dialog>
}
