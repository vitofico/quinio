import { useState, type ReactNode, type SyntheticEvent } from 'react'
import type { DetailsFields, ShelfBook, Progress, ReplicaSnapshot, ReadingSession, Replica, Highlight } from './data'
import { Cover, type LoadCover, authors } from './Shelf'
import { foundCover, originLabel, withDetails } from './details'
import { plainText } from './books/plainText'
import { remainingMinutes, useLocalSessions } from './bookActivity'
import { mergeReadingActivity } from './discovery/useReadingActivitySync'
import { BookConnections } from './BookConnections'
import { BookDisplayEditor } from './BookDisplayEditor'
import { bookDetailLabels } from './bookDetailLabels'
import { BookDuration } from './BookDuration'
import './bookDetail.css'

type Props = {
  data?: ReplicaSnapshot
  sessions?: ReadingSession[]
  storage?: Replica
  cutoff?: number
  lang?: string
  openBook?: (key: string) => void
  openHighlight?: (highlight: Highlight) => void
  book: ShelfBook
  loadCover?: LoadCover
  progress?: Progress
  t: (key: string) => string
  actions: ReactNode
  rating?: ReactNode
  back: ReactNode
  conflict?: ReactNode
  /** Controls for the found and tidied details. */
  tidy?: ReactNode
}
function languageName(lang: string, code?: string | null) {
  if (!code) return null
  try {
    return (
      new Intl.DisplayNames(lang, {
        type: 'language',
      }).of(code) ?? code
    )
  } catch {
    return code
  }
}
/** Open Library's own page for the book, and no other address. */
function libraryLink(value?: string | null) {
  try {
    const url = new URL(value ?? '')
    const host = url.hostname
    return url.protocol === 'https:' && (host === 'openlibrary.org' || host.endsWith('.openlibrary.org')) ? url.href : undefined
  } catch {
    return undefined
  }
}
function fileSize(lang: string, bytes: number) {
  const unit = bytes < 1_000_000 ? 'kilobyte' : 'megabyte'
  return new Intl.NumberFormat(lang, {
    style: 'unit',
    unit,
    maximumFractionDigits: unit === 'kilobyte' ? 0 : 1,
  }).format(bytes / (unit === 'kilobyte' ? 1_000 : 1_000_000))
}
// Sample the image already decoded by Cover. No new request or persisted image.
function sampleCover(event: SyntheticEvent<HTMLDivElement>) {
  const img = event.target
  if (!(img instanceof HTMLImageElement) || !img.src.startsWith('blob:')) return
  const canvas = document.createElement('canvas')
  canvas.width = canvas.height = 1
  try {
    const context = canvas.getContext('2d')
    if (!context) return
    context.drawImage(img, 0, 0, 1, 1)
    const [r, g, b, a] = context.getImageData(0, 0, 1, 1).data
    if (a) event.currentTarget.style.setProperty('--book-color', `rgb(${r},${g},${b})`)
  } catch { /* Canvas may be restricted. Keep the current palette. */ }
}

