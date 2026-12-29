import { useState } from 'react'
import { Reflection, JournalArchive } from './Reflection'
import type { Highlight, ReadingSession, Replica } from '../data'
import type { DiscoveryBook } from './books'
import { bookGenre, type TasteEstimate, type TasteGenre } from './taste'
import { tasteLabels } from './tasteLabels'
import { profileLabels } from './profileLabels'
import type { Translate } from './translation'

type Props = {
  books: readonly DiscoveryBook[]
  highlights?: readonly Highlight[]
  estimates?: ReadonlyMap<string, TasteEstimate>
  storage?: Replica
  sessions?: readonly ReadingSession[]
  open?: (key: string) => void
  lang: string
  t: Translate
}

export function YearReview({books, highlights = [], estimates, storage, sessions, open, lang, t}: Props) {
  const copy = profileLabels(lang)
  const [picked, setPicked] = useState<number>()
  const finished = books.flatMap(book => {
    if (!book.completedAt || book.status !== 'finished') return []
    const date = new Date(book.completedAt)
    return Number.isFinite(date.getTime()) ? [{book, date}] : []
  }).sort((a,b) => +b.date - +a.date)
  const years = [...new Set(finished.map(row => row.date.getFullYear()))]
  const archive = storage && <JournalArchive books={books} storage={storage} shared={sessions} lang={lang} />
  if (!years.length) return <>{archive}<p className="notice">{copy('empty')}</p></>
  const year = picked && years.includes(picked) ? picked : years[0]
  const rows = finished.filter(({date}) => date.getFullYear() === year)
  const ids = new Set(rows.map(({book}) => book.id))
  const passages = highlights.filter(h => h.deleted_at == null && ids.has(h.document.content_hash) &&
    new Date(h.created_at).getFullYear() === year).sort((a,b) => b.created_at - a.created_at)
  const authors = new Map<string, number>()
  const genres = new Map<number, Map<TasteGenre, number>>()
  for (const {book, date} of rows) {
    if (book.author) authors.set(book.author, (authors.get(book.author) ?? 0) + 1)
    const genre = estimates?.get(book.id)?.genre ?? bookGenre(book.subjects ?? [])
    const month = date.getMonth()
    const counts = genres.get(month) ?? new Map<TasteGenre, number>()
    counts.set(genre, (counts.get(genre) ?? 0) + 1)
    genres.set(month, counts)
  }
  const max = Math.max(1,...[...genres.values()].map(g => [...g.values()].reduce((a,b) => a+b, 0)))
  const label = tasteLabels(lang)
  return <section className="discovery-panel panel profile-year">
    <div className="discovery-actions">
      <h3>{copy('review')}</h3>
      <select aria-label={copy('year')} value={year} onChange={event => setPicked(Number(event.target.value))}>
        {years.map(value => <option key={value}>{value}</option>)}
      </select>
    </div>
    <dl className="reading-summary">
      <div><dt>{t('Finished')}</dt><dd>{rows.length.toLocaleString(lang)}</dd></div>
      {!!authors.size && <div><dt>{t('Top authors')}</dt><dd>
        {[...authors].sort((a,b) => b[1]-a[1]).slice(0,3).map(([name,n]) => <div key={name}>{name} · {n}</div>)}
      </dd></div>}
    </dl>
    {!!genres.size && <details open>
      <summary>{copy('genre')}</summary>
      <dl className="genre-trend">{[...genres].reverse().map(([month, counts]) =>
        <div key={month}><dt>{new Date(year, month).toLocaleDateString(lang, {month:'short'})}</dt>
          <dd>{[...counts].sort((a,b) => b[1]-a[1]).map(([genre, n]) =>
            <div key={genre}><meter min={0} max={max} value={n} aria-label={label(genre)} /> {label(genre)} · {n}</div>)}</dd>
        </div>)}</dl>
    </details>}
    {!!passages.length && <details>
      <summary>{copy('highlights')} · {passages.length}</summary>
      {passages.slice(0,3).map(h => <blockquote key={h.id}>{h.text.slice(0,300)}{h.text.length > 300 && '…'}
        <footer>{h.book_title}</footer></blockquote>)}
      <a href="#/highlights">{t('Notebook')}</a>
    </details>}
    <h3>{copy('journal')}</h3>
    {archive}
    {rows.map(({book, date}) => <article key={book.id}>
      <div>
        <time dateTime={date.toISOString()}>{date.toLocaleDateString(lang, {dateStyle:'medium'})}</time>
        {open ? <button className="link" onClick={() => open(book.id)}>{book.title}</button> : book.title}
      </div>
      {storage && <Reflection id={'book:' + book.id} title={book.title} storage={storage} lang={lang} />}
    </article>)}
  </section>
}
