const HTML = 'http://www.w3.org/1999/xhtml'

export function parseChapter(source: string): Document {
  const cleaned = source.replace(/<!DOCTYPE\s+[^>[\]]*>/gi, '')
  if (/<!DOCTYPE|<!ENTITY/i.test(cleaned)) throw new Error('Unsupported chapter XML declarations')
  const document = new DOMParser().parseFromString(cleaned, 'application/xhtml+xml')
  if (!document.getElementsByTagName('parsererror').length && document.getElementsByTagNameNS(HTML, 'body').length) {
    return document
  }
  // Parse malformed-but-readable HTML in a detached template. Unlike a detached
  // HTML document, inert template content cannot begin subresource requests.
  const fallback = window.document.implementation.createHTMLDocument('')
  const template = fallback.createElement('template')
  template.innerHTML = cleaned
  fallback.body.replaceChildren(template.content)
  return fallback
}
