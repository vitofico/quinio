import { useEffect, useState, type CSSProperties } from 'react'
import type { Replica } from '../data'
import {
  fonts, pageLayouts, paletteNames, pagePalette, sanitizePreferences, shownValue, type Font, type ReaderPreferences,
} from '../reader/preferences'
import { readerStrings } from '../reader/strings'
import { Setting, type Translate } from './Settings'

const fontNames: Record<Font, string> = {
  serif: 'Serif', sans: 'Sans serif', mono: 'Monospace', publisher: 'Publisher font',
}

/**
 * How books open: the same preference the reader's Appearance panel changes,
 * kept in this browser for this library, as Android keeps its reader defaults on the phone.
 */
export function ReadingDefaults({ store, unavailable, lang, t }: {
  store?: Replica
  /** The browser's storage could not open: there is nothing to wait for. */
  unavailable?: boolean
  lang: string
  t: Translate
}) {
  const reader = readerStrings(lang)
  const [prefs, setPrefs] = useState<ReaderPreferences>()
  const [failed, setFailed] = useState('')
  useEffect(() => {
    let live = true
    store?.getPreference<ReaderPreferences>('reader').then(
      (stored) => { if (live) setPrefs(sanitizePreferences(stored)) },
      () => { if (live) setFailed(reader('Could not load reader settings')) },
    )
    return () => { live = false }
  }, [store])
  useEffect(() => {
    if (prefs?.font !== 'serif') return
    const controller = new AbortController()
    let release: (() => void) | undefined
    void import('../reader/fonts').then(module => module.loadReaderFonts(controller.signal)).then(fonts => {
      if (controller.signal.aborted) { fonts.release(); return }
      const style = document.createElement('style')
      style.textContent = fonts.css
      document.head.append(style)
      release = () => { style.remove(); fonts.release() }
    }).catch(() => { /* Keep the same serif fallback as the reader when assets are unavailable. */ })
    return () => { controller.abort(); release?.() }
  }, [prefs?.font])
  if (unavailable && !store) return <p role="alert">{t('Storage is unavailable.')}</p>
  if (failed && !prefs) return <p role="alert">{failed}</p>
  if (!store || !prefs) return <p className="hint" aria-busy="true">{t('Loading…')}</p>

  function change(patch: Partial<ReaderPreferences>) {
    const previous = prefs!
    const next = { ...previous, ...patch }
    setPrefs(next)
    setFailed('')
    store!.setPreference('reader', next).catch(() => {
      setPrefs(previous)
      setFailed(reader('Could not save reading preferences'))
    })
  }
  const range = (key: 'size' | 'spacing' | 'margin', label: string, min: number, max: number, step: number, shown: string) => (
    <Setting label={reader(label)}>
      {({ id, describedBy }) => (
        <span className="range">
          <input
            id={id} type="range" min={min} max={max} step={step} value={prefs[key]}
            aria-describedby={describedBy} aria-valuetext={shown}
            onChange={(event) => change({ [key]: +event.target.value })}
          />
          <output htmlFor={id}>{shown}</output>
        </span>
      )}
    </Setting>
  )
  const palette = pagePalette(prefs)
  return (
    <>
      <p className="hint">{t('How books open in this browser. You can also change these while reading, under Appearance.')}</p>
      <div
        className="reading-sample"
        aria-hidden="true"
        style={{
          background: palette.background, color: palette.text,
          font: `${prefs.size}px/${prefs.spacing} ${fonts[prefs.font]}`,
          paddingInline: `min(${prefs.margin}px, 8%)`,
        } as CSSProperties}
      >
        {t('A page of your book looks like this, with the font, size and spacing you choose.')}
      </div>
      <Setting label={reader('Page layout')} description={reader('Automatic layout shows two pages when there is room.')}>
        {({ id, describedBy }) => (
          <select id={id} aria-describedby={describedBy} value={prefs.layout}
            onChange={(event) => change({ layout: event.target.value as ReaderPreferences['layout'] })}>
            {Object.entries(pageLayouts).map(([value, label]) => <option key={value} value={value}>{reader(label)}</option>)}
          </select>
        )}
      </Setting>
      <Setting label={reader('Palette')}>
        {({ id, describedBy }) => (
          <select id={id} aria-describedby={describedBy} value={prefs.palette}
            onChange={(event) => change({ palette: event.target.value as ReaderPreferences['palette'] })}>
            <option value="auto">{reader('Follow app theme')}</option>
            {Object.entries(paletteNames).map(([name, label]) => (
              <option key={name} value={name}>{reader(label)}</option>
            ))}
          </select>
        )}
      </Setting>
      <Setting label={reader('Font')}>
        {({ id, describedBy }) => (
          <select id={id} aria-describedby={describedBy} value={prefs.font}
            onChange={(event) => change({ font: event.target.value as Font })}>
            {(Object.keys(fontNames) as Font[]).map((name) => (
              <option key={name} value={name}>{reader(fontNames[name])}</option>
            ))}
          </select>
        )}
      </Setting>
      {prefs.font === 'publisher' && <p className="hint">{reader('Publisher fonts vary by book.')}</p>}
      {range('size', 'Text size', 14, 36, 1, shownValue('size', prefs.size, lang))}
      {range('spacing', 'Line spacing', 1.2, 2.4, 0.05, shownValue('spacing', prefs.spacing, lang))}
      {range('margin', 'Margins', 12, 64, 1, shownValue('margin', prefs.margin, lang))}
      {failed && <p role="alert">{failed}</p>}
    </>
  )
}
