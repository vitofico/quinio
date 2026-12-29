import { notAFeed, parseOpds2Feed } from './opds2'
import { plainText } from './plainText'
import openCatalogList from '../../../catalogs/open-catalogs.json'

const ATOM = 'http://www.w3.org/2005/Atom'
const OPDS = 'http://opds-spec.org/2010/catalog'
const DC = 'http://purl.org/dc/elements/1.1/'
const DC_TERMS = 'http://purl.org/dc/terms/'
const ACQUISITION = 'http://opds-spec.org/acquisition'
const MAX_FEED_SIZE = 8 * 1024 * 1024
const MAX_BOOK_SIZE = 128 * 1024 * 1024
const MAX_COVER_SIZE = 8 * 1024 * 1024
const MAX_KEPT_COVERS = 200
const MAX_KEPT_COVER_BYTES = 32 * 1024 * 1024
const EPUB_TYPE = 'application/epub+zip'
/** How long a page of a catalog may take before the reader is offered another try. */
export const CATALOG_TIMEOUT_MS = 12_000

export interface OpdsPublication {
  group?: string
  id: string
  title: string
  authors: string[]
  description: string | null
  epubHref: string
  coverHref: string | null
  detailHref: string | null
  metadataId: string | null
  calibreBookId: string | null
  language?: string
  subjects?: string[]
  year?: number
}

export interface OpdsLink {
  title: string
  href: string
}

export interface OpdsSearch {
  href: string
  base: string
}

export interface OpdsFacet extends OpdsLink {
  group: string | null
  active: boolean
}

export interface OpdsFeed {
  url: string
  title: string
  navigation: OpdsLink[]
  publications: OpdsPublication[]
  facets: OpdsFacet[]
  next: string | null
  previous: string | null
  search: OpdsSearch | null
  /** The newest-books feed linked from this one, if any. */
  latest: string | null
  unsupportedAcquisitions?: number
}

export type CatalogRequest = (url: string, init?: RequestInit) => Promise<Response>

interface CatalogOptions {
  url: string
  authorization?: string
  /** Fetches the catalog's own origin in place of the browser, which then never contacts it. */
  request?: CatalogRequest
}

/** A failure a `request` already explained; shown as it is. */
export class CatalogProblem extends Error {}

/** What an HTTP error of the catalog means to the reader; the status itself goes in the error's cause. */
export const refusal = (status: number) => status === 404 || status === 410
  ? 'The catalog has nothing at this address.' : 'The catalog answered with an error. Try again later.'

/** Plain http is fine on Quinio's own origin, or on an origin a `request` reaches for the browser. */
function safeUrl(href: string, base: string, relayed?: string): URL | null {
  if (!href.trim()) return null
  try {
    const url = new URL(href, base)
    if (url.username || url.password) return null
    if (url.protocol === 'https:') return url
    if (url.protocol === 'http:' && (url.origin === relayed || url.origin === new URL(base).origin &&
        typeof location !== 'undefined' && url.origin === location.origin)) return url
  } catch {
    return null
  }
  return null
}

function xmlDocument(source: string): Document {
  if (/<!DOCTYPE|<!ENTITY/i.test(source)) throw new Error(notAFeed, { cause: 'Unsupported catalog XML declarations' })
  const document = new DOMParser().parseFromString(source, 'application/xml')
  if (document.getElementsByTagNameNS('*', 'parsererror').length) throw new Error(notAFeed, { cause: 'Invalid catalog XML' })
  return document
}

function children(node: Element, name: string): Element[] {
  return Array.from(node.children).filter(child => child.localName === name &&
    (child.namespaceURI === ATOM || child.namespaceURI === null))
}

function field(node: Element, name: string): string | null {
  return children(node, name)[0]?.textContent?.trim() || null
}

function baseOf(node: Element, feedUrl: string): string {
  const bases: string[] = []
  for (let element: Element | null = node; element; element = element.parentElement) {
    const base = element.getAttributeNS('http://www.w3.org/XML/1998/namespace', 'base')
    if (base) bases.unshift(base)
  }
  return bases.reduce((base, href) => new URL(href, base).href, feedUrl)
}

function mediaType(link: Element): string {
  return (link.getAttribute('type') ?? '').split(';')[0].trim().toLowerCase()
}

function rel(link: Element): string {
  return link.getAttribute('rel') ?? 'alternate'
}

function hrefOf(link: Element | undefined, base: string, relayed?: string): string | null {
  const href = link?.getAttribute('href')
  if (!link || !href) return null
  try {
    return safeUrl(new URL(href, baseOf(link, base)).href, base, relayed)?.href ?? null
  } catch {
    return null
  }
}

