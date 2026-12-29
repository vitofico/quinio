import { afterEach, describe, expect, it, vi } from 'vitest'
import { translator } from '../language'
import { catalogAddress, makeCatalogClient, parseOpdsFeed } from './opds'

const base = 'https://catalog.example/books/opds'
const source = `<feed xmlns="http://www.w3.org/2005/Atom" xmlns:dc="http://purl.org/dc/elements/1.1/">
  <title>My Books</title>
  <link rel="next" href="?page=2" />
  <link rel="search" type="application/opensearchdescription+xml" href="search.xml"/>
  <entry><id>subjects</id><title>Subjects</title><link rel="subsection" type="application/atom+xml;profile=opds-catalog" href="subjects"/></entry>
  <entry xml:base="https://cdn.example/library/">
    <id>42</id><title>One Book</title><author><name>Example Author</name></author>
    <dc:identifier>urn:isbn:9780141036144</dc:identifier>
    <summary type="html">&lt;p&gt;One short book&lt;/p&gt;</summary>
    <link rel="http://opds-spec.org/acquisition/open-access" type="application/epub+zip" href="42.epub" />
    <link rel="http://opds-spec.org/image" href="covers/42.jpg" />
  </entry>
  <entry><id>bad</id><title>Bad link</title><link rel="http://opds-spec.org/acquisition" type="application/epub+zip" href="https://name:secret@cdn.example/hide.epub"/></entry>
</feed>`

afterEach(() => vi.unstubAllGlobals())

