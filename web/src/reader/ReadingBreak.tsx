import { useState } from 'react'
import type { Epub } from '../books/epub'
import type { ReadingSession, Replica } from '../data'
import type { Locator } from './anchors'

export function estimateMinutes(rows: ReadingSession[], units: number) {
  if (units < 50) return
  const speeds = rows.filter(r => r.seconds >= 30 && r.words && r.words > 0)
    .sort((a,b) => a.startedAt - b.startedAt).map(r => r.words! * 60 / r.seconds)
  if (speeds.length < 15) return
  const training = speeds.slice(0, -10).sort((a,b) => a - b)
  const low = training[Math.floor(training.length * .1)]
  const high = training[Math.ceil(training.length * .9) - 1]
  if (speeds.slice(-10).filter(speed => speed >= low && speed <= high).length < 8) return
  return [Math.max(1, Math.floor(units / high)), Math.ceil(units / low)]
}

export function ReadingBreak({epub, replica, locator, bookId, t}: {
  epub: Epub; replica: Replica; locator: Locator | undefined; bookId: string; t: (label: string) => string
}) {
  const [minutes, setMinutes] = useState(10)
  const [results, setResults] = useState<string[]>()
  async function check() {
    const start = epub.spine.findIndex(item => item.href === locator?.href.split('#')[0])
    if (start < 0) return setResults([t('Chapter unavailable')])
    const [recording, history] = await replica.readingStatistics()
    const rows = recording.enabled ? history.filter(row => row.bookId === bookId) : []
    const suggestions: string[] = []
    let total = 0, measurable = true
    for (let i = start; i < Math.min(start + 3, epub.spine.length); i++) {
      const item = epub.spine[i]
      const doc = new DOMParser().parseFromString(epub.text(item.href), 'application/xhtml+xml')
      doc.querySelectorAll('script,style,[hidden]').forEach(node => node.remove())
      const text = doc.querySelector('body')?.textContent ?? ''
      const eastAsian = /[\p{Script=Han}\p{Script=Hiragana}\p{Script=Katakana}]/gu
      const units = (text.match(eastAsian)?.length ?? 0) +
        (text.replace(eastAsian, ' ').match(/[\p{L}\p{N}]+/gu)?.length ?? 0)
      const fraction = i === start ? locator?.locations?.progression : 0
      if (fraction == null || fraction < 0 || fraction > 1 || units < 50) measurable = false
      total += units * (1 - (fraction ?? 0))
      const range = measurable ? estimateMinutes(rows, total) : undefined
      if (range && range[0] > minutes && suggestions.length) break
      suggestions.push(t('End of chapter') + ' ' + (i + 1) + (range ? ' · ' + range.join('–') + ' min' : ''))
      if (range && range[1] >= minutes) break
    }
    setResults(suggestions)
  }
  return <details>
    <summary>{t('Stopping places')}</summary>
    <label>{t('Reading window (minutes)')}<input type="number" min={1} max={240} value={minutes}
      onChange={event => {setMinutes(Number(event.target.value)); setResults(undefined)}} /></label>
    <button disabled={minutes < 1 || minutes > 240} onClick={() => void check().catch(() => setResults([t('Chapter unavailable')]))}>
      {t('Estimate locally')}
    </button>
    {results && <ul>{results.map(line => <li key={line}>{line}</li>)}</ul>}
  </details>
}
