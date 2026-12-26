import { ReadingCalendar } from './ReadingCalendar'
import { ReadingGoals } from './ReadingGoals'
import { ReadingHistoryRemoval } from './ReadingHistoryRemoval'
import { useEffect, useId, useMemo, useState } from 'react'
import type { ReadingRecording, ReadingSession, Replica } from '../data'
import { ask } from '../ask'
import { readingStatistics, type ReadingPeriod } from './readingStatistics'
import { interpolate, type Translate } from './translation'
import { mergeReadingActivity, type ReadingActivitySync } from './useReadingActivitySync'

function formatDuration(seconds: number, locale: string) {
  const unit = (value: number, name: string) => new Intl.NumberFormat(locale, {
    style: 'unit', unit: name,
  }).format(value)
  const hours = Math.floor(seconds / 3600)
  const minutes = Math.floor(seconds / 60) % 60
  if (hours) return [unit(hours, 'hour'), minutes ? unit(minutes, 'minute') : ''].filter(Boolean).join(' ')
  return minutes ? unit(minutes, 'minute') : unit(seconds, 'second')
}

type Bucket = {label: string; seconds: number}

function ActivityChart({title, buckets, duration, t}: {
  title: string; buckets: Bucket[]; duration: (seconds: number) => string; t: Translate
}) {
  const max = Math.max(1, ...buckets.map(bucket => bucket.seconds))
  return <figure className="reading-chart">
    <figcaption>{title}</figcaption>
    <div className="reading-chart-bars" aria-hidden="true">
      {buckets.map(({label, seconds}) => <span key={label} title={`${label} · ${duration(seconds)}`}>
        <span style={{height: `${seconds / max * 100}%`}} />
      </span>)}
    </div>
    <div className="reading-chart-range hint" aria-hidden="true">
      <span>{buckets[0].label}</span>{buckets.length > 1 && <span>{buckets[buckets.length - 1].label}</span>}
    </div>
    <details>
      <summary>{t('Show values')}</summary>
      <dl className="reading-chart-values">
        {buckets.map(({label, seconds}) => <div key={label}><dt>{label}</dt><dd>{duration(seconds)}</dd></div>)}
      </dl>
    </details>
  </figure>
}

