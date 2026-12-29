import { useEffect, useState } from 'react'
import { clickTurn } from './clickTurn'
import type { Epub } from '../books/epub'
import type { SearchBoundary } from './bookSearch'
import { sanitizePreferences, type ReaderPreferences } from './preferences'
import { chapterSearchText } from './publication'

export const footers = ['Percentage', 'Chapter', 'Page in chapter', 'Time remaining', 'None'] as const
export const zones = ['Standard', 'Left-handed', 'Right-handed', 'Disabled'] as const
export interface ReadingTools {
  autoHide: boolean
  awake: boolean
  footer: typeof footers[number]
  taps: typeof zones[number]
  pace: number
  saved: {name: string; settings: ReaderPreferences}[]
}
export function readTools(value?: Partial<ReadingTools>): ReadingTools {
  return {
    autoHide: value?.autoHide === true,
    awake: value?.awake === true,
    footer: footers.find(x => x === value?.footer) ?? 'Percentage',
    taps: zones.find(x => x === value?.taps) ?? 'Standard',
    pace: Number.isInteger(value?.pace) && value!.pace! >= 50 && value!.pace! <= 600 ? value!.pace! : 220,
    saved: Array.isArray(value?.saved) ? value.saved.filter(row => typeof row?.name === 'string' && row.name.trim())
      .slice(0, 12).map(row => ({name: row.name.slice(0, 40), settings: sanitizePreferences(row.settings)})) : [],
  }
}

export function pageTap(x: number, width: number, mode: ReadingTools['taps'], rtl: boolean) {
  if (width <= 0 || mode === 'Disabled') return 0
  if (mode === 'Left-handed') return x < width * .44 ? 1 : x > width * .8 ? -1 : 0
  if (mode === 'Right-handed') return x > width * .56 ? 1 : x < width * .2 ? -1 : 0
  return clickTurn(x, width) * (rtl ? -1 : 1)
}

export function units(text: string) {
  const eastAsian = /[\p{Script=Han}\p{Script=Hiragana}\p{Script=Katakana}]/gu
  return (text.match(eastAsian)?.length ?? 0) + (text.replace(eastAsian, ' ').match(/[\p{L}\p{N}]+/gu)?.length ?? 0)
}

// Yield between chapters and retain only counts. Do not parse the entire book just to open it.
export function useChapterLengths(epub: Epub, enabled: boolean) {
  const [book, setBook] = useState<{epub: Epub; lengths: number[]}>()
  useEffect(() => {
    if (!enabled || book?.epub === epub) return
    const lengths: number[] = []
    function next() {
      const item = epub.spine[lengths.length]
      if (!item) { setBook({epub, lengths}); return }
      try { lengths.push(units(chapterSearchText(epub, item.href))) }
      catch { lengths.push(-1) }
      timer = window.setTimeout(next, 8)
    }
    let timer = window.setTimeout(next, 8)
    return () => clearTimeout(timer)
  }, [enabled, epub, book])
  return book?.epub === epub ? book.lengths : undefined
}

export function readingTime(lengths: number[] | undefined, index: number, fraction: number, pace: number, isLinear?: (i: number) => boolean) {
  if (!lengths || !(lengths[index] > 0)) return undefined
  const rest = lengths.filter((_, i) => i > index && (!isLinear || isLinear(i)))
  const chapter = lengths[index] * (1 - Math.min(1, Math.max(0, fraction)))
  const total = rest.some(n => n < 0) ? undefined : Math.ceil((chapter + rest.reduce((sum, n) => sum + n, 0)) / pace)
  return {chapter: Math.ceil(chapter / pace), total}
}

type Translate = (key: string) => string
export function PastTerms({epub, boundary, t, choose}: {
  epub: Epub; boundary: SearchBoundary; t: Translate; choose: (word: string) => void
}) {
  const [terms, setTerms] = useState<string[]>()
  useEffect(() => {
    setTerms(undefined)
    const counts = new Map<string, number>()
    let index = 0
    function next() {
      let text = ''
      try {
        text = index === boundary.index ? boundary.prefix : chapterSearchText(epub, epub.spine[index].href)
      } catch { /* Skip unreadable chapters. */ }
      // A heuristic list of recurring capitalized words, not inferred identities.
      for (const [word] of text.matchAll(/(?<!\p{L})\p{Lu}[\p{Ll}\p{M}]{3,30}(?!\p{L})/gu)) {
        if (counts.size < 20000 || counts.has(word)) counts.set(word, (counts.get(word) ?? 0) + 1)
      }
      if (++index <= boundary.index) timer = window.setTimeout(next, 8)
      else setTerms([...counts].filter(([,n]) => n > 1).sort((a,b) => b[1] - a[1]).slice(0, 30).map(([word]) => word))
    }
    let timer = window.setTimeout(next, 8)
    return () => clearTimeout(timer)
  }, [epub, boundary])
  return <div className="qr-actions">
    {!terms ? t('Searching…') : !terms.length ? t('No matches') :
      terms.map(term => <button key={term} type="button" onClick={() => choose(term)}>{term}</button>)}
  </div>
}

export function SelectionLookup({quote, lang, t, past}: {quote: string; lang: string; t: Translate; past: () => void}) {
  const [source, setSource] = useState('')
  const target = ['en','it','fr','de','es'].find(l => l === lang.split('-')[0]) ?? 'en'
  const text = new URLSearchParams({q: Array.from(quote.trim().slice(0, 600)).slice(0, 300).join('')}).toString().slice(2)
  return <details>
    <summary>{t('Look up selection')}</summary>
    <div className="qr-actions">
      <button type="button" onClick={past}>{t('Past mentions')}</button>
      {['Wiktionary','Google Translate'].map(name =>
        <button key={name} type="button" aria-pressed={name === source} onClick={() => setSource(name)}>{name}</button>)}
    </div>
    {source && <p>{t('Opening this link sends up to 300 characters to')} {source}.{' '}
      <a target="_blank" rel="noopener noreferrer" href={source === 'Wiktionary'
        ? 'https://' + target + '.wiktionary.org/wiki/Special:Search?search=' + text
        : 'https://translate.google.com/?sl=auto&tl=' + target + '&text=' + text + '&op=translate'}>{t('Open external link')} ↗</a>
    </p>}
  </details>
}
