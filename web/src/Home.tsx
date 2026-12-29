import { isPaused, isDeferred } from './QueuePlanning'
import { useEffect, useMemo, useState } from 'react'
import { remainingMinutes, useLocalSessions } from './bookActivity'
import type { Replica, ReplicaSnapshot, ReadingSession, Highlight } from './data'
import { withDetails } from './details'
import type { Lists } from './ReadingLists'
import { authors, Cover, indexProgress, nextVolume, type LoadCover } from './Shelf'
import { parseLocator } from './reader/anchors'
import { Icon } from './icons'
import { readingStatistics } from './discovery/readingStatistics'
import { mergeReadingActivity } from './discovery/useReadingActivitySync'
import './home.css'

export function homeSelection(data: ReplicaSnapshot, lists?: Lists) {
  const progress = indexProgress(data.progress, data.isolatedEditions)
  const rows = data.books
    .filter((b) => !isPaused(lists?.dates?.[b.key]))
    .map((raw) => ({ book: withDetails(raw), p: progress(raw) }))
  const current = rows
    .filter(({ p }) => p && !p.finished_at && !p.abandoned_at && p.percent > 0)
    .sort((a, b) => Date.parse(b.p!.client_updated_at) - Date.parse(a.p!.client_updated_at))
  const upcoming = new Map(
    rows
      .filter(
        ({ book, p }) =>
          !isDeferred(lists?.dates?.[book.key]) && !p?.finished_at && !p?.abandoned_at && !p?.percent,
      )
      .map(({ book }) => [book.key, book]),
  )
  const queue = [
    ...new Set([...(lists?.queue || []), ...nextVolume(rows).map((b) => b.key), ...upcoming.keys()]),
  ]
    .flatMap((key) => upcoming.get(key) ?? [])
    .slice(0, 5)
  return { current: current.slice(0, 4), queue }
}
export default function Home({
  replica,
  unavailable,
  remote,
  data,
  lists,
  t,
  lang,
  cutoff,
  loadCover,
  read,
  details,
  choose,
  pdf,
}: {
  replica: Replica | null
  unavailable: boolean
  remote?: ReadingSession[]
  data: ReplicaSnapshot
  lists?: Lists
  t: (key: string) => string
  lang: string
  cutoff?: number
  loadCover: LoadCover
  read: (id: string, h?: Highlight) => void
  details: (key: string) => void
  choose: () => void
  /** The server turns PDFs into EPUBs, so the picker takes both. */
  pdf?: boolean
}) {
  const { current, queue } = useMemo(() => homeSelection(data, lists), [data, lists])
  const sessions = useLocalSessions(replica, cutoff)
  const [now, setNow] = useState(Date.now)
  useEffect(() => {
    const timer = window.setInterval(() => setNow(Date.now()), 60_000)
    return () => clearInterval(timer)
  }, [])
  const seconds = useMemo(
    () =>
      readingStatistics(mergeReadingActivity(sessions, remote ?? [], cutoff ?? 0), new Date(now), 'week')
        .today,
    [sessions, remote, cutoff, now],
  )
  const [lead, ...other] = current
  const hero = lead?.book || queue[0]
  const p = lead?.p
  const chapter = p && hero?.key === p.document.content_hash && parseLocator(p.locator)?.title
  const minutes = hero && remainingMinutes(hero.key, p, sessions)
  const next = [...other.map((row) => row.book), ...queue.filter((b) => b.key !== hero?.key)].slice(0, 5)
  const excerpts = data.highlights.filter((h) => !h.deleted_at).sort((a, b) => b.created_at - a.created_at)
  const [random, setRandom] = useState<number>()
  const excerpt = excerpts[random ?? 0] || excerpts[0]
  const openNote = (h: Highlight) => {
    const key = h.document.content_hash
    if (data.books.some((b) => b.key === key && b.hasDownload)) read(key, h)
    else location.hash = '#/highlights/' + encodeURIComponent(key)
  }
  return (
    <div className="reading-home">
      <div className="home-heading">
        <h1>{t('home.title')}</h1>
        <a href="#/profile/statistics">
          <Icon name="profile" />
          {seconds > 0
            ? t('home.today').replace('{n}', Math.round(seconds / 60).toLocaleString(lang))
            : t('Profile')}
        </a>
      </div>
      {unavailable ? (
        <p role="alert">{t('Storage is unavailable.')}</p>
      ) : !replica ? (
        <p className="shell-loading">{t('Opening library…')}</p>
      ) : hero ? (
        <section className="home-hero">
          <button className="home-art" onClick={() => details(hero.key)} aria-label={hero.title}>
            <Cover book={hero} load={loadCover} />
          </button>
          <div>
            <strong className="eyebrow">{t(p ? 'Continue reading' : 'shelf.next')}</strong>
            <h2>{hero.title}</h2>
            <p>{authors(hero)}</p>
            {typeof chapter === 'string' && <p>{chapter}</p>}
            {p && (
              <div className="home-progress">
                <progress value={p.percent} max={1} aria-label={t('Progress')} />
                {p.percent.toLocaleString(lang, { style: 'percent' })}
                {minutes != null && (
                  <small>{t('home.remaining').replace('{n}', minutes.toLocaleString(lang))}</small>
                )}
              </div>
            )}
            <button
              className="primary"
              onClick={() => (hero.hasDownload ? read(hero.key) : details(hero.key))}
            >
              <Icon name="catalog" />
              {t(!hero.hasDownload ? 'Open your copy' : p ? 'Continue reading' : 'Read')}
            </button>
          </div>
        </section>
      ) : (
        <section className="empty">
          <h2>{t(data.books.length ? 'home.find' : 'Add your first book')}</h2>
          <button className="primary" onClick={choose}>
            <Icon name="upload" />
            {t(pdf ? 'Import EPUB or PDF' : 'Import EPUB')}
          </button>
        </section>
      )}
      <div className="home-heading">
        <h2>{t('home.upcoming')}</h2>
        <a href="#/catalog/queue">
          {t('Reading queue')}
          <Icon name="next" />
        </a>
      </div>
      {next.length ? (
        <div className="home-stack">
          {next.map((book) => (
            <button key={book.key} onClick={() => details(book.key)}>
              <Cover book={book} load={loadCover} />
              <strong>{book.title}</strong>
              <small>{authors(book)}</small>
            </button>
          ))}
        </div>
      ) : (
        <a className="home-explore" href="#/catalog">
          <Icon name="catalog" />
          {t('home.find')}
        </a>
      )}
      <div className="home-heading">
        <h2>{t('Notebook')}</h2>
        <a href="#/highlights">
          {t('Show all passages')}
          <Icon name="next" />
        </a>
      </div>
      {excerpt ? (
        <section className="home-excerpt">
          <blockquote>{excerpt.text}</blockquote>
          <button className="link" onClick={() => openNote(excerpt)}>
            {excerpt.book_title || t('Untitled book')}
          </button>
          {excerpts.length > 1 && (
            <button
              onClick={() =>
                setRandom(
                  ((random ?? 0) + 1 + Math.floor(Math.random() * (excerpts.length - 1))) % excerpts.length,
                )
              }
            >
              {t('home.another')}
            </button>
          )}
        </section>
      ) : (
        <p>
          {t('Select text while reading and choose Save highlight. Your passages and notes collect here.')}
        </p>
      )}
    </div>
  )
}
