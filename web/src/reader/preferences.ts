import { themeFamilies } from '../settings/theme'

export type Palette = 'paper' | 'midnight-light' | 'ink' | 'midnight'

export const paletteNames: Record<Palette, string> = {
  paper: 'Paper', 'midnight-light': 'Daybreak', ink: 'Ink', midnight: 'Midnight',
}
export type Font = 'serif' | 'sans' | 'mono' | 'publisher'

export interface ReaderPreferences {
  palette: Palette | 'auto'
  paragraphSpacing?: number
  paragraphIndent?: number
  font: Font
  size: number
  spacing: number
  margin: number
  layout: keyof typeof pageLayouts
}

export const pageLayouts = {auto: 'Automatic', single: 'Single page', scroll: 'Scroll chapter'} as const
export const defaults: ReaderPreferences = {palette: 'auto', font: 'serif', size: 19, spacing: 1.65, margin: 32, layout: 'auto'}
export const palettes: Record<Palette, {background: string; text: string; link: string}> = {
  paper: {background: '#f9f5ea', text: '#302820', link: '#72502a'},
  'midnight-light': {background: '#f0f4fa', text: '#19283b', link: '#355b91'},
  ink: {background: '#242420', text: '#e6dfd1', link: '#d8b98b'},
  midnight: {background: '#161c2b', text: '#dce6f5', link: '#a1c7e8'},
}
export const fonts: Record<Font, string> = {
  serif: '"Quinio Literata", Georgia, serif',
  sans: 'system-ui, sans-serif',
  mono: 'ui-monospace, monospace',
  publisher: 'Georgia, serif',
}

/** Until a reader picks a palette, the page follows the app's light or dark theme. */
export function shellPalette(): Palette {
  const theme = document.documentElement.dataset.theme
  return Object.values(themeFamilies).some(family => family.dark === theme) ? 'ink' : 'paper'
}

export function pagePalette(prefs: ReaderPreferences) {
  return palettes[prefs.palette === 'auto' ? shellPalette() : prefs.palette]
}

export type EditionType = Partial<Omit<ReaderPreferences, 'palette' | 'layout'>>

export function editionType(value: EditionType | null | undefined): EditionType | null {
  if (!value || typeof value !== 'object') return null
  const {palette: _palette, layout: _layout, ...clean} = sanitizePreferences(value)
  return Object.fromEntries(Object.entries(clean).filter(([key]) => Object.hasOwn(value, key)))
}

export function shownValue(key: 'size' | 'spacing' | 'margin', value: number, lang: string) {
  return key === 'spacing'
    ? value.toLocaleString(lang || 'en', { minimumFractionDigits: 2, maximumFractionDigits: 2 })
    : value.toLocaleString(lang || 'en') + ' px'
}

type StoredReaderPreferences = Omit<Partial<ReaderPreferences>, 'palette'> & {palette?: string}

export function sanitizePreferences(value: StoredReaderPreferences | undefined): ReaderPreferences {
  const palette = value?.palette === 'sage' ? 'midnight-light' : value?.palette
  return {
    palette: palette && Object.hasOwn(palettes, palette) ? palette as Palette : 'auto',
    font: value?.font && Object.hasOwn(fonts, value.font) ? value.font : defaults.font,
    size: bounded(value?.size, 14, 36, defaults.size),
    spacing: bounded(value?.spacing, 1.2, 2.4, defaults.spacing),
    margin: bounded(value?.margin, 12, 64, defaults.margin),
    layout: value?.layout === 'single' || value?.layout === 'scroll' ? value.layout : defaults.layout,
    paragraphSpacing: typeof value?.paragraphSpacing === 'number' ? bounded(value.paragraphSpacing, 0, 3, 0) : undefined,
    paragraphIndent: typeof value?.paragraphIndent === 'number' ? bounded(value.paragraphIndent, 0, 3, 0) : undefined,
  }
}

function bounded(value: unknown, min: number, max: number, fallback: number) {
  return typeof value === 'number' && Number.isFinite(value) && value >= min && value <= max ? value : fallback
}

export interface PauseBookmark { locator: string; passage: string; note: string }

export function chapterStyles(prefs: ReaderPreferences) {
  const palette = pagePalette(prefs)
  const prose = ':root:not([data-quire-fixed])'
  const paragraphs = prose + ' p:not(pre *, code *, li *, table *, blockquote *, .verse, .poem, .poetry, .verse *, .poem *, .poetry *, [role="doc-poem"] *, :has(br, code))'
  return `
    html { background: ${palette.background}; color: ${palette.text}; overflow-wrap: break-word; overflow-anchor: none; }
    /* Pages flow sideways. The reader advances by one window, including in spreads. */
    ${prose} { font-family: ${fonts.publisher}; }
    ${prose}[data-quire-scroll] { overflow-y: auto; overflow-x: hidden; padding-block: min(${prefs.margin}px, 5vh); }
    ${prose}:not([data-quire-scroll]) { --qr-column: calc(100vh - 2 * min(${prefs.margin}px, 5vh));
      height: 100vh; box-sizing: border-box; overflow: hidden; padding: min(${prefs.margin}px, 5vh) 0;
      column-count: 1; column-gap: 0; column-fill: auto; direction: ltr; }
    ${prefs.layout === 'auto' ? `
      /* Keep at least 28 em of prose per column when larger type or margins are chosen. */
      @media (min-width: max(75rem, ${2 * (28 * prefs.size + 2 * prefs.margin)}px)) {
        ${prose}:not([data-quire-scroll]) { column-count: 2; }
        :root:not([data-quire-fixed]):has(body:dir(rtl)) { direction: rtl; }
        /* An empty, unfragmentable page lets an odd last spread align,
           including in engines that ignore forced column breaks. */
        :root:not([data-quire-fixed]) body::after {
          content: ''; display: block; block-size: var(--qr-column); overflow: hidden;
        }
      }` : ''}
    ${prose} body { font-size: ${prefs.size}px; line-height: ${prefs.spacing}; max-width: 42rem;
      padding: 0 min(${prefs.margin}px, 8vw); margin: 0 auto; box-sizing: content-box; }
    ${prefs.font !== 'publisher' ? `${prose} body, ${prose} body :where(p, span, div, h1, h2, h3, h4, h5, h6, blockquote, li, table, td, em, strong, a) { font-family: ${fonts[prefs.font]} !important; }` : ''}
    ${prefs.paragraphSpacing !== undefined ? `${paragraphs} { margin-block: ${prefs.paragraphSpacing}em !important; }` : ''}
    ${prefs.paragraphIndent !== undefined ? `${paragraphs} { text-indent: ${prefs.paragraphIndent}em !important; }` : ''}
    ${prose} :is(img, svg, audio, video) { max-width: 100%; max-height: var(--qr-column, calc(100vh - 3rem)); break-inside: avoid; }
    ${prose} img { object-fit: contain; }
    pre { overflow: auto; }
    a { color: ${palette.link}; }
    :focus-visible { outline: 2px solid currentColor; outline-offset: 3px; }
    table { max-width: 100%; }
    ::highlight(quire-yellow) { background: #f2d168; }
    ::highlight(quire-green) { background: #88c796; }
    ::highlight(quire-pink) { background: #e99cb5; }
    ::highlight(quire-active) { background: #efa657; text-decoration: underline; }
    ::highlight(quire-yellow), ::highlight(quire-green), ::highlight(quire-pink), ::highlight(quire-active) { color: #1d1a14; }
  `
}
