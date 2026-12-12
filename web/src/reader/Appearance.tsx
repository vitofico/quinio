import { useEffect, useState } from 'react'
import { pageLayouts, paletteNames, shownValue, type ReaderPreferences } from './preferences'
import { readerStrings } from './strings'

interface Props {
  lang: string
  doc?: Document
  preferences: ReaderPreferences
  edition: boolean
  change: (patch: Partial<ReaderPreferences>) => void
  setEdition: (enabled: boolean) => void
  zoom: number
  setZoom: (zoom: number) => void
}

export function Appearance({lang, doc, preferences, edition, change, setEdition, zoom, setZoom}: Props) {
  const t = readerStrings(lang)
  const fixed = doc?.documentElement.hasAttribute('data-quire-fixed')
  const [cap, setCap] = useState(64)
  useEffect(() => {
    const win = doc?.defaultView
    if (!win) return
    const resize = () => setCap(Math.min(64, Math.floor(win.innerWidth * 0.08)))
    resize()
    win.addEventListener('resize', resize)
    return () => win.removeEventListener('resize', resize)
  }, [doc])
  function slider(key: 'size' | 'spacing' | 'margin', label: string, min: number, max: number, step: number) {
    const value = Math.min(max, preferences[key])
    const shown = shownValue(key, value, lang)
    return <div>
      <label>{t(label)}
        <input type="range" min={min} max={max} step={step} value={value}
          aria-valuetext={shown} onChange={event => change({[key]: +event.target.value})} />
      </label>
      <output>{shown}</output>
    </div>
  }
  function paragraph(key: 'paragraphSpacing' | 'paragraphIndent', label: string) {
    return <label>{t(label)}
      <select value={preferences[key] ?? ''} onChange={event => change({[key]: event.target.value === '' ? undefined : Number(event.target.value)})}>
        <option value="">{t('Publisher default')}</option>
        {[0, 0.25, 0.5, 1, 1.5, 2, 3].map(value => <option key={value} value={value}>{value.toLocaleString(lang || 'en')} em</option>)}
      </select>
    </label>
  }
  return <div className="qr-fields">
    {fixed ? <>
      <p>{t('Fixed page. Use zoom to inspect details without changing text settings.')}</p>
      <label>{t('Zoom')} <select value={zoom} onChange={event => setZoom(+event.target.value)}>
        <option value={1}>{t('Fit page')}</option><option value={2}>2×</option><option value={4}>4×</option>
      </select></label>
    </> : <label>{t('Page layout')} <select value={preferences.layout}
      onChange={event => change({layout: event.target.value as ReaderPreferences['layout']})}>
      {Object.entries(pageLayouts).map(([value, label]) => <option key={value} value={value}>{t(label)}</option>)}
    </select></label>}
    <label>{t('Palette')} <select value={preferences.palette} onChange={event => change({palette: event.target.value as ReaderPreferences['palette']})}>
      <option value="auto">{t('Follow app theme')}</option>
      {Object.entries(paletteNames).map(([item, label]) => <option key={item} value={item}>{t(label)}</option>)}
    </select></label>
    {!fixed && <>
      <label className="qr-check"><input type="checkbox" checked={edition} onChange={event => setEdition(event.target.checked)} />
        {t('Typography for this edition only')}</label>
      {edition && <button type="button" onClick={() => setEdition(false)}>{t('Restore library defaults')}</button>}
      <label>{t('Font')} <select value={preferences.font} onChange={event => change({font: event.target.value as ReaderPreferences['font']})}>
        <option value="serif">{t('Serif')}</option><option value="sans">{t('Sans serif')}</option><option value="mono">{t('Monospace')}</option><option value="publisher">{t('Publisher font')}</option>
      </select></label>
      {slider('size', 'Text size', 14, 36, 1)}
      {slider('spacing', 'Line spacing', 1.2, 2.4, 0.05)}
      {slider('margin', 'Margins', Math.min(12, cap), cap, 1)}
      {cap < 64 && <div>
        <label>{t('Preferred margin')} <select value={preferences.margin} onChange={event => change({margin: +event.target.value})}>
          {Array.from({length: 53}, (_, i) => <option key={i} value={12 + i}>{shownValue('margin', 12 + i, lang)}</option>)}
        </select></label>
        <p>{t('Side margins are limited here to')} {shownValue('margin', cap, lang)}</p>
      </div>}
      <details>
        <summary>{t('Paragraphs')}</summary>
        {paragraph('paragraphSpacing', 'Paragraph spacing')}
        {paragraph('paragraphIndent', 'First line indent')}
        <button type="button" onClick={() => change({paragraphSpacing: undefined, paragraphIndent: undefined})}>{t('Publisher default')}</button>
      </details>
    </>}
  </div>
}