describe('OPDS catalogs', () => {
  it('resolves nested feed bases, acquisitions, cover links and pagination', () => {
    const feed = parseOpdsFeed(source, base)
    expect(feed.next).toBe(base + '?page=2')
    expect(feed.navigation).toEqual([{ title: 'Subjects', href: 'https://catalog.example/books/subjects' }])
    expect(feed.publications).toHaveLength(1)
    expect(feed.publications[0]).toMatchObject({
      title: 'One Book',
      authors: ['Example Author'],
      epubHref: 'https://cdn.example/library/42.epub',
      coverHref: 'https://cdn.example/library/covers/42.jpg',
      description: 'One short book',
      metadataId: 'urn:isbn:9780141036144',
    })
  })

  it('reads named, active OPDS filters from the feed and resolves their relative URLs', () => {
    const withFacets = source.replace('<title>My Books</title>', `
      <title>My Books</title>
      <link rel="http://opds-spec.org/facet" xmlns:f="http://opds-spec.org/2010/catalog"
        xml:base="/works/" title="Italian" href="?lang=it" f:facetGroup="Language" f:activeFacet="true"/>
      <link rel="http://opds-spec.org/facet" xmlns:f="http://opds-spec.org/2010/catalog"
        title="French" href="?lang=fr" f:facetGroup="Language"/>
      <link rel="http://opds-spec.org/facet" title="Invalid" href="javascript:ignored"/>
    `)
    expect(parseOpdsFeed(withFacets, base).facets).toEqual([
      { title: 'Italian', href: 'https://catalog.example/works/?lang=it', group: 'Language', active: true },
      { title: 'French', href: base + '?lang=fr', group: 'Language', active: false },
    ])
  })

  it('finds the newest-books feed by OPDS relation or Calibre-Web path', () => {
    const entry = (rel: string, href: string) =>
      `<entry><title>${href}</title><link ${rel} type="application/atom+xml;profile=opds-catalog" href="${href}"/></entry>`
    const feed = (...entries: string[]) => parseOpdsFeed(`<feed xmlns="http://www.w3.org/2005/Atom">${entries.join('')}</feed>`, base)
    expect(feed(entry('', '/opds/books'), entry('', '/opds/new')).latest).toBe('https://catalog.example/opds/new')
    expect(feed(entry('', '/opds/new'), entry('rel="http://opds-spec.org/sort/new"', '/recent')).latest)
      .toBe('https://catalog.example/recent')
    expect(feed(entry('', '/opds/newsletters')).latest).toBeNull()
  })

  it('binds authorization to the configured catalog origin', async () => {
    const zip = new Uint8Array([80, 75, 3, 4, 0, 0])
    const mockFetch = vi.fn(async (href: string, _init?: RequestInit) =>
      new Response(href === base ? source : zip))
    vi.stubGlobal('fetch', mockFetch)
    const client = makeCatalogClient({ url: base, authorization: 'Basic demo' })
    const feed = await client.feed()
    await client.acquire(feed.publications[0].epubHref)
    expect(new Headers(mockFetch.mock.calls[0][1]?.headers).get('Authorization')).toBe('Basic demo')
    expect(mockFetch.mock.calls[0][1]?.redirect).toBe('error')
    expect(new Headers(mockFetch.mock.calls[1][1]?.headers).has('Authorization')).toBe(false)
    expect(mockFetch.mock.calls[1][1]?.credentials).toBe('omit')
  })

  it('uses the separately authenticated catalog request only for its selected origin', async () => {
    const catalogRequest = vi.fn(async (_url: string, _init?: RequestInit) => new Response(source))
    const mockFetch = vi.fn(async (_url: string, _init?: RequestInit) =>
      new Response(new Uint8Array([80, 75, 3, 4, 0, 0])))
    vi.stubGlobal('fetch', mockFetch)
    const client = makeCatalogClient({ url: base, request: catalogRequest })
    const feed = await client.feed()
    await client.acquire(feed.publications[0].epubHref)
    expect(catalogRequest).toHaveBeenCalledTimes(1)
    expect(catalogRequest.mock.calls[0][0]).toBe(base)
    expect(catalogRequest.mock.calls[0][1]?.redirect).toBe('error')
    expect(mockFetch.mock.calls[0][0]).toBe('https://cdn.example/library/42.epub')
    expect(mockFetch.mock.calls[0][1]?.credentials).toBe('omit')
  })

  it('does not request an external cover from a private catalog', async () => {
    const catalogRequest = vi.fn(async (_url: string) => new Response(source))
    const mockFetch = vi.fn(async (_url: string) => new Response('cover', { headers: { 'Content-Type': 'image/jpeg' } }))
    vi.stubGlobal('fetch', mockFetch)
    const client = makeCatalogClient({ url: base, request: catalogRequest })
    const feed = await client.feed()
    const cover = feed.publications[0].coverHref!
    await expect(client.cover(cover)).rejects.toThrow('cover is unavailable')
    expect(catalogRequest).toHaveBeenCalledTimes(1)
    expect(mockFetch).not.toHaveBeenCalled()
    await expect(makeCatalogClient({ url: base }).cover(cover)).resolves.toMatchObject({ type: 'image/jpeg' })
    expect(mockFetch).toHaveBeenCalledTimes(1)
  })

  it('finds the cover of a book known only by its download link', async () => {
    const found = source.replace('rel="search" type="application/opensearchdescription+xml" href="search.xml"',
      'rel="search" type="application/atom+xml" href="find?q={searchTerms}"')
    const mockFetch = vi.fn(async (href: string) => href.endsWith('.jpg')
      ? new Response('image', { headers: { 'Content-Type': 'image/jpeg' } })
      : new Response(found))
    vi.stubGlobal('fetch', mockFetch)
    const client = makeCatalogClient({ url: base })
    await expect(client.coverOf('One Book', 'https://cdn.example/library/42.epub')).resolves.toMatchObject({ type: 'image/jpeg' })
    await expect(client.coverOf('One Book', 'https://cdn.example/library/43.epub')).resolves.toBeUndefined()
    expect(mockFetch.mock.calls.map(([url]) => url)).toEqual([
      base, 'https://catalog.example/books/find?q=One%20Book', 'https://cdn.example/library/covers/42.jpg',
      'https://catalog.example/books/find?q=One%20Book',
    ])
  })

  it('resolves OpenSearch descriptions and URL-encodes user input', async () => {
    const description = '<OpenSearchDescription xmlns="http://a9.com/-/spec/opensearch/1.1/"><Url type="application/atom+xml" template="find?q={searchTerms}&amp;page={startPage?}"/></OpenSearchDescription>'
    const mockFetch = vi.fn(async (href: string) => new Response(href.endsWith('search.xml') ? description : source))
    vi.stubGlobal('fetch', mockFetch)
    const client = makeCatalogClient({ url: base })
    const feed = await client.feed()
    await client.search(feed.search!, 'a + b')
    expect(mockFetch.mock.calls.map(([url]) => url)).toEqual([
      base, 'https://catalog.example/books/search.xml', 'https://catalog.example/books/find?q=a%20%2B%20b&page=',
    ])
  })

  it('searches with the open catalogs template when the OpenSearch description is gone', async () => {
    const gutenberg = 'https://www.gutenberg.org/ebooks.opds/'
    const root = source.replace('href="search.xml"', 'href="https://www.gutenberg.org/catalog/osd-books.xml"')
    const mockFetch = vi.fn(async (href: string) => href.includes('osd-books') ? new Response('', { status: 404 }) : new Response(root))
    vi.stubGlobal('fetch', mockFetch)
    const client = makeCatalogClient({ url: gutenberg })
    await client.search((await client.feed()).search!, 'alice wonderland')
    expect(mockFetch.mock.calls.map(([url]) => url)).toEqual([
      gutenberg, 'https://www.gutenberg.org/catalog/osd-books.xml',
      'https://www.gutenberg.org/ebooks/search.opds/?query=alice%20wonderland',
    ])
  })

  it('rejects non-EPUB responses and external XML declarations', async () => {
    vi.stubGlobal('fetch', vi.fn(async () => new Response('<html>Authentication required</html>')))
    const client = makeCatalogClient({ url: base })
    await expect(client.acquire(base)).rejects.toThrow('did not return an EPUB')
    expect(() => parseOpdsFeed('<!DOCTYPE feed SYSTEM "https://other.example/external">' + source, base)).toThrow('Quinio can read')
  })

  it('reports a download cut off mid-body instead of a bare network error', async () => {
    const body = new ReadableStream<Uint8Array>({
      start(controller) {
        controller.enqueue(new Uint8Array([80, 75, 3, 4]))
        controller.error(new TypeError('network error'))
      },
    })
    vi.stubGlobal('fetch', vi.fn(async () => new Response(body)))
    const client = makeCatalogClient({ url: base })
    await expect(client.acquire(base)).rejects.toThrow('stopped sending before the end')
  })

  it('reports a book as it arrives', async () => {
    const body = () => new ReadableStream<Uint8Array>({
      start(controller) {
        controller.enqueue(new Uint8Array([80, 75, 3, 4]))
        controller.enqueue(new Uint8Array(6))
        controller.close()
      },
    })
    for (const total of [10, undefined]) {
      vi.stubGlobal('fetch', vi.fn(async () => new Response(body(), { headers: total ? { 'content-length': '10' } : {} })))
      const seen = vi.fn()
      await makeCatalogClient({ url: base }).acquire(base, undefined, seen)
      expect(seen.mock.calls).toEqual([[4, total], [10, total]])
    }
  })
})