export function parseOpdsFeed(source: string, url: string, relayed?: string, locale = globalThis.document?.documentElement.lang || "en"): OpdsFeed {
  if (source.trimStart().startsWith('{')) return parseOpds2Feed(source, url, href => safeUrl(href, url, relayed)?.href ?? null, locale)
  const root = xmlDocument(source).documentElement
  if (!['feed', 'entry'].includes(root.localName) || (root.namespaceURI && root.namespaceURI !== ATOM)) {
    throw new Error(notAFeed, { cause: 'Expected an OPDS Atom feed' })
  }
  const links = children(root, 'link')
  const searchLink = links.find(link => rel(link) === 'search' &&
    (mediaType(link) === 'application/opensearchdescription+xml' ||
      link.getAttribute('href')?.match(/\{searchTerms\??\}/)))
  const template = searchLink?.getAttribute('href')
  let search: OpdsSearch | null = null
  if (searchLink && template) {
    try { search = { href: template, base: baseOf(searchLink, url) } } catch { /* Invalid xml:base. */ }
  }
  const feed: OpdsFeed = {
    url,
    title: field(root, 'title') ?? '',
    navigation: [],
    publications: [],
    facets: links.flatMap(link => {
      if (rel(link) !== 'http://opds-spec.org/facet') return []
      const title = link.getAttribute('title')?.trim()
      const href = hrefOf(link, url, relayed)
      if (!title || !href) return []
      return [{
        title, href,
        group: link.getAttributeNS(OPDS, 'facetGroup')?.trim() || null,
        active: link.getAttributeNS(OPDS, 'activeFacet') === 'true',
      }]
    }),
    next: hrefOf(links.find(link => rel(link) === 'next'), url, relayed),
    previous: hrefOf(links.find(link => ['previous', 'prev'].includes(rel(link))), url, relayed),
    search,
    latest: hrefOf(links.find(link => rel(link) === 'http://opds-spec.org/sort/new'), url, relayed),
  }
  const byDownload = new Map<string, OpdsPublication>()
  for (const entry of root.localName === 'entry' ? [root] : children(root, 'entry')) {
    const title = field(entry, 'title') ?? 'Untitled'
    const entryLinks = children(entry, 'link')
    const acquisitions = entryLinks.filter(link => [EPUB_TYPE, 'application/epub'].includes(mediaType(link)) &&
      [ACQUISITION, ACQUISITION + '/open-access'].includes(rel(link)))
    const epubHref = acquisitions.map(link => hrefOf(link, url, relayed)).find(Boolean)
    if (!epubHref) {
      if (entryLinks.some(link => rel(link).startsWith(ACQUISITION))) {
        feed.unsupportedAcquisitions = (feed.unsupportedAcquisitions ?? 0) + 1
      }
      const navigation = entryLinks.find(link => mediaType(link) === 'application/atom+xml' &&
        (['subsection', 'alternate', 'related'].includes(rel(link)) ||
          /^http:\/\/opds-spec\.org\/(sort\/|featured|recommended|shelf|subscriptions)/.test(rel(link))))
      const href = hrefOf(navigation, url, relayed)
      if (!href) continue
      feed.navigation.push({ title, href })
      // OPDS marks it with sort/new; Calibre-Web and calibre's server only use the /new path.
      if (rel(navigation!) === 'http://opds-spec.org/sort/new' ||
          (!feed.latest && /\/new\/?$/.test(new URL(href).pathname))) feed.latest = href
      continue
    }
    const covers = ['http://opds-spec.org/image/thumbnail', 'http://opds-spec.org/thumbnail',
      'http://opds-spec.org/image', 'http://opds-spec.org/cover']
    const cover = covers.map(relation => entryLinks.find(link => rel(link) === relation)).find(Boolean)
    const detail = entryLinks.find(link => ['alternate', 'related'].includes(rel(link)) &&
      ['application/atom+xml', 'text/html'].includes(mediaType(link)))
    const summary = children(entry, 'summary')[0] ?? children(entry, 'content')[0]
    const raw = summary?.textContent ?? ''
    const description = ['html', 'text/html'].includes(mediaType(summary ?? entry)) ? plainText(raw) : raw
    byDownload.delete(epubHref)
    byDownload.set(epubHref, {
      title,
      id: field(entry, 'id') ?? epubHref,
      authors: children(entry, 'author').flatMap(author => field(author, 'name') ?? []),
      description: description.replace(/\s+/g, ' ').trim() || null,
      epubHref,
      coverHref: hrefOf(cover, url, relayed),
      detailHref: hrefOf(detail, url, relayed),
      metadataId: [DC_TERMS, DC].flatMap(namespace => Array.from(entry.getElementsByTagNameNS(namespace, 'identifier')))
        .map(identifier => identifier.textContent?.trim()).find(Boolean) ?? null,
      language: [DC_TERMS, DC].flatMap(namespace => Array.from(entry.getElementsByTagNameNS(namespace, 'language')))
        .map(value => value.textContent?.trim()).find(Boolean),
      subjects: children(entry, 'category').flatMap(category => category.getAttribute('label') || category.getAttribute('term') || []),
      // In OPDS `published` is when the entry was added; catalogs such as Calibre-Web put the book's date there.
      year: [...[[DC_TERMS, 'issued'], [DC, 'date'], [DC, 'issued']]
        .flatMap(([namespace, name]) => Array.from(entry.getElementsByTagNameNS(namespace, name), value => value.textContent)),
        field(entry, 'published')].map(value => Number(value?.trim().match(/^\d{4}/)?.[0])).find(Boolean),
      calibreBookId: new URL(epubHref).pathname.match(/\/opds\/download\/(\d+)\/[^/]+\/?$/)?.[1] ?? null,
    })
  }
  feed.publications = Array.from(byDownload.values())
  return feed
}

