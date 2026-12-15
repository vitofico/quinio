import { useState } from 'react'
import { queueLabels } from './queueLabels'

const countries = ['IT', 'ES', 'FR', 'DE', 'US', 'GB']
const localStore = { it: 'Unilibro', es: 'Casa del Libro', fr: 'ePagine', de: 'Thalia', en: 'eBooks.com' }

/** Mirror Android StoreSearch. The reading language orders the stores, never the purchase region. */
export function storeLinks(text: string, country: string, language: string) {
  const query = encodeURIComponent(text.replace(/[\s\p{Cc}]+/gu, ' ').trim())
  const region = countries.includes(country) ? country.toLowerCase() : 'us'
  const domain = region === 'gb' ? 'co.uk' : region === 'us' ? 'com' : region
  const locale = region === 'gb' || region === 'us' ? 'en' : region
  const links: Record<string, string> = {
    'Kobo': 'https://www.kobo.com/' + region + '/' + locale + '/search?fcmedia=Book&query=' + query,
    'eBooks.com': 'https://www.ebooks.com/en-' + region + '/searchapp/searchresults.net?term=' + query,
    'Unilibro': 'https://www.unilibro.it/ebooks',
    'Casa del Libro': 'https://www.casadellibro.com/?query=' + query,
    'ePagine': 'https://www.epagine.fr/listeliv.php?base=ebook&mots_recherche=' + query,
    'Thalia': 'https://www.thalia.de/suche?sq=' + query,
    'Amazon Kindle': 'https://www.amazon.' + domain + '/s?i=digital-text&k=' + query,
  }
  const first = Object.hasOwn(localStore, language) ? localStore[language as keyof typeof localStore] : localStore.en
  return [...new Set([first, 'Kobo', 'Amazon Kindle', ...Object.keys(links)])].map(name => ({ name, url: links[name] }))
}

export function QueueStores({ lang, initial, bookLanguage }: { lang: string; initial: string; bookLanguage?: string | null }) {
  const label = queueLabels(lang)
  const [query, setQuery] = useState(initial)
  const [country, setCountry] = useState(() => {
    const region = new Intl.Locale(navigator.language).region
    return region && countries.includes(region) ? region : 'US'
  })
  const [language, setLanguage] = useState(() => {
    const code = bookLanguage?.toLowerCase().split(/[-_]/)[0]
    return code && Object.hasOwn(localStore, code) ? code : lang
  })
  const [open, setOpen] = useState(false)
  const regions = open && new Intl.DisplayNames(lang, { type: 'region' })
  const languages = open && new Intl.DisplayNames(lang, { type: 'language' })
  return <details className="queue-stores" onToggle={event => setOpen(event.currentTarget.open)}>
    <summary>{label('stores')}</summary>
    {regions && languages && <>
      <label>{label('stores')}
        <input type="search" value={query} onChange={event => setQuery(event.target.value)} />
      </label>
      <div className="actions">
        <label>{label('language')}
          <select value={language} onChange={event => setLanguage(event.target.value)}>
            {Object.keys(localStore).map(code => <option key={code} value={code}>{languages.of(code)}</option>)}
          </select>
        </label>
        <label>{label('country')}
          <select value={country} onChange={event => setCountry(event.target.value)}>
            {countries.map(code => <option key={code} value={code}>{regions.of(code)}</option>)}
          </select>
        </label>
      </div>
      <p className="hint">{label('guide')} {label('privacy')}</p>
      {query.trim() && <ul className="store-links">
        {storeLinks(query, country, language).map(({name, url}) => <li key={name}>
          <a href={url} target="_blank" rel="noopener noreferrer">{name} <span aria-hidden="true">↗</span></a>
          {name === 'Unilibro' && <small> · {label('manual')}</small>}
        </li>)}
      </ul>}
    </>}
  </details>
}
