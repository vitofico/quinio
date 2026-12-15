import { useEffect, useMemo, useState } from 'react'
import type { ReadingSession, Replica, ShelfBook, Progress } from './data'
import type { Lists, Schedule } from './ReadingLists'
import { measuredPace } from './BookDuration'
import { useLocalSessions, remainingMinutes } from './bookActivity'
import { readingStatistics } from './discovery/readingStatistics'
import { tasteLabels } from './discovery/tasteLabels'
import { shelfLabel as l } from './shelfLabels'

type Row = { book: ShelfBook; p?: Progress }
type Save = (change: (old: Lists) => Lists) => Promise<void>
type T = (key: string) => string

export function dateKey(d = new Date()) {
  return [
    d.getFullYear(),
    String(d.getMonth() + 1).padStart(2, '0'),
    String(d.getDate()).padStart(2, '0'),
  ].join('-')
}

export function isDeferred(date?: Schedule) {
  return !!date && date.day > dateKey()
}

export function isPaused(date?: Schedule) {
  return !!date?.paused && isDeferred(date)
}

export function PlanDate({
  bookKey,
  initial,
  save,
  t,
}: {
  bookKey: string
  initial?: Schedule
  save: Save
  t: T
}) {
  const [day, setDay] = useState(initial?.day ?? '')
  const [note, setNote] = useState(initial?.note ?? '')
  const [paused, pause] = useState(initial?.paused ?? false)
  function change(date?: Schedule) {
    return save((old) => {
      if (!old.queue.includes(bookKey)) return old
      const dates = { ...old.dates }
      if (date) dates[bookKey] = date
      else delete dates[bookKey]
      return { ...old, dates }
    })
  }
  return (
    <form
      className="queue-form"
      onSubmit={(e) => {
        e.preventDefault()
        if (day) void change({ day, note, paused })
      }}
    >
      <label>
        {l('Plan')}
        <select value={paused ? 'pause' : 'read'} onChange={(e) => pause(e.target.value === 'pause')}>
          <option value="read">{l('Schedule')}</option>
          <option value="pause">{l('Pause')}</option>
        </select>
      </label>
      <label>
        {l(paused ? 'Pause' : 'Schedule')}
        <input type="date" value={day} required onChange={(e) => setDay(e.target.value)} />
      </label>
      <label>
        {l('Reason')}
        <input type="text" value={note} maxLength={500} onChange={(e) => setNote(e.target.value)} />
      </label>
      <button disabled={!day || (initial?.day === day && initial.note === note && initial.paused === paused)}>
        {l('SavePlan')}
      </button>
      {initial && (
        <button type="button" onClick={() => change()}>
          {l('Unschedule')}
        </button>
      )}
      <small>{t('shelf.saved')}</small>
    </form>
  )
}

export function usePace(replica: Replica, cutoff?: number) {
  const sessions = useLocalSessions(replica, cutoff)
  const estimate = useMemo(() => {
    const index = new Map<string, ReadingSession[]>()
    for (const s of sessions) {
      const book = index.get(s.bookId) ?? []
      book.push(s)
      index.set(s.bookId, book)
    }
    const pace = measuredPace(sessions)
    return (key: string, p?: Progress, words?:number) => remainingMinutes(key, p, index.get(key)) ??
      (pace && words && !p?.percent ? Math.ceil(words / pace) : undefined)
  }, [sessions])
  return { sessions, estimate }
}

export function Picker({
  rows,
  plan,
  read,
  details,
  t,
  estimate,
  suggestions,
}: {
  rows: Row[]
  plan: Lists
  read: (id: string) => void
  details: (id: string) => void
  t: T
  estimate: ReturnType<typeof usePace>['estimate']
  suggestions: readonly string[]
}) {
  const [minutes, setMinutes] = useState(0)
  const [offset, setOffset] = useState(0)
  const queue = new Set(plan.queue)
  const suggested = new Set(suggestions)
  const options = rows
    .flatMap(({ book, p }) => {
      const date = plan.dates?.[book.key]
      if (p?.finished_at || p?.abandoned_at || isDeferred(date)) return []
      const time = estimate(book.key, p, book.wordCount)
      if (minutes && (!time || time > minutes)) return []
      const reason = date
        ? 'Planned'
        : p?.percent
          ? 'Current'
          : queue.has(book.key)
            ? 'InQueue'
            : suggested.has(book.key)
              ? 'Rating'
              : 'InLibrary'
      const score =
        (date ? 16 : 0) +
        (book.hasDownload ? 8 : 0) +
        (p?.percent ? 4 : 0) +
        (queue.has(book.key) ? 2 : 0) +
        (suggested.has(book.key) ? 1 : 0)
      return [{ book, reason, time, score } as const]
    })
    .sort((a, b) => b.score - a.score)
  const item = options[offset % options.length]
  return (
    <div className="queue-picker">
      <label>
        {l('Minutes')}{' '}
        <select
          value={minutes}
          onChange={(e) => {
            setMinutes(+e.target.value)
            setOffset(0)
          }}
        >
          <option value={0}>{l('Any')}</option>
          {[5, 15, 30, 60].map((n) => (
            <option key={n}>{n}</option>
          ))}
        </select>
      </label>
      {item ? (
        <div aria-live="polite">
          <strong>{item.book.title}</strong>
          <p>
            {item.reason === 'Rating'
              ? tasteLabels(document.documentElement.lang)('suggestions')
              : l(item.reason)}{' '}
            · {t(item.book.hasDownload ? 'Downloaded' : 'Needs file')}
            {item.time && ' · ≈ ' + item.time + ' min'}
          </p>
          <div className="actions">
            <button
              className="primary"
              onClick={() => (item.book.hasDownload ? read : details)(item.book.key)}
            >
              {t(item.book.hasDownload ? 'Read' : 'Book details')}
            </button>
            {options.length > 1 && <button onClick={() => setOffset(offset + 1)}>{l('Again')}</button>}
          </div>
        </div>
      ) : (
        <p>{minutes ? l('NoEstimate') : t('No matching books')}</p>
      )}
    </div>
  )
}

