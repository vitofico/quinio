import { openEpub } from './books/epub'
import { useEffect, useRef, useState } from 'react'
import type { ReadingSession, Replica } from './data'
import { bookDetailLabels } from './bookDetailLabels'

export function measuredPace(sessions: ReadingSession[]) {
  let words = 0,
    seconds = 0
  for (const row of sessions) {
    if (!row.words || !(row.words > 0) || !(row.seconds >= 30) || row.words * 60 > 1500 * row.seconds)
      continue
    words += row.words
    seconds += row.seconds
  }
  return seconds >= 300 && words >= 500 ? Math.round((words * 60) / seconds) : undefined
}

/** Count on request only. Navigating away releases the parsed EPUB after the current chapter. */
async function countWords(storage: Replica, key: string, signal: AbortSignal) {
  const blob = await storage.getEpub(key)
  if (!blob || signal.aborted) return
  const [{ chapterSearchText }, { units }] = await Promise.all([
    import('./reader/publication'),
    import('./reader/ReadingTools'),
  ])
  if (signal.aborted) return
  const epub = await openEpub(blob)
  let words = 0
  for (const chapter of epub.spine) {
    if (signal.aborted) return
    if (chapter.linear === false) continue
    words += units(chapterSearchText(epub, chapter.href))
    await new Promise((resolve) => setTimeout(resolve, 0))
  }
  if (words > 0 && !signal.aborted) {
    await storage.setWordCount(key, words)
    return words
  }
}

export function BookDuration({
  storage,
  bookKey,
  sessions,
  lang,
  words,
}: {
  words?: number
  storage: Replica
  bookKey: string
  sessions: ReadingSession[]
  lang: string
}) {
  const label = bookDetailLabels(lang)
  const pace = measuredPace(sessions)
  const [value, setValue] = useState<number | 'busy' | 'failed'>()
  const controller = useRef<AbortController | null>(null)
  useEffect(() => () => controller.current?.abort(), [])
  const count = words ?? (typeof value === 'number' ? value : undefined)
  async function check() {
    const run = new AbortController()
    controller.current = run
    setValue('busy')
    const result = await countWords(storage, bookKey, run.signal).catch(() => undefined)
    if (!run.signal.aborted) setValue(result ?? 'failed')
  }
  return (
    <div className="book-duration" aria-live="polite">
      {count ? (
        <span>
          {label('words').replace('{n}', count.toLocaleString(lang))}
          {pace &&
            count >= 50 &&
            ' · ' +
              label('total').replace(
                '{time}',
                new Intl.NumberFormat(lang, { style: 'unit', unit: 'minute' }).format(
                  Math.ceil(count / pace),
                ),
              )}
        </span>
      ) : (
        <button className="link" disabled={value === 'busy'} onClick={() => void check()}>
          {label(value === 'busy' ? 'estimating' : pace ? 'estimate' : 'count')}
        </button>
      )}
      {value === 'failed' && <p className="hint">{label('noEstimate')}</p>}
    </div>
  )
}
