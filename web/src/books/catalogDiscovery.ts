import type { ShelfBook } from '../data'
import { normalizeIsbn } from '../discovery/books'
import type { OpdsPublication } from './opds'

export function words(value: string) {
  return value.normalize('NFKD').replace(/\p{M}/gu, '').toLowerCase().replace(/[^\p{L}\p{N}]+/gu, ' ').trim()
}

export const isbn = (value?: string | null) => normalizeIsbn(value?.replace(/^(?:urn:)?isbn:/i, ''))

/** Keep every edition actionable, even when title and author happen to coincide. */
export function work(title: string, author: string, fallback: string) {
  const name = words(author)
  const heading = words(title)
  return name && heading && heading !== 'untitled' ? JSON.stringify([heading, name]) : fallback
}

export function ownership(books: ShelfBook[]) {
  const links = new Map<string, ShelfBook>()
  const identifiers = new Map<string, ShelfBook | null>()
  for (const book of books) {
    if (book.opds_href) links.set(JSON.stringify([book.catalog_id ?? '', book.opds_href]), book)
    const id = isbn(book.isbn) ?? isbn(book.metadata_id)
    if (id) identifiers.set(id, identifiers.has(id) ? null : book)
  }
  return (sourceId: string, publication: OpdsPublication) => {
    const link = links.get(JSON.stringify([sourceId, publication.epubHref]))
    if (link) return link
    const id = isbn(publication.metadataId)
    const book = id && identifiers.get(id)
    if (!book) return
    if (book.editionConflict || (book.language && publication.language &&
      book.language.toLowerCase() !== publication.language.toLowerCase())) return
    return book
  }
}

export type DiscoveryFilters = { language: string; subject: string; period: string; availability: string }
export const clearFilters: DiscoveryFilters = {language: '', subject: '', period: '', availability: ''}
export function matchesFilters(filter: DiscoveryFilters, entry: {
  language?: string | null; subjects?: string[]; year?: number | null; owned?: ShelfBook
}) {
  if (filter.language && entry.language?.toLowerCase() !== filter.language) return false
  if (filter.subject && !entry.subjects?.some(subject => words(subject).includes(words(filter.subject)))) return false
  if (filter.period && (!entry.year || (filter.period === 'early' ? entry.year >= 1900 :
    filter.period === 'modern' ? entry.year < 1900 || entry.year >= 2000 : entry.year < 2000))) return false
  if (filter.availability === 'new') return !entry.owned
  if (filter.availability === 'offline') return entry.owned?.hasDownload
  if (filter.availability === 'hosted') return !!entry.owned?.hosted_book_id
  return true
}
