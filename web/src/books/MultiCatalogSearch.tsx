import { useEffect, useRef, useState } from 'react'
import { makeCatalogClient, type OpdsPublication } from './opds'

export type SearchCatalog = {id: string; name: string; client: ReturnType<typeof makeCatalogClient>}
type Result = {source: SearchCatalog; books?: OpdsPublication[]; error?: string; busy?: boolean}

export async function searchCatalog(source: SearchCatalog, query: string, signal: AbortSignal) {
  const home = await source.client.feed(undefined, signal)
  if (!home.search) throw new Error('This catalog does not advertise search')
  return (await source.client.search(home.search, query, signal)).publications
}

/** Only explicitly checked sources receive the query. A failed source never hides the others. */
export function MultiCatalogSearch({sources, onAcquire, onRead, t}: {
  sources: SearchCatalog[]; onAcquire: (blob: Blob, publication: OpdsPublication, source: SearchCatalog) => Promise<string>;
  onRead: (key: string) => void; t: (key: string) => string;
}) {
  const [selected, setSelected] = useState<Set<string>>(new Set())
  const [query, setQuery] = useState('')
  const [submitted, setSubmitted] = useState('')
  const [results, setResults] = useState<Result[]>([])
  const [imports, setImports] = useState<Record<string, {key?: string; busy?: boolean; error?: string}>>({})
  const operations = useRef(new Map<string, AbortController>()).current
  useEffect(() => () => { operations.forEach(controller => controller.abort()); operations.clear() }, [operations])
  async function search(source: SearchCatalog, terms: string) {
    operations.get(source.id)?.abort()
    const controller = new AbortController()
    operations.set(source.id, controller)
    setResults(current => [...current.filter(result => result.source.id !== source.id), {source, busy: true}])
    const timeout = window.setTimeout(() => controller.abort(), 12_000)
    try {
      const books = await searchCatalog(source, terms, controller.signal)
      if (operations.get(source.id) === controller) setResults(current => current.map(result => result.source.id === source.id ? {source, books} : result))
    } catch (error) {
      if (operations.get(source.id) === controller) setResults(current => current.map(result => result.source.id === source.id ? {source,
        error: controller.signal.aborted ? 'Catalog search timed out. Retry this source.' : error instanceof Error ? error.message : String(error)} : result))
    } finally { clearTimeout(timeout); if (operations.get(source.id) === controller) operations.delete(source.id) }
  }
  function submit() {
    operations.forEach(controller => controller.abort()); operations.clear()
    setResults([]); setImports({}); setSubmitted(query.trim())
    for (const source of sources.filter(source => selected.has(source.id))) void search(source, query.trim())
  }
  async function acquire(source: SearchCatalog, book: OpdsPublication, id: string) {
    setImports(current => ({...current, [id]: {busy: true}}))
    try {
      const key = await onAcquire(await source.client.acquire(book.epubHref), book, source)
      setImports(current => ({...current, [id]: {key}}))
    } catch (error) { setImports(current => ({...current, [id]: {error: error instanceof Error ? error.message : String(error)}})) }
  }
  return <details>
    <summary>{t('Search selected catalogs')}</summary>
    <p>{t('Search terms go only to catalogs you select. Results keep their source and edition; translations remain separate.')}</p>
    <form onSubmit={event => {event.preventDefault(); submit()}}>
      <fieldset><legend>{t('Choose catalogs to search')}</legend>{sources.map(source => <label key={source.id}>
        <input type="checkbox" checked={selected.has(source.id)} onChange={event => setSelected(current => {
          const next = new Set(current); if (event.target.checked) next.add(source.id); else next.delete(source.id); return next
        })} />{source.name}</label>)}</fieldset>
      <label>{t('Search')}<input type="search" value={query} onChange={event => setQuery(event.target.value)} /></label>
      <button disabled={!query.trim() || !selected.size}>{t('Search selected catalogs')}</button>
    </form>
    {results.map(({source, books, error, busy}) => <section key={source.id} aria-label={source.name}>
      <h3>{source.name}</h3>
      {busy && <p role="status">{t('Searching…')}</p>}
      {error && <><p role="alert">{t(error)}</p><button onClick={() => void search(source, submitted)}>{t('Retry this source')}</button></>}
      {books && !books.length && <p>{t('No matching EPUBs in this source')}</p>}
      {books && <ul>{books.map(book => {
        const id = source.id + ':' + book.epubHref, imported = imports[id]
        return <li key={id}><strong>{book.title}</strong> · {book.authors.join(', ')} {book.language && `(${book.language})`}
          {imported?.key ? <button onClick={() => onRead(imported.key!)}>{t('Read now')}</button> :
            <button disabled={imported?.busy} onClick={() => void acquire(source, book, id)}>{t(imported?.busy ? 'Downloading…' : 'Download EPUB')}</button>}
          {imported?.error && <p role="alert">{t(imported.error)}</p>}
        </li>
      })}</ul>}
    </section>)}
  </details>
}
