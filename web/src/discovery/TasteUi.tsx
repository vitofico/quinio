import { useId, useState } from 'react'
import type { ShelfBook } from '../data'
import type { RatingPrompt } from './useRatingPrompt'
import type { TasteState } from './useTaste'
import type { TasteEstimate, TasteGenre } from './taste'
import { tasteLabels } from './tasteLabels'
import './taste.css'

type Shared = { lang: string; taste: TasteState }
const stars = [1, 2, 3, 4, 5]
const rounded = (lang: string, value: number) => value.toLocaleString(lang, {maximumFractionDigits: 1})
const mean = (values: number[]) => values.reduce((sum, score) => sum + score, 0) / values.length
const appreciationScore = (lang: string, value: number) =>
  (1 + value / 25).toLocaleString(lang, {minimumFractionDigits: 1, maximumFractionDigits: 1}) + '/5'

function Estimate({estimate, lang}: {estimate?: TasteEstimate; lang: string}) {
  const label = tasteLabels(lang)
  if (estimate?.engagement == null && estimate?.appreciation == null) {
    return <p className="hint">{label('INSUFFICIENT')}</p>
  }
  const {engagement, appreciation, confidence, reasons, difficulty, genre, calibrationCount} = estimate
  return <details>
    <summary>{label('automatic')}{appreciation != null && ' · ' + appreciationScore(lang, appreciation)}</summary>
    <dl className="taste-metrics">
      {engagement != null && <div><dt>{label('engagement')}</dt><dd>{rounded(lang, engagement)}/100</dd></div>}
      {appreciation != null && <div><dt>{label('appreciation')}</dt><dd>{appreciationScore(lang, appreciation)}</dd></div>}
      <div><dt>{label('confidence')}</dt><dd>{rounded(lang, confidence)}/100</dd></div>
      <div><dt>{label('genre')}</dt><dd>{label(genre)}</dd></div>
    </dl>
    <strong>{label('why')}</strong>
    <p className="hint">{label('explanation')}</p>
    <ul>
      {difficulty && <li>{label(difficulty === 'advanced' ? 'advancedLevel' : difficulty === 'light' ? 'light' : 'standard')}</li>}
      {reasons.map(reason => <li key={reason}>{label(reason)}</li>)}
      {reasons.includes('CALIBRATED') && <li>{label('calibration')} · {calibrationCount}</li>}
    </ul>
  </details>
}

export function BookRating({book, taste, lang, prompt}: Shared & {book: ShelfBook; prompt?: RatingPrompt}) {
  const label = tasteLabels(lang)
  const [saving, setSaving] = useState(false)
  const [failed, setFailed] = useState(false)
  const title = useId()
  if (!taste.ready) return taste.failed ? <p role="alert">{label('unavailable')}</p> : null
  const rating = taste.ratings.get(book.key)
  async function save(value: number | null) {
    setFailed(false)
    setSaving(true)
    try {
      await taste.rate(book.key, value)
      prompt?.dismiss()
    } catch { setFailed(true) }
    finally { setSaving(false) }
  }
  return <section className={prompt ? 'taste taste-prompt' : 'taste'} aria-labelledby={title}>
    <strong id={title} aria-live="polite">
      {prompt ? label('question') + ' · ' + book.title : label('rating')}
    </strong>
    <div className="actions">
      <div className="taste-stars" role="group" aria-label={label('rating')}>
        {stars.map(n => <button key={n} type="button" disabled={saving}
          aria-label={label('score').replace('{n}', String(n))} aria-pressed={rating === n}
          onClick={() => void save(n)}>{n <= (rating ?? 0) ? '★' : '☆'}</button>)}
      </div>
      {rating != null && <button className="link" disabled={saving} onClick={() => void save(null)}>{label('clear')}</button>}
      {prompt && <>
        <button disabled={saving || prompt.saving} onClick={prompt.dismiss}>{label('skip')}</button>
        <button className="link" disabled={saving || prompt.saving} onClick={() => void prompt.change(false)}>{label('stop')}</button>
      </>}
    </div>
    {failed && <p role="alert">{label('storageError')}</p>}
    {taste.enabled && taste.failed && <p role="alert">{label('syncError')}</p>}
    {!prompt && <Estimate lang={lang} estimate={taste.estimates.get(book.key)} />}
  </section>
}