describe('OPDS 2 JSON interoperability', () => {
  const publication = {metadata: {identifier: 'urn:isbn:9780141036144', title: 'One Book', author: [{name: 'Example Author'}], language: 'it'},
    links: [{rel: 'http://opds-spec.org/acquisition/open-access', type: 'application/epub+zip', href: '42.epub'}],
    images: [{type: 'image/jpeg', href: '42.jpg'}]}
  it('maps JSON navigation, plain EPUB, search, facets and pagination into the Atom model', () => {
    const feed = parseOpdsFeed(JSON.stringify({metadata: {title: 'My Books'},
      navigation: [{title: 'Subjects', href: 'subjects'}], publications: [publication,
        {metadata: {title: 'DRM only'}, links: [{rel: 'http://opds-spec.org/acquisition/borrow', type: 'application/vnd.adobe.adept+xml', href: 'loan'}]}],
      links: [{rel: 'next', href: '?page=2'}, {rel: 'search', href: 'search{?query}'}],
      facets: [{metadata: {title: 'Language'}, links: [{title: 'Italian', href: '?lang=it', properties: {activeFacet: true}}]}],
    }), base)
    expect(feed.navigation).toEqual([{title: 'Subjects', href: 'https://catalog.example/books/subjects'}])
    expect(feed.publications[0]).toMatchObject({title: 'One Book', authors: ['Example Author'], language: 'it',
      epubHref: 'https://catalog.example/books/42.epub', coverHref: 'https://catalog.example/books/42.jpg'})
    expect(feed.next).toBe(base + '?page=2')
    expect(feed.facets[0]).toMatchObject({group: 'Language', active: true})
    expect(feed.unsupportedAcquisitions).toBe(1)
  })
  it('negotiates JSON and expands its search template before resolving', async () => {
    const request = vi.fn(async (_href: string, _init?: RequestInit) => new Response(JSON.stringify({metadata: {title: 'Books'}, publications: [publication],
      links: [{rel: 'search', href: 'search{?query}'}]})))
    const client = makeCatalogClient({url: base, request})
    const home = await client.feed()
    await client.search(home.search!, 'A & B')
    expect(request.mock.calls[1][0]).toBe('https://catalog.example/books/search?query=A%20%26%20B')
    expect(new Headers(request.mock.calls[0][1]?.headers).get('Accept')).toContain('application/opds+json')
  })
})

