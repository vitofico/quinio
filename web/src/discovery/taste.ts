// Keep the signal order, thresholds and confidence scale aligned with Android TasteEngine.kt.
export type TasteGenre = 'FICTION'|'ESSAY'|'MANUAL'|'BIOGRAPHY'|'PHILOSOPHY'|'SCIENCE'|'HISTORY'|'REFERENCE'|'OTHER'
export type TasteReason = 'INSUFFICIENT'|'RETURNS'|'PREFERRED'|'LESS_CHOSEN'|'LONG_SESSIONS'|'SHORT_SESSIONS'|
  'CONTINUITY'|'INTERRUPTED'|'FINISHED'|'ABANDONED'|'PACE'|'NOTES'|'REREADING'|'REFERENCE'|'CALIBRATED'
export type Difficulty = 'advanced'|'standard'|'light'
export type TasteEstimate = {
  engagement: number|null; appreciation: number|null; confidence: number
  reasons: TasteReason[]; calibrationCount: number; genre: TasteGenre; difficulty: Difficulty|null; language?: string|null
}
export type TasteBook = {
  bookKey: string; subjects?: string[]; language?: string|null; words?: number
  progress?: number; finished?: boolean; abandoned?: boolean; notes?: number; difficulty?: Difficulty|null
}
export type TasteSession = {
  bookKey: string; startedAt: number; utcOffsetSeconds: number; activeSeconds: number
  progressionRead?: number; wordsRead?: number
}

const genres: [TasteGenre, string][] = [
  ['REFERENCE', 'referenc dizionar diction enciclop encyclop worterbuch lexik atlas consultaz'],
  ['MANUAL', 'manual handbook handbuch textbook guida guide guia ratgeber didatt'],
  ['FICTION', 'fiction narrativa novel stories tales fantasy thriller mystery giallo krimi policier cuento raccon'],
  ['BIOGRAPHY', 'biogra memoir autobiogr memorie'],
  ['PHILOSOPHY', 'philosof philosoph filosof'],
  ['SCIENCE', 'scien cienc wissenschaft fisic physic math matemat biolog chem chimic informatic'],
  ['HISTORY', 'histor storia storic storiogr geschicht'],
  ['ESSAY', 'essay sagg essai ensayo sachbuch nonfiction'],
]
const stems = genres.map(([genre, prefixes]) => [genre, prefixes.split(' ')] as const)
const words = (subject: string) => subject.toLowerCase().normalize('NFKD').replace(/\p{M}+/gu, '')
  .replace(/[^\p{L}\p{N}]+/gu, ' ').replace(/\bnon fiction\b/g, 'nonfiction').split(' ')
/** "Roman policier" and "Romance" are fiction. "Roman law", "Romans -- History" and "Romania" are not. */
const isNovel = (subject: string[]) => subject.some(t => t.startsWith('roman') && !t.startsWith('romania')) &&
  !subject.includes('empire') && !subject.includes('law') && !(subject.includes('romans') && subject.includes('history'))
export function bookGenre(subjects: string[] = []) {
  const each = subjects.map(words)
  const tokens = each.flat()
  return stems.find(([genre, prefixes]) => tokens.some(t => prefixes.some(p => t.startsWith(p))) ||
    genre === 'FICTION' && each.some(isNovel))?.[0] ?? 'OTHER'
}
function profile(book: TasteBook) {
  const genre = bookGenre(book.subjects)
  const reference = genre === 'REFERENCE' || genre === 'MANUAL'
  const difficulty: Difficulty|null = book.difficulty ?? (reference || genre === 'SCIENCE' || genre === 'PHILOSOPHY'
    ? 'advanced' : genre === 'FICTION' ? 'light' : genre === 'OTHER' ? null : 'standard')
  const groups: [string, number][] = []
  const language = book.language?.split(/[-_]/)[0].toLowerCase()
  if (genre !== 'OTHER') groups.push(['genre:' + genre, 4])
  if (language?.trim()) groups.push(['language:' + language, 3])
  if (difficulty) groups.push(['difficulty:' + difficulty, 2])
  if (book.words && book.words > 0) groups.push(['length:' + (book.words < 30000 ? 'S' : book.words < 100000 ? 'M' : 'L'), 1])
  return {book, genre, reference, difficulty, groups}
}
type Profile = ReturnType<typeof profile>

const clamp = (x: number, min: number, max: number) => Math.min(max, Math.max(min, x))
const points = (x: number) => clamp(Math.round(x), 0, 100)
const weights = [25, 20, 15, 15, 10, 5, 5, 5]
const zeros = () => weights.map(() => 0)
const day = (s: TasteSession) => Math.floor((s.startedAt + s.utcOffsetSeconds * 1000) / 86400000)