export function BookDetails({
  data, sessions = [], storage, cutoff = 0, lang = document.documentElement.lang || 'en', openBook, openHighlight,
  book,
  progress,
  t,
  actions,
  rating,
  back,
  conflict,
  tidy,
  loadCover,
}: Props) {
  const label = bookDetailLabels(lang)
  const [expanded, setExpanded] = useState(false)
  const [hidden, setHidden] = useState(() => {
    try { return localStorage.getItem('quire-ui:hide-descriptions') === 'yes' } catch { return false }
  })
  const local = useLocalSessions(storage, cutoff)
  const history = mergeReadingActivity(local, sessions, cutoff)
    .filter(row => row.bookId === book.key && row.startedAt > cutoff && Number.isFinite(row.startedAt))
    .sort((a,b) => b.startedAt - a.startedAt)
  const minutes = remainingMinutes(book.key, progress, local)
  const duration = (value: number) => new Intl.NumberFormat(lang, { style:'unit', unit:'minute' }).format(value)
  const marks = data?.highlights.filter(h => h.deleted_at == null && h.document.content_hash === book.key)
    .sort((a,b) => b.created_at - a.created_at) ?? []
  const own = book
  book = withDetails(own)
  const answer = own.details?.original ? undefined : own.details?.answer
  // Say where a value came from when it is not the book's own.
  const origin = (field: keyof DetailsFields | 'cover') => {
    const source = (field === 'title' || field === 'authors') && own.displayEdits?.[field]
      ? label('edited') : originLabel(own, field, t)
    return source && <small className="origin">{source}</small>
  }
  const openLibrary = libraryLink(answer?.openlibrary_url)
  const rows: [string, ReactNode, ReactNode?][] = [
    [
      t('Series'),
      [book.series_name, book.series_index]
        .filter((x) => x != null)
        .join(' · '),
      origin('series_name') || origin('series_index'),
    ],
    [t('First published'), answer?.book.year, origin('year')],
    [t('Publisher'), book.publisher, origin('publisher')],
    [t('Language'), languageName(lang, book.language), origin('language')],
    ['ISBN', book.isbn, origin('isbn')],
    [t('File size'), book.sizeBytes ? fileSize(lang, book.sizeBytes) : null],
    [
      t('Progress'),
      progress
        ? new Intl.NumberFormat(lang, {
            style: 'percent',
          }).format(progress.percent)
        : null,
    ],
  ]
  // Books imported before descriptions were cleaned still hold the publisher's HTML.
  const description = book.description && plainText(book.description).trim()
  const long = description && description.length > 420
  const facts = rows.filter((row) => row[1])
  return (
    <>
      {back}
      <article className="book-detail">
        <div className="book-intro" onLoadCapture={sampleCover}>
          <div className="detail-cover">
            <Cover book={book} load={loadCover} />
            {foundCover(own) &&
              (answer?.cover.generated ? <small className="origin">{t('Generated cover')}</small> : origin('cover'))}
          </div>
          <div>
            <h1>{book.title}</h1>
            {origin('title')}
            {authors(book) && <p className="byline">{authors(book)} {origin('authors')}</p>}
            {progress && progress.percent > 0 && !progress.finished_at && (
              <p className="muted">
                {t('{percent} read').replace(
                  '{percent}',
                  new Intl.NumberFormat(lang, { style: 'percent' }).format(progress.percent),
                )}
              </p>
            )}
            {minutes && <p className="hint">{label('remaining').replace('{time}', duration(minutes))}</p>}
            {progress && progress.percent > 0 && !progress.finished_at &&
              <progress max={1} value={progress.percent} aria-label={t('Progress')} />}
            {actions}
            {storage && book.hasDownload &&
              <BookDuration words={book.wordCount} storage={storage} bookKey={book.key} lang={lang} sessions={local} />}
          </div>
        </div>
        {rating}
        {facts.length > 0 && (
          <dl className="facts">
            {facts.map(([label, value, source]) => (
              <div key={label}>
                <dt>{label}</dt>
                <dd>{value} {source}</dd>
              </div>
            ))}
          </dl>
        )}
        {description && <div className="book-description">
          {(!hidden || expanded) && <p className="description">
            {long && !expanded ? description.slice(0, 190).replace(/\s+\S*$/, '') + '…' : description} {origin('description')}
          </p>}
          {(long || hidden) && <button className="link" aria-expanded={expanded}
            onClick={() => setExpanded(!expanded)}>{label(expanded ? 'less' : 'more')}</button>}
          <label className="book-spoiler"><input type="checkbox" checked={hidden} onChange={event => {
            const checked = event.target.checked
            setHidden(checked)
            setExpanded(false)
            try { localStorage.setItem('quire-ui:hide-descriptions', checked ? 'yes' : 'no') } catch { /* Applies to this page. */ }
          }} />{label('hide')}</label>
        </div>}
        {!!book.subjects?.length && (
          <ul className="subjects">
            {book.subjects.map((subject) => (
              <li key={subject}>{subject}</li>
            ))}
          </ul>
        )}
        {!!book.subjects?.length && origin('subjects')}
        {openLibrary && (
          <p className="hint">
            <a href={openLibrary} target="_blank" rel="noreferrer">
              {t('View on Open Library')}
            </a>
          </p>
        )}
        {storage && <BookDisplayEditor storage={storage} own={own} lang={lang} t={t} />}
        {tidy}
        {conflict}
        {(history.length > 0 || progress?.finished_at || progress?.abandoned_at) && <details className="book-history">
          <summary>{label('history')}</summary>
          {progress?.finished_at && <p>{t('Finished')} · {new Date(progress.finished_at).toLocaleDateString(lang)}</p>}
          {progress?.abandoned_at && <p>{t('Abandoned')} · {new Date(progress.abandoned_at).toLocaleDateString(lang)}</p>}
          {history.length > 0 && <>
            <p>{label('sessions')} · {history.length.toLocaleString(lang)} · {duration(Math.ceil(history.reduce((sum,row) => sum + row.seconds, 0) / 60))}</p>
            <ol>{history.map(row => <li key={row.id}>
              <time>{new Date(row.startedAt).toLocaleString(lang, {dateStyle:'medium', timeStyle:'short'})}</time>
              <span>{duration(Math.ceil(row.seconds / 60))}</span>
            </li>)}</ol>
          </>}
        </details>}
        {marks.length > 0 && <section className="book-links">
          <h2>{label('highlights')}</h2>
          {marks.slice(0,3).map(h => {
            const quote = h.text.length > 220 ? h.text.slice(0,220) + '…' : h.text
            return <blockquote key={h.id}>{openHighlight
              ? <button className="link" onClick={() => openHighlight(h)}>{quote}</button> : quote}
            </blockquote>
          })}
          <a href={'#/highlights/' + encodeURIComponent(book.key)}>{label('notebook')} · {marks.length}</a>
        </section>}
        {data && openBook && <BookConnections own={own} books={data.books} lang={lang} open={openBook} load={loadCover} />}
      </article>
    </>
  )
}