/** Bytes so far and, when the catalog says, of how many. */
export type DownloadProgress = (received: number, total?: number) => void

async function limitedBody(response: Response, limit: number, onProgress?: DownloadProgress): Promise<Blob> {
  const total = Number(response.headers.get('content-length')) || undefined
  if (total && total > limit) {
    await response.body?.cancel()
    throw new Error('The catalog sent more than Quinio can open.')
  }
  const reader = response.body?.getReader()
  if (!reader) throw new Error('The catalog returned an empty response')
  const pieces: BlobPart[] = []
  let size = 0
  try {
    while (true) {
      const { done, value } = await reader.read().catch((reason: unknown) => {
        // The connection broke mid-body: say so rather than the browser's bare "network error".
        throw reason instanceof TypeError ? new Error('The catalog stopped sending before the end. Try again.') : reason
      })
      if (done) break
      size += value.byteLength
      if (size > limit) {
        await reader.cancel()
        throw new Error('The catalog sent more than Quinio can open.')
      }
      pieces.push(value.slice())
      onProgress?.(size, total)
    }
  } finally {
    reader.releaseLock()
  }
  return new Blob(pieces, { type: response.headers.get('content-type') ?? '' })
}

/**
 * Search templates to use when a catalog's own OpenSearch description cannot be read, matched to it
 * by origin. Project Gutenberg's feeds link a description that answers 404.
 */
const searchFallbacks = (openCatalogList.catalogs as { search?: string }[]).flatMap(catalog => catalog.search ? [catalog.search] : [])

function searchHref(link: OpdsSearch, query: string): string {
  const template = link.href.replace(/\{([?&])([^}]+)\}/g, (_match, operator: string, variables: string) => {
    const field = variables.split(',').find(name => name === 'query' || name === 'searchTerms')
    return field ? `${operator}${field}=${encodeURIComponent(query)}` : ''
  }).replace(/\{query\}/g, encodeURIComponent(query))
  return new URL(template.replace(/\{searchTerms\??\}/g, encodeURIComponent(query))
    .replace(/\{[^{}]+\?\}/g, ''), link.base).href
}

function originOf(url: string): string | undefined {
  try { return new URL(url, typeof location === 'undefined' ? undefined : location.href).origin } catch { return undefined }
}

/** The address a reader typed: a path of this site, or a site with or without its `https://`. */
export function catalogAddress(typed: string): URL {
  const address = typed.trim()
  const complete = address.startsWith('/') || /^[a-z][a-z\d+.-]*:\/\//i.test(address)
  try {
    return new URL(complete ? address : 'https://' + address, location.origin)
  } catch {
    throw new Error('Invalid catalog link')
  }
}

