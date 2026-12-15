import type { Highlight } from './data'

export type Colour = Highlight['colour']
export const colours: Colour[] = ['YELLOW', 'GREEN', 'PINK']
export const colourNames = { YELLOW: 'Yellow', GREEN: 'Green', PINK: 'Pink' }
export type Organisation = {
  legend: Partial<Record<Colour, string>>
  tags: Record<string, string[]>
  links: [string, string][]
}
export const emptyOrganisation: Organisation = { legend: {}, tags: {}, links: [] }
export const organisationKey = 'notebook-organisation-v1'

// Store identifiers only, never copies of passages, comments or locations.
export function linkedIds(data: Organisation, id: string) {
  return data.links.flatMap(([a, b]) => a === id ? [b] : b === id ? [a] : [])
}
export function toggleLink(data: Organisation, id: string, other: string, add: boolean): Organisation {
  const links = data.links.filter(pair => !(pair.includes(id) && pair.includes(other)))
  if (add && id !== other) links.push([id, other])
  return {...data, links}
}
export function tagsOf(data: Organisation, id: string) {
  return Object.hasOwn(data.tags, id) ? data.tags[id] : []
}
export function setTags(data: Organisation, id: string, value: string): Organisation {
  const list = [...new Set(value.split(',').map(tag => tag.trim()).filter(Boolean))]
  const tags = {...data.tags, [id]: list}
  if (!list.length) delete tags[id]
  return {...data, tags}
}
export const allFilters = { book:'', author:'', colour:'', tag:'', after:'', before:'', notes:'' }
export type Filters = typeof allFilters

export function applyFilters(rows: Highlight[], filters: Filters, data: Organisation) {
  const { book, author, colour, tag, after, before, notes } = filters
  // Local calendar boundaries keep the last day inclusive across changes in UTC offset.
  const start = after ? new Date(after + 'T00:00:00').getTime() : -Infinity
  const end = before ? new Date(before + 'T23:59:59.999').getTime() : Infinity
  return rows.filter(h => (!book || h.document.content_hash === book) &&
    (!author || h.book_author === author) && (!colour || h.colour === colour) &&
    (!tag || tagsOf(data, h.id).includes(tag)) &&
    (!notes || !!h.comment?.trim() === (notes === 'yes')) &&
    h.created_at >= start && h.created_at <= end)
}
