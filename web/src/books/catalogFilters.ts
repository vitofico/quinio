import { openCatalogs } from './openCatalogs'
import type { OpdsFacet } from './opds'

function absoluteUrl(address: string): URL | undefined {
  try { return new URL(address) } catch { return undefined }
}

export function catalogLanguageFilter(home: string, feed: string) {
  const origin = absoluteUrl(home)?.origin
  const catalog = openCatalogs.find(item => item.language_filters?.length && new URL(item.url).origin === origin)
  if (!catalog?.search || !catalog.language_filters) return
  const template = catalog.search
  const languages = catalog.language_filters
  const feedUrl = absoluteUrl(feed)
  const query = feedUrl?.origin === origin ? feedUrl?.searchParams.get('query')?.trim() ?? '' : ''
  const firstTerm = query.split(' ', 1)[0]
  const code = firstTerm.startsWith('l.') && languages.includes(firstTerm.slice(2)) ? firstTerm.slice(2) : ''
  const terms = code ? query.slice(firstTerm.length).trimStart() : query
  function destination(language: string, search = terms) {
    const expression = [language && 'l.' + language, search.trim()].filter(Boolean).join(' ')
    return expression ? template.replace('{searchTerms}', encodeURIComponent(expression)) : home
  }
  return {
    code,
    terms,
    destination,
    options(locale: string, allLanguages: string): OpdsFacet[] {
      const names = new Intl.DisplayNames(locale, { type: 'language' })
      const options = languages.map(language => ({
        title: names.of(language) ?? language,
        href: destination(language),
        active: language === code,
        group: null,
      })).sort((a, b) => a.title.localeCompare(b.title, locale))
      return [{ title: allLanguages, href: destination(''), active: !code, group: null }, ...options]
    },
  }
}
