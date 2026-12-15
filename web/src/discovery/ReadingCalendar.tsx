import { Reflection } from './Reflection'
import type { ReadingSession, Replica } from '../data'
import { useState } from 'react'
import { profileLabels } from './profileLabels'
import type { readingStatistics } from './readingStatistics'

type Props = {
  journal?: {storage: Replica; sessions: ReadingSession[]}
  calendar: ReturnType<typeof readingStatistics>['calendar']
  locale: string
  duration: (seconds: number) => string
  ids?: Set<string>
  open?: (key: string) => void
}

const dayMs = 86_400_000
function monthOf(day: number) {
  const d = new Date(day * dayMs)
  return Date.UTC(d.getUTCFullYear(), d.getUTCMonth(), 1)
}

export function ReadingCalendar({calendar, locale, duration, ids, open, journal}: Props) {
  const [picked, setPicked] = useState<number>()
  const [metric, setMetric] = useState<'seconds' | 'sessions'>('seconds')
  const label = profileLabels(locale)
  const months = [...new Set([...calendar.keys()].map(monthOf))].sort((a,b) => b - a)
  if (!months.length) return null
  const month = picked !== undefined && months.includes(monthOf(picked)) ? monthOf(picked) : months[0]
  const index = months.indexOf(month)
  const date = new Date(month)
  const count = new Date(Date.UTC(date.getUTCFullYear(), date.getUTCMonth() + 1, 0)).getUTCDate()
  const first = month / dayMs
  const days = Array.from({length: count}, (_, i) => first + i)
  const selected = picked != null && calendar.has(picked) ? picked : days.findLast(day => calendar.has(day))!
  const format = (options: Intl.DateTimeFormatOptions) => new Intl.DateTimeFormat(locale, {...options, timeZone: 'UTC'})
  const dateLabel = format({dateStyle:'long'}), monthLabel = format({year:'numeric', month:'long'})
  const weekday = format({weekday:'short'})
  const value = (day: number) => [...(calendar.get(day)?.values() ?? [])].reduce((sum, entry) => sum + entry[metric], 0)
  const max = Math.max(1, ...days.map(value))
  const show = (n: number) => metric === 'seconds' ? duration(n) : label('sessions') + ' · ' + n.toLocaleString(locale)
  function move(month: number) {
    const day = month / dayMs
    for (let i = day; i < day + 31; i++) {
      if (calendar.has(i)) { setPicked(i); return }
    }
  }

  const selectedSessions = journal?.sessions.filter(session => {
    const start = session.startedAt + session.utcOffsetMinutes * 60_000
    return start < (selected + 1) * dayMs && start + session.seconds * 1000 > selected * dayMs
  })
  return <details className="profile-calendar">
    <summary>{label('calendar')}</summary>
    <div className="discovery-actions">
      <button aria-pressed={metric === 'seconds'} onClick={() => setMetric('seconds')}>{label('time')}</button>
      <button aria-pressed={metric === 'sessions'} onClick={() => setMetric('sessions')}>{label('sessions')}</button>
    </div>
    <div className="calendar-month">
      <button aria-label={label('previous')} disabled={index === months.length - 1} onClick={() => move(months[index+1])}>‹</button>
      <select aria-label={label('calendar')} value={month} onChange={event => move(Number(event.target.value))}>
        {months.map(m => <option key={m} value={m}>{monthLabel.format(m)}</option>)}
      </select>
      <button aria-label={label('next')} disabled={index === 0} onClick={() => move(months[index-1])}>›</button>
    </div>
    <div className="calendar-grid">
      {days.slice(0,7).map((_,i) => <span key={i}>{weekday.format(Date.UTC(1970,0,5+i))}</span>)}
      {days.map((day,i) => {
        const n = value(day)
        const title = dateLabel.format(day * dayMs) + ' · ' + show(n)
        return <button key={day} disabled={!n} aria-label={title} title={title} aria-pressed={selected === day}
          style={{gridColumnStart: i ? undefined : (date.getUTCDay() + 6) % 7 + 1,
            background: n ? `color-mix(in srgb, var(--accent) ${10 + 26 * n / max}%, var(--card))` : undefined}}
          onClick={() => setPicked(day)}>{i+1}</button>
      })}
    </div>
    <div aria-live="polite">
      <strong>{dateLabel.format(selected * dayMs)} · {show(value(selected))}</strong>
      <dl className="calendar-books">
        {[...calendar.get(selected)!].map(([key, item]) => <div key={key}>
          <dt>{open && ids?.has(key) ? <button className="link" onClick={() => open(key)}>{item.title}</button> : item.title}</dt>
          <dd>{show(item[metric])}</dd>
        </div>)}
      </dl>
    </div>
    {journal && !!selectedSessions?.length && <details>
      <summary>{label('journal')}</summary>
      <p className="hint">{label('local')} {label('keep')}</p>
      {selectedSessions.map(session => <Reflection id={'session:' + session.id} key={session.id}
        title={session.title + ' · ' + format({dateStyle:'short', timeStyle:'short'}).format(session.startedAt + session.utcOffsetMinutes * 60_000)}
        storage={journal.storage} lang={locale} />)}
    </details>}
  </details>
}