type ProfileProps = Shared & {
  recommendations?: boolean
  prompt: RatingPrompt
  books: ShelfBook[]
  open: (key: string) => void
  syncAvailable: boolean
}

export function TasteProfile({taste, lang, prompt, books, open, syncAvailable, recommendations}: ProfileProps) {
  const label = tasteLabels(lang)
  const heading = useId()
  const disclosure = useId()
  const [failed, setFailed] = useState(false)
  if (!taste.ready) return taste.failed ? <p role="alert">{label('unavailable')}</p> : null
  if (recommendations) {
    const library = new Map(books.map(b => [b.key, b]))
    const suggestions = taste.suggestions.flatMap(key => library.get(key) ?? []).slice(0, 5)
    return <section className="discovery-panel panel" aria-labelledby={heading}>
      <h3 id={heading}>{label('suggestions')}</h3>
      {suggestions.length ? <ul>{suggestions.map(b => <li key={b.key}>
        <button className="link" onClick={() => open(b.key)}>{b.title}</button>{b.author && ' · ' + b.author}
      </li>)}</ul> : <p className="hint">{label('noPicks')}</p>}
    </section>
  }
  const votes: number[] = [], engagement: number[] = [], enjoyment: number[] = []
  const genres = new Map<TasteGenre, number[]>()
  for (const book of books) {
    const estimate = taste.estimates.get(book.key)
    if (estimate?.engagement != null) engagement.push(estimate.engagement)
    if (estimate?.appreciation != null) enjoyment.push(estimate.appreciation)
    const rating = taste.ratings.get(book.key)
    if (rating == null) continue
    votes.push(rating)
    const genre = estimate?.genre ?? 'OTHER'
    const list = genres.get(genre) ?? []
    list.push(rating)
    genres.set(genre, list)
  }
  return <section className="discovery-panel panel" aria-labelledby={heading}>
    <h3 id={heading}>{label('profile')}</h3>
    <dl className="discovery-stats reading-metrics">
      <div><dt>{label('count')}</dt><dd>{votes.length}</dd></div>
      {!!votes.length && <div><dt>{label('average')}</dt><dd>{rounded(lang, mean(votes))}/5</dd></div>}
    </dl>
    {!votes.length && <p className="hint">{label('prompt')}</p>}
    <details>
      <summary>{label('advanced')}</summary>
      {!engagement.length && !enjoyment.length && <p className="hint">{label('INSUFFICIENT')}</p>}
      <dl className="taste-metrics">
        {!!engagement.length && <div><dt>{label('engagement')} · {engagement.length}</dt><dd>{rounded(lang, mean(engagement))}/100</dd></div>}
        {!!enjoyment.length && <div><dt>{label('appreciation')} · {enjoyment.length}</dt><dd>{appreciationScore(lang, mean(enjoyment))}</dd></div>}
      </dl>
      <p className="hint">{label('explanation')}</p>
      {!!votes.length && <>
        <h4>{label('distribution')}</h4>
        <dl className="taste-bars">{[...stars].reverse().map(n => {
          const count = votes.filter(score => score === n).length
          return <div key={n}><dt>{n} ★</dt><dd>
            <meter min={0} max={votes.length} value={count} aria-label={label('score').replace('{n}', String(n))} /> {count}
          </dd></div>
        })}</dl>
        <h4>{label('breakdown')}</h4>
        <dl className="taste-metrics">{[...genres].sort((a,b) => mean(b[1]) - mean(a[1])).map(([genre, scores]) =>
          <div key={genre}><dt>{label(genre)} · {scores.length}</dt><dd>{rounded(lang, mean(scores))}/5</dd></div>)}</dl>
      </>}
    </details>
    <label><input type="checkbox" checked={prompt.enabled === true} disabled={prompt.saving || prompt.enabled === undefined}
      onChange={event => void prompt.change(event.target.checked)} /> {label('ask')}</label>
    {syncAvailable ? <>
      <label><input type="checkbox" aria-describedby={disclosure} checked={taste.enabled} disabled={taste.busy}
        onChange={event => {
          setFailed(false)
          void taste.setEnabled(event.target.checked).catch(() => setFailed(true))
        }} /> {label('sync')}</label>
      <p className="hint" id={disclosure}>{label('consent')}</p>
      {(failed || taste.failed) && <p role="alert">{label('syncError')}</p>}
    </> : <p className="hint">{label('local')}</p>}
  </section>
}
