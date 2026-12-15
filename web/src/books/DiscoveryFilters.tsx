import { useEffect, useRef, useState } from 'react'
import type { Replica } from '../data'
import { clearFilters, type DiscoveryFilters } from './catalogDiscovery'
import { discoveryLabels } from './discoveryLabels'

const preference = 'catalog-discovery-filters-v1'

/** Store display filters only, never search terms, catalog addresses, or permission to search. */
export function useDiscoveryFilters(replica?: Replica) {
  const [filters, set] = useState(clearFilters)
  const [failed, setFailed] = useState(false)
  const generation = useRef(0)
  useEffect(() => {
    const current = ++generation.current
    set(clearFilters)
    setFailed(false)
    replica?.getPreference<DiscoveryFilters>(preference).then(value => {
      if (value && current === generation.current &&
        Object.keys(clearFilters).every(k => typeof value[k as keyof DiscoveryFilters] === 'string')) set(value)
    }, () => { if (generation.current === current) setFailed(true) })
    return () => { generation.current++ }
  }, [replica])
  const update = (patch: Partial<DiscoveryFilters>) => {
    const next = {...filters, ...patch}
    const current = ++generation.current
    set(next)
    setFailed(false)
    replica?.setPreference(preference, next).catch(() => { if (generation.current === current) setFailed(true) })
  }
  return {filters, update, failed}
}

export function FilterBar({filters, update, failed, locale, t, languages, hosting}: ReturnType<typeof useDiscoveryFilters> & {
  locale: string; t: (s: string) => string; languages: string[]; hosting?: boolean
}) {
  const label = discoveryLabels(locale)
  const count = Object.values(filters).filter(Boolean).length
  const names = new Intl.DisplayNames(locale, {type: 'language'})
  const languageName = (code: string) => { try { return names.of(code) ?? code } catch { return code } }
  return <div className="find-filter">
    <details>
      <summary>{t('Filters')}{count ? ' · ' + count : ''}</summary>
      <div className="find-facets">
        <label>{t('Language')}
          <select value={filters.language} onChange={event => update({language: event.target.value})}>
            <option value="">{t('All languages')}</option>
            {[...new Set([...languages, filters.language])].filter(Boolean).sort().map(code =>
              <option key={code} value={code}>{languageName(code)}</option>)}
          </select>
        </label>
        <label>{label('subject')}
          <input value={filters.subject} onChange={event => update({subject: event.target.value})} />
        </label>
        <label>{label('period')}
          <select value={filters.period} onChange={event => update({period: event.target.value})}>
            <option value="">{label('all')}</option>
            <option value="early">{label('classic')}</option>
            <option value="modern">1900–1999</option>
            <option value="recent">2000–</option>
          </select>
        </label>
        <label>{label('source')}
          <select value={filters.availability} onChange={event => update({availability: event.target.value})}>
            <option value="">{label('all')}</option>
            <option value="offline">{t('Available offline')}</option>
            {(hosting || filters.availability === 'hosted') && <option value="hosted">{t('Books on your server')}</option>}
            <option value="new">{label('new')}</option>
          </select>
        </label>
      </div>
      <p className="hint">{label('note')}</p>
    </details>
    {!!count && <button className="link" onClick={() => update(clearFilters)}>{label('reset')}</button>}
    {failed && <p role="alert">{label('saveError')}</p>}
  </div>
}
