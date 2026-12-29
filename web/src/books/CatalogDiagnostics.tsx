import { useState } from 'react'
import { CATALOG_TIMEOUT_MS, type makeCatalogClient, type OpdsFeed } from './opds'

export function catalogCapabilities(feed: OpdsFeed) {
  return {browse: Boolean(feed.navigation.length || feed.publications.length), acquisition: feed.publications.length > 0,
    search: Boolean(feed.search), pagination: Boolean(feed.next || feed.previous), latest: Boolean(feed.latest)}
}

/** A deliberate feed-only check: never downloads a book or sends search terms. */
export function CatalogDiagnostics({client, t}: {client: ReturnType<typeof makeCatalogClient>; t: (key: string) => string}) {
  const [result, setResult] = useState<ReturnType<typeof catalogCapabilities>>()
  const [error, setError] = useState('')
  const [busy, setBusy] = useState(false)
  const labels = {browse: 'Browsing', acquisition: 'EPUB download links', search: 'Search', pagination: 'Pagination', latest: 'Newest books'}
  async function check() {
    setBusy(true); setError(''); setResult(undefined)
    const controller = new AbortController()
    const timeout = window.setTimeout(() => controller.abort(), CATALOG_TIMEOUT_MS)
    try { setResult(catalogCapabilities(await client.feed(undefined, controller.signal))) }
    catch (error) { setError(error instanceof Error ? error.message : String(error)) }
    finally { clearTimeout(timeout); setBusy(false) }
  }
  return <details>
    <summary>{t('Catalog capabilities')}</summary>
    <p>{t('Checks this catalog’s home feed without downloading books. Listed links are advertised capabilities, not a guarantee that every book is available.')}</p>
    <button disabled={busy} onClick={() => void check()}>{t(busy ? 'Checking…' : 'Test catalog')}</button>
    {result && <dl>{Object.entries(result).map(([name, value]) => <div key={name}><dt>{t(labels[name as keyof typeof labels])}</dt>
      <dd>{t(value ? 'Available' : name === 'acquisition' ? 'No plain EPUB link on this page' : 'Not advertised by this feed')}</dd></div>)}</dl>}
    {error && <p role="alert">{t(error)}</p>}
  </details>
}