export function ReadingStatisticsPanel({storage, sync, t, ids, open}: {ids?: Set<string>; open?: (key: string) => void; storage: Replica; sync?: ReadingActivitySync; t: Translate}) {
  const [hideStreak, setHideStreak] = useState(false)
  useEffect(() => {
    let live = true
    void storage.getPreference<boolean>('hide-streaks').then(v => {
      if (live) setHideStreak(v === true)
    }).catch(() => { if (live) setFailed(true) })
    return () => { live = false }
  }, [storage])
  const heading = useId()
  const syncNote = useId()
  const [recording, setRecording] = useState<ReadingRecording>()
  const [local, setLocal] = useState<ReadingSession[]>([])
  const [period, setPeriod] = useState<ReadingPeriod>('month')
  const [failed, setFailed] = useState(false)
  const [busy, setBusy] = useState(false)
  const [syncFailed, setSyncFailed] = useState(false)
  const shared = sync?.snapshot
  const cutoff = shared?.cutoff ?? 0
  useEffect(() => {
    let alive = true
    void storage.readingStatistics().then(([preference, rows]) => {
      if (alive) {
        setRecording(preference)
        setLocal(rows)
      }
    }, () => { if (alive) setFailed(true) })
    return () => { alive = false }
  }, [storage, cutoff, shared?.sessions])

  async function update(changes: {enabled?: boolean; clear?: boolean}) {
    const previous = recording
    if (previous && changes.enabled !== undefined) {
      setRecording({...previous, enabled: changes.enabled})
    }
    setBusy(true)
    setFailed(false)
    try {
      setRecording(await storage.updateReadingRecording(changes))
      if (changes.clear) setLocal([])
    } catch {
      setRecording(previous)
      setFailed(true)
    } finally {
      setBusy(false)
    }
  }

  async function clear() {
    const message = shared?.enabled
      ? 'Clear reading statistics from your Quinio account and synced devices?'
      : 'Clear the reading statistics stored in this browser?'
    if (await ask(t(message), {
      confirm: t('Clear statistics'), cancel: t('Cancel'), destructive: true,
    })) {
      if (shared?.enabled && sync) await syncChange(sync.clear)
      else await update({clear: true})
    }
  }

  async function syncChange(action: () => Promise<void>) {
    setSyncFailed(false)
    try {
      await action()
    } catch {
      setSyncFailed(true)
    }
  }

  const sessions = useMemo(() => mergeReadingActivity(local, shared?.sessions ?? [], cutoff), [local, shared?.sessions, cutoff])
  const locale = document.documentElement.lang || 'en'
  const [now, setNow] = useState(Date.now)
  useEffect(() => {
    const refresh = () => setNow(Date.now())
    const timer = window.setInterval(refresh, 60_000)
    document.addEventListener('visibilitychange', refresh)
    return () => {clearInterval(timer); document.removeEventListener('visibilitychange', refresh)}
  }, [])
  const stats = useMemo(() => readingStatistics(sessions, new Date(now), period), [sessions, now, period])
  const duration = (seconds: number) => formatDuration(seconds, locale)
  const dayCount = new Intl.NumberFormat(locale, {style: 'unit', unit: 'day'})
  const periods: [ReadingPeriod, string, string][] = [
    ['week', 'Last 7 days', dayCount.format(7)],
    ['month', 'Last 30 days', dayCount.format(30)],
    ['year', 'Last 12 months', new Intl.NumberFormat(locale, {style: 'unit', unit: 'year'}).format(1)],
    ['all', 'All time', t('All time')],
  ]
  const {unit, bars, step, lastYear} = stats.chart
  const dateLabel = new Intl.DateTimeFormat(locale, unit === 'year' ? {year: 'numeric', timeZone: 'UTC'} :
    unit === 'month' ? {month: 'short', year: 'numeric', timeZone: 'UTC'} :
      {month: 'short', day: 'numeric', timeZone: 'UTC'})
  const activity = bars.map(({date, seconds}) => {
    const year = date.getUTCFullYear()
    const until = Math.min(year + step - 1, lastYear)
    return {label: unit === 'year' && until > year ? `${year}–${until}` : dateLabel.format(date), seconds}
  })
  const weekdayLabel = new Intl.DateTimeFormat(locale, {weekday: 'short', timeZone: 'UTC'})
  const hourLabel = new Intl.DateTimeFormat(locale, {hour: 'numeric', timeZone: 'UTC'})
  const metrics: [string, string][] = [
    ['Today', duration(stats.today)], ['Last 7 days', duration(stats.weekSeconds)],
    ['Last 30 days', duration(stats.monthSeconds)],
  ]
  if (!hideStreak) metrics.push(['Current streak', dayCount.format(stats.currentStreak)], ['Longest streak', dayCount.format(stats.longest)])
  if (stats.pace !== undefined) {
    metrics.push(['Estimated pace', interpolate(t, '{count} text units/min', {count: stats.pace.toLocaleString(locale)})])
  }
  return <section className="discovery-panel panel reading-statistics" aria-labelledby={heading}>
    <h3 id={heading}>{t('Reading statistics')}</h3>
    {failed && <p role="alert">{t('Could not access reading statistics.')}</p>}
    {sessions.length ? <>
      <div className="reading-period" role="group" aria-label={t('Activity period')}>
        {periods.map(([value, name, label]) => <button key={value} aria-label={t(name)}
          aria-pressed={period === value} onClick={() => setPeriod(value)}>{label}</button>)}
      </div>
      <dl className="reading-summary reading-metrics" aria-live="polite">
        <div><dt>{t('Total time')}</dt><dd>{duration(stats.total)}</dd></div>
        <div><dt>{t('Daily average')}</dt><dd>{duration(stats.dailyAverage)}</dd></div>
        <div><dt>{t('Active days')}</dt><dd>{stats.activeDays.toLocaleString(locale)}</dd></div>
      </dl>
      {stats.total ? <ActivityChart title={t('Reading activity')} t={t} duration={duration} buckets={activity} />
        : <p className="hint">{t('No reading in this period.')}</p>}
      <ReadingCalendar journal={{storage, sessions}} calendar={stats.calendar} locale={locale} duration={duration} open={open} ids={ids} />
      <dl className="discovery-stats reading-metrics">
        {metrics.map(([label, value]) => <div key={label}><dt>{t(label)}</dt><dd>{value}</dd></div>)}
      </dl>
      {stats.pace !== undefined && <p className="hint">{t('Estimated from character counts. Writing systems differ.')}</p>}
      <label><input type="checkbox" checked={hideStreak} onChange={e => {
        const hidden = e.target.checked
        void storage.setPreference('hide-streaks', hidden).then(() => setHideStreak(hidden)).catch(() => setFailed(true))
      }} />{t('Hide streaks')}</label>
      {!hideStreak && <p className="hint">{t('Reading for five minutes counts toward a streak.')}</p>}
      {stats.total > 0 && <>
        <details className="reading-patterns" open>
          <summary>{t('When you read')}</summary>
          <div>
            <ActivityChart title={t('By day of the week')} t={t} duration={duration}
              buckets={stats.weekdays.map((seconds, i) => ({label: weekdayLabel.format(Date.UTC(1970, 0, 5 + i)), seconds}))} />
            <ActivityChart title={t('By hour of the day')} t={t} duration={duration}
              buckets={stats.hours.map((seconds, i) => ({label: hourLabel.format(i * 3_600_000), seconds}))} />
          </div>
        </details>
        <details open>
          <summary>{t('Time by book')}</summary>
          <dl className="reading-chart-values">
            {stats.books.map(([key, book]) => <div key={key}>
              <dt>{open && ids?.has(key) ? <button className="link" onClick={() => open(key)}>{book.title}</button> : book.title}</dt>
              <dd>{duration(book.seconds)} · {interpolate(t, book.sessions === 1 ? '{count} session' : '{count} sessions', {count: book.sessions.toLocaleString(locale)})}</dd>
            </div>)}
          </dl>
        </details>
      </>}
    </> : recording?.enabled && <p>{t('Open a book and read for at least 30 seconds to start seeing your activity.')}</p>}
    <ReadingGoals storage={storage} seconds={stats.today} weekSeconds={stats.weekSeconds} recording={recording?.enabled === true} t={t} />
    {sessions.length > 0 && <ReadingHistoryRemoval sessions={sessions} account={shared?.enabled === true} disabled={sync?.busy} t={t}
      remove={async ids => {
        if (shared?.enabled && sync) await sync.remove(ids)
        else await storage.removeReadingSessions(ids)
        const [, rows] = await storage.readingStatistics()
        setLocal(rows)
      }} />}
    {!sync?.available && <p className="hint">{t('Reading time and pace are stored in this browser.')}</p>}
    {sync?.available && <div className="reading-recording">
      <label><input type="checkbox" checked={shared?.enabled ?? false} disabled={!shared || sync.busy}
        aria-describedby={syncNote} onChange={event => {
          const enabled = event.target.checked
          void syncChange(() => sync.setEnabled(enabled))
        }} /> {t('Sync reading activity')}</label>
      <p className="hint" id={syncNote}>{t('Share this browser’s existing and future reading activity with your Quinio account.')}</p>
      {(syncFailed || shared?.failed) && <p role="alert">{t('Could not sync reading activity.')}{' '}
        {shared?.enabled && <button className="link" type="button" onClick={() => {
          setSyncFailed(false)
          sync.refresh()
        }}>{t('Retry')}</button>}
      </p>}
    </div>}
    {recording && <div className="discovery-actions reading-recording">
      <label><input type="checkbox" checked={recording.enabled} disabled={busy}
        onChange={event => void update({enabled: event.target.checked})} /> {t('Record reading statistics')}</label>
      {sessions.length > 0 && <button className="link" disabled={busy || sync?.busy} onClick={() => void clear()}>{t('Clear statistics')}</button>}
    </div>}
  </section>
}
