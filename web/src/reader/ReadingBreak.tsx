import { useState } from 'react'
import type { Epub } from '../books/epub'
import type { ReadingSession, Replica } from '../data'
import { navigation } from './navigation'
import { chapterSearchText } from './publication'
import { units } from './ReadingTools'
import type { Locator } from './anchors'
import { formatDuration } from '../duration'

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

export function ReadingBreak({epub, replica, locator, bookId, lang, t}: {
  epub: Epub; replica: Replica; locator: Locator | undefined; bookId: string; lang: string; t: (label: string) => string
}) {
  const [minutes, setMinutes] = useState(10)
  const [results, setResults] = useState<string[]>()
  async function check() {
    const spine = navigation(epub)
    const start = locator ? spine.resource(locator.href) : -1
    if (start < 0) return setResults([t('Chapter unavailable')])
    const [recording, history] = await replica.readingStatistics()
    const rows = recording.enabled ? history.filter(row => row.bookId === bookId) : []
    const suggestions: string[] = []
    let total = 0, measurable = true
    for (let i = start; i >= 0 && suggestions.length < 3; i = spine.adjacent(i, 1)) {
      const item = epub.spine[i]
      let count = 0
      try {
        count = units(chapterSearchText(epub, item.href))
      } catch { measurable = false }
      const fraction = i === start ? locator?.locations?.progression : 0
      if (fraction == null || fraction < 0 || fraction > 1 || count < 50) measurable = false
      total += count * (1 - (fraction ?? 0))
      const range = measurable ? estimateMinutes(rows, total) : undefined
      if (range && range[0] > minutes && suggestions.length) break
      const title = spine.sections.get(i)?.[0]?.title
      suggestions.push((title ? t('End of section') + ' · ' + title : t('End of chapter') + ' ' + (i + 1)) + (range ? ' · ' + [...new Set(range.map(value => formatDuration(value * 60, lang)))].join(' – ') : ''))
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
    {results && <ul>{results.map((line, i) => <li key={i}>{line}</li>)}</ul>}
  </details>
}