function evidence({book, reference}: Profile, sessions: TasteSession[], index: Map<number, number>, totals: number[]) {
  let seconds = 0, progress = 0, timedWords = 0, timedSeconds = 0
  let first = Infinity, last = -Infinity
  const days = new Set<number>()
  for (const s of sessions) {
    const d = index.get(day(s))!
    days.add(d)
    first = Math.min(d, first)
    last = Math.max(d, last)
    seconds += s.activeSeconds
    const delta = Number.isFinite(s.progressionRead) ? clamp(s.progressionRead!, 0, 1) : 0
    progress += delta
    const words = s.wordsRead ?? (book.words ?? 0) * delta
    if (words > 0) { timedWords += words; timedSeconds += s.activeSeconds }
  }
  if (seconds < 600 || (sessions.length < 2 && !book.finished)) return
  const pace = timedWords * 60 / timedSeconds
  const oneDayFinish = book.finished && first === last
  const windowSeconds = totals[last + 1] - totals[first]
  return {days: days.size, seconds, signals: [
    reference || oneDayFinish ? null : Math.min(1, (days.size - 1) / 4),
    reference || (oneDayFinish && windowSeconds === seconds) ? null : seconds / windowSeconds,
    Math.min(3600, seconds / sessions.length),
    reference || first === last ? null : (days.size - 1) / (last - first),
    reference ? null : book.finished ? 1 : book.abandoned ? -.25 : 0,
    !reference && pace >= 30 && pace <= 900 ? pace : null,
    clamp((book.notes ?? 0) * 3600 / seconds, 0, 12),
    clamp((progress - 1) * 3, 0, 1),
  ]}
}
type Evidence = NonNullable<ReturnType<typeof evidence>>

class Group {
  size = 0
  sums = zeros()
  counts = zeros()
  add(row: Evidence) {
    this.size++
    row.signals.forEach((value, i) => {
      if (value !== null) { this.sums[i] += value; this.counts[i]++ }
    })
  }
}

// Compare each signal with relevant peers, subtracting this book from every group.
function score(p: Profile, row: Evidence, groups: Map<string, Group>, all: Group) {
  const peers = p.groups.map(([name, weight]) => [groups.get(name)!, weight] as const)
  function compare(i: number, fallback?: number, scale?: number) {
    const own = row.signals[i]
    if (own === null) return 0
    let count = 0, sum = 0
    for (const [group, weight] of peers) {
      count += (group.counts[i] - 1) * weight
      sum += (group.sums[i] - own) * weight
    }
    const mean = count ? sum / count : all.counts[i] > 1 ? (all.sums[i] - own) / (all.counts[i] - 1) : fallback
    return mean == null ? 0 : clamp((own - mean) / (scale ?? Math.max(50, mean / 2)), -1, 1)
  }
  const features = [
    compare(0, .5, .5), compare(1, .5, .5), compare(2, 1200, 1200), compare(3, .5, .5),
    row.signals[4] ?? 0, Math.max(0, compare(5)), Math.max(0, compare(6, 0, 4)), row.signals[7] ?? 0,
  ]
  const base = 50 + features.reduce((sum, value, i) => sum + value * weights[i], 0) / 2
  const count = Math.max(1, ...peers.map(([g]) => g.size)) - 1
  const confidence = 20 + Math.min(35, row.days * 7) + Math.min(25, Math.floor(row.seconds / 360)) + Math.min(15, count * 3)
  const [returns, choice, duration, continuity, completion, pace, notes, rereading] = features
  const reasons: TasteReason[] = []
  if (p.reference) reasons.push('REFERENCE')
  if (returns >= .25) reasons.push('RETURNS')
  if (Math.abs(choice) >= .25) reasons.push(choice > 0 ? 'PREFERRED' : 'LESS_CHOSEN')
  if (Math.abs(duration) >= .25) reasons.push(duration > 0 ? 'LONG_SESSIONS' : 'SHORT_SESSIONS')
  if (Math.abs(continuity) >= .25) reasons.push(continuity > 0 ? 'CONTINUITY' : 'INTERRUPTED')
  if (completion) reasons.push(completion > 0 ? 'FINISHED' : 'ABANDONED')
  if (pace >= .25) reasons.push('PACE')
  if (notes >= .25) reasons.push('NOTES')
  if (rereading >= .25) reasons.push('REREADING')
  const engagement = points(50 + features.slice(0, 4).reduce((sum, v, i) => sum + v * weights[i], 0) / 1.5)
  return {genre: p.genre, base, features, confidence, reasons, engagement}
}
type Score = ReturnType<typeof score>