export function Calendar({
  rows,
  dates,
  sessions,
  details,
  t,
  lang,
}: {
  rows: Row[]
  dates: Lists['dates']
  sessions?: ReadingSession[]
  details: (key: string) => void
  t: T
  lang: string
}) {
  const [month, change] = useState(dateKey().slice(0, 7))
  const entries = new Map<string, Map<string, Set<string>>>()
  function add(day: string, key: string, label: string) {
    if (!day.startsWith(month + '-')) return
    const books = entries.get(day) ?? new Map<string, Set<string>>()
    const labels = books.get(key) ?? new Set<string>()
    labels.add(label)
    books.set(key, labels)
    entries.set(day, books)
  }
  const names = new Map(rows.map((r) => [r.book.key, r.book.title]))
  for (const [key, d] of Object.entries(dates ?? {}))
    if (names.has(key)) add(d.day, key, l(d.paused ? 'Due' : 'Schedule'))
  for (const { book, p } of rows)
    if (p?.finished_at) add(dateKey(new Date(p.finished_at)), book.key, t('Finished'))
  // Statistics already partitions by the local day recorded during reading.
  const activity = useMemo(() => readingStatistics(sessions ?? []).calendar, [sessions])
  for (const [day, books] of activity) {
    const key = new Date(day * 86_400_000).toISOString().slice(0, 10)
    for (const bookId of books.keys()) if (names.has(bookId)) add(key, bookId, t('Read'))
  }
  return (
    <div className="queue-calendar">
      <label>
        {l('Calendar')} <input type="month" value={month} onChange={(e) => change(e.target.value)} />
      </label>
      {!entries.size && <p>{t('No matching books')}</p>}
      {Array.from(entries)
        .sort(([a], [b]) => a.localeCompare(b))
        .map(([day, books]) => (
          <article key={day}>
            <strong>
              {new Date(day + 'T12:00:00').toLocaleDateString(lang, {
                weekday: 'short',
                day: 'numeric',
                month: 'short',
              })}
            </strong>
            {Array.from(books).map(([key, events]) => (
              <button key={key} className="link" onClick={() => details(key)}>
                {names.get(key)} · {Array.from(events).join(' · ')}
              </button>
            ))}
          </article>
        ))}
    </div>
  )
}

export function OfflineSize({ rows, keys, lang }: { rows: Map<string, Row>; keys: string[]; lang: string }) {
  const [free, setFree] = useState<number>()
  useEffect(() => {
    let live = true
    navigator.storage
      ?.estimate?.()
      .then(({ usage, quota }) => {
        if (live && usage != null && quota != null) setFree(Math.max(0, quota - usage))
      })
      .catch(() => {})
    return () => {
      live = false
    }
  }, [])
  const missing = keys.map((k) => rows.get(k)?.book).filter((book) => !book?.hasDownload)
  const bytes = missing.reduce((total, b) => total + (b?.sizeBytes ?? 0), 0)
  const format = (size: number) =>
    (size / 1048576).toLocaleString(lang, { maximumFractionDigits: 2 }) + ' MiB'
  const unknown = missing.filter((b) => !b?.sizeBytes).length
  return (
    <p className="hint">
      {l('Required')}: {missing.length}
      {!!bytes && ' · ≈ ' + format(bytes)}
      {!!unknown && ' · ' + l('Unknown') + ': ' + unknown}
      {free != null && ' · ' + l('Ready') + ': ≈ ' + format(free)}
    </p>
  )
}
