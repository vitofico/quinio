import { useEffect, useState } from 'react'
import { footers, zones, type ReadingTools } from './ReadingTools'
import { fonts, pagePalette, defaults, pageLayouts, paletteNames, shownValue, type ReaderPreferences } from './preferences'
import { readerStrings } from './strings'
import { canStayAwake } from './stayAwake'

interface Props {
  tools: ReadingTools
  update: (patch: Partial<ReadingTools>) => void
  apply: (preset: ReaderPreferences) => void
  lang: string
  doc?: Document
  preferences: ReaderPreferences
  edition: boolean
  change: (patch: Partial<ReaderPreferences>) => void
  setEdition: (enabled: boolean) => void
  zoom: number
  setZoom: (zoom: number) => void
}

export function Appearance({tools, update, apply, lang, doc, preferences, edition, change, setEdition, zoom, setZoom}: Props) {
  const t = readerStrings(lang)
  const [name, setName] = useState('')
  const palette = pagePalette(preferences)
  const presets: [string, ReaderPreferences][] = [
    ['Daylight', {...defaults, palette: 'paper'}],
    ['Bedtime', {...defaults, palette: 'midnight', size: 21, spacing: 1.8}],
    ['Study', {...defaults, font: 'sans', margin: 48, paragraphSpacing: 1}],
    ['Large print', {...defaults, size: 28, spacing: 1.8}],
  ]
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
    const value = preferences[key]
    const shown = value == null ? t('Publisher default') : value.toLocaleString(lang || 'en') + ' em'
    return <div><label>{t(label)}
      <input type="range" min={-0.25} max={3} step={0.25} value={value ?? -0.25}
        aria-valuetext={shown} onChange={event => change({[key]: +event.target.value < 0 ? undefined : +event.target.value})} />
    </label><output>{shown}</output></div>
  }
  return <div className="qr-fields">
    {!fixed && <>
      <div className="qr-sample" style={{background: palette.background, color: palette.text, fontFamily: fonts[preferences.font],
        fontSize: preferences.size, lineHeight: preferences.spacing, paddingInline: Math.min(preferences.margin, 30)}}>
        <div style={{textIndent: (preferences.paragraphIndent ?? 0) + 'em'}}>{t('The sun rose above the hills.')}</div>
        <div style={{textIndent: (preferences.paragraphIndent ?? 0) + 'em', marginTop: (preferences.paragraphSpacing ?? 0.5) + 'em'}}>{t('The valley filled with light.')}</div>
      </div>
      <details>
        <summary>{t('Reading presets')}</summary>
        <div className="qr-actions">
          {presets.map(([label, preset]) => <button key={label} type="button" onClick={() => apply(preset)}>{t(label)}</button>)}
        </div>
        {tools.saved.map((row, i) => <div className="qr-actions" key={i}>
          <button type="button" onClick={() => apply(row.settings)}>{row.name}</button>
          <button type="button" aria-label={t('Delete') + ' ' + row.name} onClick={() => update({saved: tools.saved.filter((_, n) => n !== i)})}>×</button>
        </div>)}
        <form onSubmit={event => {
          event.preventDefault()
          update({saved: [...tools.saved, {name: name.trim(), settings: preferences}]})
          setName('')
        }}>
          <label>{t('Preset name')}<input value={name} onChange={e => setName(e.target.value)} maxLength={40} enterKeyHint="done" /></label>
          <button type="submit" disabled={!name.trim() || tools.saved.length >= 12 || tools.saved.some(row => row.name === name.trim())}>{t('Save preset')}</button>
        </form>
      </details>
    </>}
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
        {slider('margin', 'Preferred margin', 12, 64, 1)}
        <p>{t('Side margins are limited here to')} {shownValue('margin', cap, lang)}</p>
      </div>}
      <details>
        <summary>{t('Paragraphs')}</summary>
        {paragraph('paragraphSpacing', 'Paragraph spacing')}
        {paragraph('paragraphIndent', 'First line indent')}
        <button type="button" onClick={() => change({paragraphSpacing: undefined, paragraphIndent: undefined})}>{t('Publisher default')}</button>
      </details>
    </>}
    <details>
      <summary>{t('Reading controls')}</summary>
      <div className="qr-fields">
        <label className="qr-check"><input type="checkbox" checked={tools.autoHide} onChange={e => update({autoHide: e.target.checked})} />{t('Hide controls after 8 seconds')}</label>
        {canStayAwake() && <label className="qr-check"><input type="checkbox" checked={tools.awake} onChange={e => update({awake: e.target.checked})} />{t('Keep screen awake')}</label>}
        <label>{t('Tap zones')}<select value={tools.taps} onChange={e => update({taps: e.target.value as ReadingTools['taps']})}>
          {zones.map(item => <option key={item} value={item}>{t(item)}</option>)}
        </select></label>
        <label>{t('Reading progress')}<select value={tools.footer} onChange={e => update({footer: e.target.value as ReadingTools['footer']})}>
          {footers.map(item => <option key={item} value={item}>{t(item)}</option>)}
        </select></label>
        {tools.footer === 'Time remaining' && <label>{t('Estimated words per minute')} · {tools.pace}
          <input type="range" min="50" max="600" step="10" value={tools.pace} onChange={e => update({pace: +e.target.value})} />
        </label>}
      </div>
    </details>
  </div>
}