// Sufficient statistics keep leave-one-out calibration linear in the library size.
class Calibration {
  count = 0
  sum = 0
  x = zeros()
  xx = zeros()
  xy = zeros()
  genres = new Map<TasteGenre, {count: number; sum: number}>()

  include(s: Score, residual: number, sign: 1|-1) {
    this.count += sign
    this.sum += residual * sign
    const group = this.genres.get(s.genre) ?? {count: 0, sum: 0}
    group.count += sign
    group.sum += residual * sign
    this.genres.set(s.genre, group)
    s.features.forEach((v, i) => {
      this.x[i] += v * sign
      this.xx[i] += v * v * sign
      this.xy[i] += v * residual * sign
    })
  }

  adjust(s: Score) {
    if (this.count < 6) return s.base
    const bias = this.sum / (this.count + 6)
    if (this.count < 20) return s.base + bias
    const personal = s.features.reduce((sum, v, i) =>
      sum + v * (this.xy[i] - this.x[i] * bias) / (this.xx[i] + 20), 0)
    const group = this.genres.get(s.genre)
    const genre = this.count >= 50 && s.genre !== 'OTHER' && group && group.count >= 5
      ? (group.sum - group.count * bias) / (group.count + 10) : 0
    return s.base + bias + clamp(personal, -20, 20) + genre
  }
}

export function estimateTaste(books: TasteBook[], sessions: TasteSession[], ratings: ReadonlyMap<string, number>) {
  const profiles = books.map(profile)
  const byKey = new Map(profiles.map(p => [p.book.bookKey, p]))
  const byBook = new Map<string, TasteSession[]>()
  const byDay = new Map<number, number>()
  for (const s of sessions) {
    if (!Number.isFinite(s.activeSeconds) || s.activeSeconds < 60) continue
    const p = byKey.get(s.bookKey)
    // Older recordings and synced sessions lack progression. Unknown is not measured zero.
    if (s.progressionRead != null && !(Number.isFinite(s.progressionRead) && s.progressionRead > 0) &&
        !(s.wordsRead && s.wordsRead > 0) && !p?.reference && !p?.book.notes) continue
    const list = byBook.get(s.bookKey) ?? []
    list.push(s)
    byBook.set(s.bookKey, list)
    byDay.set(day(s), (byDay.get(day(s)) ?? 0) + s.activeSeconds)
  }
  // Days without any reading are deliberately absent from the calendar.
  const totals = [0], index = new Map<number, number>()
  for (const [d, seconds] of [...byDay].sort(([a], [b]) => a - b)) {
    index.set(d, index.size)
    totals.push(totals.at(-1)! + seconds)
  }
  const all = new Group(), groups = new Map<string, Group>(), data = new Map<string, Evidence>()
  for (const p of profiles) {
    const row = evidence(p, byBook.get(p.book.bookKey) ?? [], index, totals)
    if (!row) continue
    data.set(p.book.bookKey, row)
    all.add(row)
    for (const [name] of p.groups) {
      const group = groups.get(name) ?? new Group()
      group.add(row)
      groups.set(name, group)
    }
  }
  const training = new Calibration()
  const scores = new Map<string, Score>(), residuals = new Map<string, number>()
  for (const p of profiles) {
    const key = p.book.bookKey, row = data.get(key)
    if (!row) continue
    const s = score(p, row, groups, all)
    scores.set(key, s)
    const stars = ratings.get(key)
    if (stars && Number.isInteger(stars) && stars >= 1 && stars <= 5) {
      const residual = (stars - 1) * 25 - s.base
      training.include(s, residual, 1)
      residuals.set(key, residual)
    }
  }
  const estimates = new Map<string, TasteEstimate>()
  for (const {book, genre, difficulty} of profiles) {
    const key = book.bookKey, s = scores.get(key)
    if (!s) {
      estimates.set(key, {genre, difficulty, language: book.language, appreciation: null, engagement: null,
        confidence: 0, calibrationCount: training.count, reasons: ['INSUFFICIENT']})
      continue
    }
    const residual = residuals.get(key)
    if (residual !== undefined) training.include(s, residual, -1)
    if (training.count >= 6) s.reasons.push('CALIBRATED')
    estimates.set(key, {genre, difficulty, language: book.language, confidence: s.confidence, engagement: s.engagement,
      appreciation: points(training.adjust(s)), calibrationCount: training.count, reasons: s.reasons})
    if (residual !== undefined) training.include(s, residual, 1)
  }
  return estimates
}