import mixed from '../../../contracts/opds-mixed.json'

it('reads the Android contract with a root, two groups, localized names and a duplicate target', () => {
  const feed = parseOpdsFeed(JSON.stringify(mixed), base, undefined, 'es-MX')
  expect(feed.title).toBe('Mi biblioteca')
  expect(feed.publications.map(p => p.title)).toEqual(['One','Dos','Trois'])
  expect(feed.publications[1]).toMatchObject({group:'Group A', authors:['Anna','Bruno','Carla']})
  expect(parseOpdsFeed(JSON.stringify(mixed), base, undefined, 'it').publications[1].title).toBe('Due')
})

it('resolves usable acquisitions and localized metadata across both feeds', () => {
  const rel = 'http://opds-spec.org/acquisition'
  const links = ['http://other.example/book', 'book.epub'].map(href => ({rel, href, type: 'Application/EPUB+ZIP; profile=x'}))
  const metadata = {title: {en: ' ', es: 'Hola'}}
  const json = parseOpdsFeed(JSON.stringify({metadata, publications: [{metadata, links}]}), base)
  const atom = parseOpdsFeed(`<feed>
    <link rel="search" href="?q={searchTerms?}" type="application/atom+xml"/>
    <link rel="http://opds-spec.org/sort/new" href="latest" type="application/atom+xml"/>
    <entry><summary type="text">1 &lt; 2 and 3 &gt; 2</summary>
      ${links.map(l => `<link rel="${l.rel}" href="${l.href}" type="${l.type}"/>`).join('')}
    </entry></feed>`, base)
  for (const feed of [atom, json]) expect(feed.publications[0].epubHref).toBe(new URL('book.epub',base).href)
  expect(atom.publications[0].description).toBe('1 < 2 and 3 > 2')
  expect(atom.search?.href).toBe('?q={searchTerms?}')
  expect(atom.latest).toBe(new URL('latest', base).href)
  expect(json.publications[0].title).toBe('Hola')
})

