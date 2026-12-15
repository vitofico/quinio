import { useEffect, useState } from 'react'
import type { Replica } from '../data'
import type { DiscoveryBook } from './books'
import { tasteLabels } from './tasteLabels'
import { profileLabels } from './profileLabels'
import './reflection.css'

type Props = { storage: Replica; lang: string }
type Entries = Map<string, string>
const key = 'journal-entries'
const listeners = new Set<(store: Replica, id: string) => void>()
function notify(store: Replica, id: string) {
  for (const listener of listeners) listener(store, id)
}

// Keep user-written reflections independently editable after a book or its history goes away.
// Only the opaque key and the reader's own text are stored.
export function JournalArchive({books, storage, lang}: Props & {books: readonly DiscoveryBook[]}) {
  const [entries, setEntries] = useState<{store: Replica; rows: Entries}>()
  const [error, setError] = useState(false)
  const copy = profileLabels(lang)
  useEffect(() => {
    let revision = 0
    function load(store: Replica) {
      if (store !== storage) return
      const number = ++revision
      void store.getPreference<Entries>(key).then(rows => {
        if (number === revision) setEntries({store, rows: rows ?? new Map()})
      }).catch(() => { if (number === revision) setError(true) })
    }
    load(storage)
    listeners.add(load)
    return () => { revision++; listeners.delete(load) }
  }, [storage])
  const rows = entries?.store === storage ? entries.rows : undefined
  const titles = new Map(books.map(b => ['book:' + b.id, b.title]))
  return <>
    <p className="hint">{copy('local')} {copy('keep')}</p>
    {error && <p role="alert">{tasteLabels(lang)('storageError')}</p>}
    {!!rows?.size && <details>
      <summary>{copy('all')} · {rows.size}</summary>
      {[...rows].map(([id, text]) => <Reflection key={id} id={id} title={(titles.get(id) ?? '') + ' “' + text.slice(0,48) + (text.length > 48 ? '…' : '') + '”'}
        storage={storage} lang={lang} />)}
    </details>}
  </>
}

export function Reflection({id, title, storage, lang}: Props & {id: string; title: string}) {
  const [expanded, setExpanded] = useState(false)
  const [saved, setSaved] = useState<{store: Replica; text: string}>()
  const [draft, setDraft] = useState('')
  const [error, setError] = useState<'conflict'|'failed'>()
  const [busy, setBusy] = useState(false)
  const [done, setDone] = useState(false)
  const copy = profileLabels(lang)

  const loaded = saved?.store === storage ? saved.text : undefined
  useEffect(() => {
    if (loaded === undefined || busy || draft !== loaded) return
    function reload(store: Replica, changed: string) {
      if (store === storage && changed === id) {
        setDone(false)
        setSaved(undefined)
      }
    }
    listeners.add(reload)
    return () => { listeners.delete(reload) }
  }, [storage, id, loaded, draft, busy])
  useEffect(() => {
    if (!expanded || loaded !== undefined) return
    let live = true
    void storage.getPreference<Entries>(key).then(entries => {
      if (!live) return
      const value = entries?.get(id)
      setSaved({store: storage, text: value ?? ''})
      setDraft(value ?? '')
    }).catch(() => { if (live) setError('failed') })
    return () => { live = false }
  }, [expanded, storage, id, loaded])
  async function save() {
    if (loaded === undefined) return
    setBusy(true)
    setError(undefined)
    const conflict = new Error()
    try {
      const text = draft.trim()
      await storage.updatePreference<Entries>(key, previous => {
        const entries = previous ?? new Map()
        if ((entries.get(id) ?? '') !== loaded) throw conflict
        if (text) entries.set(id, text)
        else entries.delete(id)
        return entries
      })
      notify(storage, id)
      setSaved({store: storage, text})
      setDraft(text)
      setDone(true)
    } catch (reason) { setError(reason === conflict ? 'conflict' : 'failed') }
    finally { setBusy(false) }
  }
  return <details className="journal-entry" onToggle={event => setExpanded(event.currentTarget.open)}>
    <summary>{copy('journal')} · {title}</summary>
    {loaded !== undefined && <>
      <textarea rows={4} value={draft} aria-label={title} disabled={busy}
        onChange={e => { setDraft(e.target.value); setDone(false) }} />
      <button className="primary" disabled={busy || draft.trim() === loaded} onClick={() => void save()}>{copy('save')}</button>
      {done && <span role="status">{copy('saved')}</span>}
    </>}
    {error && <p role="alert">{error === 'conflict' ? copy('conflict') : tasteLabels(lang)('storageError')}</p>}
  </details>
}
