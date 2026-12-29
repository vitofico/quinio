import type { Highlight } from './data'
import { collator, fold } from './locales'

export function notebookEntries(passages: Highlight[], privateNotes = true, locations = true) {
  return passages.filter(item => item.deleted_at == null).slice().sort((a, b) =>
    a.document.content_hash.localeCompare(b.document.content_hash) || a.created_at - b.created_at || a.id.localeCompare(b.id),
  ).map(item => ({
    id: item.id, title: item.book_title, author: item.book_author ?? '',
    edition: item.document.content_hash, text: item.text,
    ...(privateNotes ? {comment: item.comment ?? null} : {}),
    ...(locations ? {locator: item.locator} : {}),
    created_at: item.created_at, colour: item.colour,
  }))
}
export function notebook(passages: Highlight[], format: 'json' | 'md' | 'jsonld', privateNotes = true, locations = true) {
  const entries = notebookEntries(passages, privateNotes, locations)
  if (format === 'jsonld') return JSON.stringify(entries.map(entry => {
    let locator
    try { locator = entry.locator && JSON.parse(entry.locator) } catch { /* Quote still identifies the passage. */ }
    const href = typeof locator?.href === 'string' ? '#' + encodeURIComponent(locator.href) : ''
    const context = locator?.text
    return {
      '@context': 'http://www.w3.org/ns/anno.jsonld', type: 'Annotation',
      id: 'urn:uuid:' + entry.id, motivation: 'highlighting',
      target: {
        source: 'urn:quinio:edition:' + entry.edition + href,
        selector: {type: 'TextQuoteSelector', exact: entry.text,
          ...(typeof context?.before === 'string' ? {prefix: [...context.before].slice(-64).join('')} : {}),
          ...(typeof context?.after === 'string' ? {suffix: [...context.after].slice(0, 64).join('')} : {})},
      },
      ...(entry.comment ? {body: {type: 'TextualBody', value: entry.comment, purpose: 'commenting'}} : {}),
    }
  }), null, 2)
  if (format === 'json') return JSON.stringify({format: 'quinio-notebook', version: 1, passages: entries}, null, 2)
  // Read by people: each book once, in title order, with its passages below.
  const books = new Map<string, typeof entries>()
  for (const entry of entries) books.set(entry.edition, [...books.get(entry.edition) ?? [], entry])
  const { compare } = collator()
  return '# Quinio\n\n' + [...books.values()]
    .sort(([a], [b]) => compare(a.title, b.title) || compare(a.author, b.author) || a.edition.localeCompare(b.edition))
    .map(passages => {
      const [{title, author, edition}] = passages
      return `## ${title.replace(/[\r\n]/g, ' ')}${author ? ' — ' + author.replace(/[\r\n]/g, ' ') : ''}\n\nEdition: ${edition}\n\n` +
        passages.map(item => item.text.split('\n').map(line => '> ' + line).join('\n') + '\n' +
          (item.comment ? '\n' + item.comment + '\n' : '') +
          (item.locator ? '\nLocator: ' + JSON.stringify(item.locator) + '\n' : '')).join('\n')
    }).join('\n---\n\n')
}

/** Cached only for an immutable passage object; edits and deletions naturally invalidate it. */
export function passageSearch() {
  let last = '', tokens: string[] = []
  const fields = new WeakMap<Highlight, string[]>()
  return (item: Highlight, query: string) => {
    if (item.deleted_at != null) return false
    let field = fields.get(item)
    if (field === undefined) {
      field = [item.text, item.comment, item.book_title, item.book_author].map(value => fold(value ?? ''))
      fields.set(item, field)
    }
    if (query !== last) {
      last = query
      tokens = Array.from(fold(query).matchAll(/"([^"]+)"|(\S+)/gu), m => m[1] ?? m[2])
    }
    return tokens.every(token => field.some(value => value.includes(token)))
  }
}