it('accepts a cover media type with parameters', async () => {
  const client = makeCatalogClient({url:base, request: async () => new Response('png', {headers:{'Content-Type':'image/png; name=cover.png'}})})
  expect((await client.cover('/cover.png')).size).toBe(3)
})

it('reads descriptions written in HTML as prose in both kinds of feed', () => {
  const link = {rel: 'http://opds-spec.org/acquisition', href: 'book.epub', type: 'application/epub+zip'}
  const atom = (type: string, summary: string) => parseOpdsFeed(`<feed><entry><summary type="${type}">${summary}</summary>
    <link rel="${link.rel}" href="${link.href}" type="${link.type}"/></entry></feed>`, base).publications[0].description
  const json = (description: string) =>
    parseOpdsFeed(JSON.stringify({metadata: {}, publications: [{metadata: {description}, links: [link]}]}), base).publications[0].description
  expect(atom('html', '&lt;p&gt;Tom &amp;amp; Jerry&lt;/p&gt;&lt;p&gt;Again&lt;/p&gt;')).toBe('Tom & Jerry Again')
  expect(atom('text', 'Write &lt;p&gt; &amp;amp; go')).toBe('Write <p> &amp; go')
  expect(json('<p>The reader&#8217;s<br>book</p>')).toBe('The reader’s book')
  expect(json('1 < 2 & 3 > 2')).toBe('1 < 2 & 3 > 2')
})

it('dates a book by its own date before the day it entered the catalog', () => {
  const year = (dates: string) => parseOpdsFeed(`<feed xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:dcterms="http://purl.org/dc/terms/">
    <entry>${dates}<link rel="http://opds-spec.org/acquisition" href="book.epub" type="application/epub+zip"/></entry></feed>`, base).publications[0].year
  const added = '<published>2024-05-01T00:00:00Z</published>'
  expect(year(added + '<dcterms:issued>1925</dcterms:issued>')).toBe(1925)
  expect(year(added + '<dc:date>1925-04-10</dc:date>')).toBe(1925)
  expect(year(added + '<dcterms:issued>unknown</dcterms:issued>')).toBe(2024)
  expect(year(added)).toBe(2024)
  expect(year('')).toBeUndefined()
})

it('explains every failure of a catalog in the reader’s language and keeps the detail as its cause', async () => {
  const answering = (response: () => Response) => makeCatalogClient({url: base, request: async () => response()})
  const failure = (work: () => Promise<unknown>) => work().then(() => { throw new Error('should fail') }, (error: Error) => error)
  const failures = await Promise.all([
    ...['<html', '<html/>', '<!DOCTYPE feed><feed/>', '{', '{"title":"An API"}'].map(body => answering(() => new Response(body))),
    answering(() => new Response('', {status: 404})), answering(() => new Response('', {status: 503})),
    answering(() => new Response(null)), answering(() => new Response('x', {headers: {'Content-Length': '9999999999'}})),
  ].map(client => failure(() => client.feed())))
  failures.push(await failure(() => answering(() => new Response('')).feed('http://elsewhere.example/')))
  failures.push(await failure(() => answering(() => new Response('<OpenSearchDescription/>')).search({href: 'search.xml', base}, 'x')))
  for (const {message} of failures) expect(translator('it')(message), message).not.toBe(message)
  expect(failures.slice(0, 7).every(error => error.cause)).toBe(true)
  expect(failures[6].cause).toBe('HTTP 503')
})

it('takes a catalog address without its scheme', () => {
  expect(catalogAddress(' books.example.org/opds ').href).toBe('https://books.example.org/opds')
  expect(catalogAddress('localhost:8080/opds').href).toBe('https://localhost:8080/opds')
  expect(catalogAddress('http://books.example.org/opds').href).toBe('http://books.example.org/opds')
  expect(catalogAddress('/opds').href).toBe(location.origin + '/opds')
  expect(catalogAddress('ftp://books.example.org').protocol).toBe('ftp:')
  expect(() => catalogAddress('my books')).toThrow('Invalid catalog link')
})
