import type { OpdsFeed, OpdsLink, OpdsPublication } from './opds'

type ObjectValue = Record<string, unknown>
const object = (value: unknown): ObjectValue => value && typeof value === 'object' && !Array.isArray(value) ? value as ObjectValue : {}
const objects = (value: unknown): ObjectValue[] => Array.isArray(value) ? value.map(object) : []
function text(value: unknown): string {
  if (typeof value === 'string') return value
  const localized = object(value)
  return typeof localized.en === 'string' ? localized.en : Object.values(localized).find((v): v is string => typeof v === 'string') ?? ''
}
const relations = (link: ObjectValue) => Array.isArray(link.rel) ? link.rel : [link.rel]

/** OPDS 2 plain EPUB acquisition, mapped to the same reader model as Atom catalogs. */
export function parseOpds2Feed(source: string, url: string, resolve: (href: string) => string | null): OpdsFeed {
  const root = object(JSON.parse(source))
  if (!root.metadata || (!Array.isArray(root.publications) && !Array.isArray(root.navigation) &&
      !Array.isArray(root.groups) && !Array.isArray(root.links))) throw new Error('Expected an OPDS JSON feed')
  const links = objects(root.links)
  const linkWith = (rel: string) => links.find(link => relations(link).includes(rel))
  const href = (link: ObjectValue | undefined) => typeof link?.href === 'string' ? resolve(link.href) : null
  const navigation = (items: ObjectValue[]): OpdsLink[] => items.flatMap(link => {
    const target = href(link)
    return target ? [{title: text(link.title) || target, href: target}] : []
  })
  const groups = objects(root.groups)
  const entries = Array.isArray(root.publications) ? objects(root.publications) :
    groups.length ? groups.flatMap(group => objects(group.publications)) :
      links.some(link => relations(link).some(rel => typeof rel === 'string' && rel.startsWith('http://opds-spec.org/acquisition'))) ? [root] : []
  let unsupportedAcquisitions = 0
  const publications: OpdsPublication[] = []
  for (const entry of entries) {
    const metadata = object(entry.metadata), entryLinks = objects(entry.links)
    const acquisition = entryLinks.find(link => ['application/epub+zip', 'application/epub'].includes(String(link.type).split(';')[0]) &&
      relations(link).some(rel => rel === 'http://opds-spec.org/acquisition' || rel === 'http://opds-spec.org/acquisition/open-access'))
    const epubHref = href(acquisition)
    if (!epubHref) { unsupportedAcquisitions++; continue }
    const author = metadata.author
    const authors = (Array.isArray(author) ? author : author === undefined ? [] : [author]).flatMap(value => {
      const name = typeof value === 'string' ? value : text(object(value).name)
      return name ? [name] : []
    })
    const image = objects(entry.images).find(link => /^image\//.test(String(link.type))) ?? objects(entry.images)[0]
    const language = Array.isArray(metadata.language) ? metadata.language[0] : metadata.language
    publications.push({id: text(metadata.identifier) || epubHref, title: text(metadata.title) || 'Untitled', authors,
      description: text(metadata.description).replace(/<[^>]+>/g, ' ').replace(/\s+/g, ' ').trim() || null,
      epubHref, coverHref: href(image), detailHref: href(entryLinks.find(link => relations(link).includes('alternate'))),
      metadataId: text(metadata.identifier) || null, calibreBookId: null,
      language: typeof language === 'string' ? language : undefined,
    })
  }
  const search = linkWith('search')
  const searchHref = typeof search?.href === 'string' ? search.href : undefined
  return {url, title: text(object(root.metadata).title), navigation: navigation([
    ...objects(root.navigation), ...groups.flatMap(group => objects(group.navigation)),
  ]), publications, next: href(linkWith('next')), previous: href(linkWith('previous') ?? linkWith('prev')),
  latest: href(linkWith('http://opds-spec.org/sort/new')),
  search: searchHref ? {href: searchHref, base: url} : null,
  facets: objects(root.facets).flatMap(facet => navigation(objects(facet.links)).map(link => ({...link,
    group: text(object(facet.metadata).title) || null,
    active: objects(facet.links).some(value => value.href && resolve(String(value.href)) === link.href && object(value.properties).activeFacet === true),
  }))), unsupportedAcquisitions}
}
