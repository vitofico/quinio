import type { ReadingSession } from '../data'

const hour = 3_600
const day = 24 * hour
const dayMs = day * 1_000
const streakMinimum = 5 * 60

export type ReadingPeriod = 'week' | 'month' | 'year' | 'all'

export function readingStatistics(sessions: readonly ReadingSession[], now = new Date(), period: ReadingPeriod = 'all') {
  const today = Math.floor((now.getTime() - now.getTimezoneOffset() * 60_000) / dayMs)
  const end = new Date(today * dayMs)
  const start = period === 'week' ? today - 6 : period === 'month' ? today - 29 :
    period === 'year' ? Date.UTC(end.getUTCFullYear(), end.getUTCMonth() - 11, 1) / dayMs : -Infinity
  const calendar = new Map<number, Map<string, {title: string; seconds: number; sessions: number}>>()
  const daily = new Map<number, number>()
  const hours = Array<number>(24).fill(0)
  const weekdays = Array<number>(7).fill(0)
  const books = new Map<string, {
    title: string; latest: number; seconds: number; sessions: number; words: number; measuredSeconds: number
  }>()
  let total = 0
  for (const session of sessions) {
    let included = 0
    // Shift by the offset captured when reading, then split at local hour
    // boundaries. Travel does not move a session to a different day.
    let cursor = Math.floor(session.startedAt / 1000) + Math.round(session.utcOffsetMinutes * 60)
    let remaining = session.seconds
    let previousDay: number | undefined
    while (remaining > 0) {
      const hourIndex = Math.floor(cursor / hour)
      const date = Math.floor(hourIndex / 24)
      const span = Math.min(remaining, (hourIndex + 1) * hour - cursor)
      daily.set(date, (daily.get(date) ?? 0) + span)
      const entries = calendar.get(date) ?? new Map()
      const entry = entries.get(session.bookId) ?? {title: session.title, seconds: 0, sessions: 0}
      entry.seconds += span
      if (previousDay !== date) entry.sessions++
      previousDay = date
      entries.set(session.bookId, entry)
      calendar.set(date, entries)
      // Goals and streaks use all days. Only the in-period share contributes to book time and pace.
      if (period === 'all' || (date >= start && date <= today)) {
        included += span
        hours[hourIndex - date * 24] += span
        weekdays[(new Date(date * dayMs).getUTCDay() + 6) % 7] += span
      }
      cursor += span
      remaining -= span
    }
    if (!included) continue
    total += included
    const book = books.get(session.bookId) ?? {
      title: session.title, latest: session.startedAt, seconds: 0, sessions: 0, words: 0, measuredSeconds: 0,
    }
    if (session.startedAt > book.latest) {
      book.title = session.title
      book.latest = session.startedAt
    }
    book.sessions++
    book.seconds += included
    if (session.words !== undefined) {
      book.words += Math.round(session.words * included / session.seconds)
      book.measuredSeconds += included
    }
    books.set(session.bookId, book)
  }

  const streakDays = [...daily].filter(([, seconds]) => seconds >= streakMinimum)
    .map(([date]) => date).sort((a, b) => a - b)
  let run = 0
  let longest = 0
  let currentStreak = 0
  let previous: number | undefined
  for (const date of streakDays) {
    run = date - 1 === previous ? run + 1 : 1
    longest = Math.max(longest, run)
    if (date === today || date === today - 1) currentStreak = run
    previous = date
  }

  let measuredSeconds = 0
  let words = 0
  for (const book of books.values()) {
    if (!book.measuredSeconds || book.words * 60 / book.measuredSeconds > 1500) continue
    measuredSeconds += book.measuredSeconds
    words += book.words
  }
  const pace = measuredSeconds >= 300 && words >= 500 ? Math.round(words * 60 / measuredSeconds) : undefined
  const recent = Array.from({length: 30}, (_, i) => {
    const date = today - 29 + i
    return {date: new Date(date * dayMs), seconds: daily.get(date) ?? 0}
  })
  let first = period === 'all' ? today : start
  let last = today
  let activeDays = 0
  for (const date of daily.keys()) {
    if (period === 'all') {
      first = Math.min(first, date)
      last = Math.max(last, date)
    }
    if (date >= first && date <= last) activeDays++
  }
  const days = last - first + 1
  const chart = activityBars(daily, first, last)
  const sum = (buckets: typeof recent) => buckets.reduce((seconds, bucket) => seconds + bucket.seconds, 0)
  const week = recent.slice(-7)
  return {
    calendar, today: daily.get(today) ?? 0, weekSeconds: sum(week), monthSeconds: sum(recent), total,
    currentStreak, longest, pace, week, chart, activeDays, dailyAverage: Math.round(total / days), hours, weekdays,
    books: [...books.entries()].sort(([, a], [, b]) => b.seconds - a.seconds || b.latest - a.latest),
  }
}

// Bound sparse all-time histories to at most 30 bars, as on Android.
function activityBars(daily: Map<number, number>, first: number, last: number) {
  const from = new Date(first * dayMs)
  const to = new Date(last * dayMs)
  const years = to.getUTCFullYear() - from.getUTCFullYear()
  const months = years * 12 + to.getUTCMonth() - from.getUTCMonth()
  const unit = last - first < 30 ? 'day' : months < 24 ? 'month' : 'year'
  const step = Math.ceil((years + 1) / 24)
  const size = unit === 'day' ? last - first : unit === 'month' ? months : Math.floor(years / step)
  const bars = Array.from({length: size + 1}, (_, i) => ({
    date: unit === 'day' ? new Date((first + i) * dayMs) : unit === 'month'
      ? new Date(Date.UTC(from.getUTCFullYear(), from.getUTCMonth() + i, 1))
      : new Date(Date.UTC(from.getUTCFullYear() + i * step, 0, 1)),
    seconds: 0,
  }))
  for (const [day, seconds] of daily) {
    if (day < first || day > last) continue
    const date = new Date(day * dayMs)
    const year = date.getUTCFullYear() - from.getUTCFullYear()
    const index = unit === 'day' ? day - first : unit === 'month'
      ? year * 12 + date.getUTCMonth() - from.getUTCMonth() : Math.floor(year / step)
    bars[index].seconds += seconds
  }
  return {unit, bars, step, lastYear: to.getUTCFullYear()}
}