export function makeCatalogClient(options: CatalogOptions) {
  const relayed = options.request ? originOf(options.url) : undefined
  const base = safeUrl(options.url, typeof location === 'undefined' ? options.url : location.href, relayed)
  if (!base) throw new Error('Enter a secure catalog URL')
  const root = base.href
  const origin = base.origin
  const safe = (href: string) => safeUrl(href, root, relayed)

  async function get(href: string, accept: string, signal?: AbortSignal): Promise<Response> {
    const url = safe(href)
    if (!url) throw new Error('Invalid catalog link')
    const headers = new Headers({ Accept: accept })
    const catalogRequest = url.origin === origin ? options.request : undefined
    const authorization = url.origin === origin && !catalogRequest ? options.authorization : undefined
    if (authorization) headers.set('Authorization', authorization)
    let response: Response
    try {
      response = await (catalogRequest ?? fetch)(url.href, {
        headers,
        signal,
        cache: 'no-store',
        credentials: 'omit',
        redirect: catalogRequest || authorization ? 'error' : 'follow',
        referrerPolicy: 'no-referrer',
      })
    } catch (error) {
      if (signal?.aborted || error instanceof CatalogProblem) throw error
      throw new Error('The browser could not reach this catalog. Check its address and browser access settings, or import an EPUB file.')
    }
    if (response.status === 401 || response.status === 403) {
      await response.body?.cancel()
      throw new Error('The catalog requires valid credentials')
    }
    if (!response.ok) {
      await response.body?.cancel()
      throw new Error(refusal(response.status), { cause: `HTTP ${response.status}` })
    }
    return response
  }

  async function feed(href = root, signal?: AbortSignal): Promise<OpdsFeed> {
    const response = await get(href, 'application/opds+json, application/opds-publication+json, application/atom+xml, application/xml, text/xml', signal)
    return parseOpdsFeed(await (await limitedBody(response, MAX_FEED_SIZE)).text(), response.url || href, relayed)
  }

  let home: Promise<OpdsFeed> | undefined

  async function described(href: string, signal?: AbortSignal): Promise<OpdsSearch> {
    const response = await get(href, 'application/opensearchdescription+xml', signal)
    const document = xmlDocument(await (await limitedBody(response, MAX_FEED_SIZE)).text())
    const urls = Array.from(document.getElementsByTagNameNS('*', 'Url'))
    const template = urls.find(node => mediaType(node) === 'application/atom+xml' &&
      node.getAttribute('template')?.includes('{searchTerms'))?.getAttribute('template')
    if (!template) throw new Error('This catalog does not advertise search', { cause: 'No Atom search template' })
    return { href: template, base: response.url || href }
  }

  async function search(link: OpdsSearch, query: string, signal?: AbortSignal): Promise<OpdsFeed> {
    if (/\{(?:searchTerms|query|[?&])/.test(link.href)) return feed(searchHref(link, query), signal)
    const description = new URL(link.href, link.base).href
    let template: OpdsSearch
    try {
      template = await described(description, signal)
    } catch (error) {
      const fallback = signal?.aborted ? undefined : searchFallbacks.find(t => originOf(t) === originOf(description))
      if (!fallback) throw error
      template = { href: fallback, base: description }
    }
    return feed(searchHref(template, query), signal)
  }

  // Covers seen on this visit: going back to a list does not fetch its covers again.
  const covers = new Map<string, Blob>()
  let coverBytes = 0
  function keepCover(href: string, blob: Blob) {
    coverBytes += blob.size - (covers.get(href)?.size ?? 0)
    covers.set(href, blob)
    for (const [oldest, { size }] of covers) {
      if (covers.size <= MAX_KEPT_COVERS && coverBytes <= MAX_KEPT_COVER_BYTES) break
      covers.delete(oldest)
      coverBytes -= size
    }
  }

  async function cover(href: string, signal?: AbortSignal): Promise<Blob> {
    const coverUrl = safe(href)
    if (!coverUrl || ((options.request || options.authorization) && coverUrl.origin !== origin)) {
      throw new Error('This catalog cover is unavailable')
    }
    const kept = covers.get(coverUrl.href)
    if (kept) return kept
    const response = await get(coverUrl.href, 'image/avif, image/webp, image/png, image/jpeg, image/gif', signal)
    const blob = await limitedBody(response, MAX_COVER_SIZE)
    if (!/^image\/(avif|webp|png|jpeg|gif)$/i.test(blob.type.split(';')[0].trim())) throw new Error('Unsupported catalog cover')
    keepCover(coverUrl.href, blob)
    return blob
  }

  return {
    feed,
    cover,
    search,
    /** The cover of a book known only by its download link: found by searching the catalog for its title. */
    async coverOf(title: string, epubHref: string, signal?: AbortSignal): Promise<Blob | undefined> {
      const link = (await (home ??= feed())).search
      if (!link) return
      const wanted = safe(epubHref)?.href
      const match = (await search(link, title, signal)).publications.find(book => book.epubHref === wanted)
      return match?.coverHref ? cover(match.coverHref, signal) : undefined
    },
    async acquire(href: string, signal?: AbortSignal, onProgress?: DownloadProgress): Promise<Blob> {
      const response = await get(href, EPUB_TYPE, signal)
      const blob = await limitedBody(response, MAX_BOOK_SIZE, onProgress)
      const zip = new Uint8Array(await blob.slice(0, 4).arrayBuffer())
      if (zip[0] !== 80 || zip[1] !== 75 || zip[2] !== 3 || zip[3] !== 4) throw new Error('The catalog did not return an EPUB')
      return blob.slice(0, blob.size, EPUB_TYPE)
    },
  }
}
