import { useId, useState } from 'react'
import type { ShelfBook } from '../data'
import type { RatingPrompt } from './useRatingPrompt'
import type { TasteState } from './useTaste'
import type { TasteEstimate, TasteGenre } from './taste'
import { tasteLabels } from './tasteLabels'
import './taste.css'
import { profileLabels } from './profileLabels'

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
  // While a save runs the controls stay focusable and do nothing: one that disables itself loses the keyboard's place.
  async function save(value: number | null) {
    if (saving) return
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
        {stars.map(n => <button key={n} type="button" aria-disabled={saving}
          aria-label={label('score').replace('{n}', String(n))} aria-pressed={rating === n}
          onClick={() => void save(n)}>{n <= (rating ?? 0) ? '★' : '☆'}</button>)}
      </div>
      {rating != null && <button className="link" aria-disabled={saving} onClick={() => void save(null)}>{label('clear')}</button>}
      {prompt && <>
        <button disabled={saving || prompt.saving} onClick={prompt.dismiss}>{label('skip')}</button>
        <button className="link" disabled={saving || prompt.saving} onClick={() => void prompt.change(false)}>{label('stop')}</button>
      </>}
    </div>
    {failed && <p role="alert">{label('storageError')}</p>}
    {taste.enabled && taste.failed && <p role="alert">{label('syncError')}</p>}
    {!prompt && taste.exclude && <label className="taste-ignore">
      <input type="checkbox" checked={taste.excluded?.has(book.key) ?? false} aria-disabled={saving}
        onChange={event => {
          if (saving) return
          setSaving(true)
          setFailed(false)
          void taste.exclude!(book.key, event.target.checked).catch(() => setFailed(true)).finally(() => setSaving(false))
        }} /> {profileLabels(lang)('omit')}
    </label>}
    {!prompt && !taste.excluded?.has(book.key) && <Estimate lang={lang} estimate={taste.estimates.get(book.key)} />}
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
  const [varied, setVaried] = useState(false)
  const copy = profileLabels(lang)
  const [failed, setFailed] = useState(false)
  if (!taste.ready) return taste.failed ? <p role="alert">{label('unavailable')}</p> : null
  if (recommendations) {
    const library = new Map(books.map(b => [b.key, b]))
    const ranked = taste.suggestions.flatMap(key => library.get(key) ?? [])
    const suggestions = varied ? diversePicks(ranked, taste) : ranked.slice(0, 5)
    return <section className="discovery-panel panel" aria-labelledby={heading}>
      <h3 id={heading}>{label('suggestions')}</h3>
      {ranked.length > 1 && <div className="discovery-actions" role="group" aria-label={label('suggestions')}>
        <button aria-pressed={!varied} onClick={() => setVaried(false)}>{copy('familiar')}</button>
        <button aria-pressed={varied} onClick={() => setVaried(true)}>{copy('varied')}</button>
      </div>}
      {suggestions.length ? <ul className="taste-picks">{suggestions.map(b => {
        const reason = taste.reasons?.get(b.key)
        const source = reason && library.get(reason.source)
        const stars = source && taste.ratings.get(source.key)
        const estimate = source && taste.estimates.get(source.key)
        return <li key={b.key}>
        <button className="link" onClick={() => open(b.key)}>{b.title}</button>{b.author && ' · ' + b.author}
        {source && reason && <p className="hint">
          {copy(reason.author ? 'sharedAuthor' : 'sharedTopic')} <em>{source.title}</em>
          {!reason.author && reason.topic && ' · ' + reason.topic}
          {stars ? ' · ' + label('rating') + ' ' + stars + ' ★'
            : estimate && ' · ' + label('automatic') + ' · ' + label('confidence') + ' ' + rounded(lang, estimate.confidence) + '/100'}
        </p>}
      </li>})}</ul> : <p className="hint">{label('noPicks')}</p>}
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

// Broaden the existing pool of qualified matches without recommending unread books at random.
export function diversePicks(ranked: ShelfBook[], taste: TasteState) {
  const remaining = new Set(ranked)
  const seenAuthors = new Set<string>(), seenTopics = new Set<string>()
  const picks: ShelfBook[] = []
  const author = (book: ShelfBook) => (book.authors?.[0] || book.author || '').trim().toLowerCase()
  while (remaining.size && picks.length < 5) {
    let best: ShelfBook | undefined
    let bestScore = -Infinity
    for (const book of remaining) {
      const match = taste.reasons?.get(book.key)
      const score = (match?.score ?? 0) - (match?.author ? 40 : 0)
        - (seenAuthors.has(author(book)) ? 100 : 0)
        - (match?.topic && seenTopics.has(match.topic) ? 50 : 0)
      if (score > bestScore) { best = book; bestScore = score }
    }
    if (!best) break
    picks.push(best)
    if (author(best)) seenAuthors.add(author(best))
    const topic = taste.reasons?.get(best.key)?.topic
    if (topic) seenTopics.add(topic)
    remaining.delete(best)
  }
  return picks
}
