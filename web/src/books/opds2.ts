import type { OpdsFeed, OpdsLink, OpdsPublication } from './opds'
import { plainText } from './plainText'

/** Shown when an answer is no feed; what exactly was wrong with it is the error's cause. */
export const notAFeed = 'This address did not answer with a catalog Quinio can read. Check the address.'

type ObjectValue = Record<string, unknown>
const object = (value: unknown): ObjectValue => value && typeof value === 'object' && !Array.isArray(value) ? value as ObjectValue : {}
const objects = (value: unknown): ObjectValue[] => Array.isArray(value) ? value.map(object) : []
function localizedText(value: unknown, locale: string): string {
  if (typeof value === 'string') return value
  const localized = object(value)
  const entries = Object.entries(localized).filter((entry): entry is [string, string] => typeof entry[1] === 'string' && !!entry[1].trim())
  for (const tag of [locale.toLowerCase(), locale.toLowerCase().split('-')[0]]) {
    const match = entries.find(([key]) => key.toLowerCase() === tag)
    if (match) return match[1]
  }
  return entries.find(([key]) => key.toLowerCase() === 'en')?.[1] ?? entries[0]?.[1] ?? ''
}
const relations = (link: ObjectValue) => Array.isArray(link.rel) ? link.rel : [link.rel]

/** OPDS 2 plain EPUB acquisition, mapped to the same reader model as Atom catalogs. */
export function parseOpds2Feed(source: string, url: string, resolve: (href: string) => string | null, locale = 'en'): OpdsFeed {
  const text = (value: unknown) => localizedText(value, locale)
  let root: ObjectValue
  try { root = object(JSON.parse(source)) } catch (cause) { throw new Error(notAFeed, { cause }) }
  if (!root.metadata || (!Array.isArray(root.publications) && !Array.isArray(root.navigation) &&
      !Array.isArray(root.groups) && !Array.isArray(root.links))) throw new Error(notAFeed, { cause: 'Expected an OPDS JSON feed' })
  const links = objects(root.links)
  const linkWith = (rel: string) => links.find(link => relations(link).includes(rel))
  const href = (link: ObjectValue | undefined) => typeof link?.href === 'string' ? resolve(link.href) : null
  const navigation = (items: ObjectValue[]): OpdsLink[] => items.flatMap(link => {
    const target = href(link)
    return target ? [{title: text(link.title) || target, href: target}] : []
  })
  const groups = objects(root.groups)
  const entries = [
    ...objects(root.publications).map(entry => ({entry, group: ''})),
    ...groups.flatMap(group => objects(group.publications).map(entry => ({entry, group: text(object(group.metadata).title)}))),
  ]
  if (!entries.length && links.some(link => relations(link).some(rel =>
    typeof rel === 'string' && rel.startsWith('http://opds-spec.org/acquisition')))) entries.push({entry: root, group: ''})
  const seen = new Set<string>()
  let unsupportedAcquisitions = 0
  const publications: OpdsPublication[] = []
  for (const {entry, group} of entries) {
    const metadata = object(entry.metadata), entryLinks = objects(entry.links)
    const acquisitions = entryLinks.filter(link => ['application/epub+zip', 'application/epub'].includes(String(link.type).split(';')[0].trim().toLowerCase()) &&
      relations(link).some(rel => rel === 'http://opds-spec.org/acquisition' || rel === 'http://opds-spec.org/acquisition/open-access'))
    const epubHref = acquisitions.map(href).find(Boolean)
    if (!epubHref) { unsupportedAcquisitions++; continue }
    if (seen.has(epubHref)) continue
    seen.add(epubHref)
    const author = metadata.author
    const authors = (Array.isArray(author) ? author : author === undefined ? [] : [author]).flatMap(value => {
      const name = typeof value === 'string' ? value : text(object(value).name)
      return name ? [name] : []
    })
    const image = objects(entry.images).find(link => /^image\//.test(String(link.type))) ?? objects(entry.images)[0]
    const language = Array.isArray(metadata.language) ? metadata.language[0] : metadata.language
    const subject = metadata.subject
    const subjects = (Array.isArray(subject) ? subject : [subject]).flatMap(value =>
      (typeof value === 'string' ? value : text(object(value).name)) || [])
    publications.push({...(group ? {group} : {}), id: text(metadata.identifier) || epubHref, title: text(metadata.title) || 'Untitled', authors,
      description: plainText(text(metadata.description)).replace(/\s+/g, ' ').trim() || null,
      epubHref, coverHref: href(image), detailHref: href(entryLinks.find(link => relations(link).includes('alternate'))),
      year: Number(text(metadata.published).match(/^\d{4}/)?.[0]) || undefined,
      subjects,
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
