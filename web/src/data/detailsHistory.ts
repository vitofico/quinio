import type { BookDetails, DetailsFields, TidiedField } from './types'

export const detailFields = ['title', 'authors', 'series_name', 'series_index', 'description', 'subjects', 'language', 'isbn', 'year', 'publisher'] as const
const group = (field: keyof DetailsFields): TidiedField | undefined => field === 'series_name' || field === 'series_index' ? 'series' :
  ['title', 'authors', 'description'].includes(field) ? field as TidiedField : undefined
const same = (a: unknown, b: unknown) => JSON.stringify(a ?? null) === JSON.stringify(b ?? null)
export function detailsSignature(details?: BookDetails) {
  return JSON.stringify([details?.answer?.book, details?.answer?.cover, details?.cover_url, details?.original ?? false,
    details?.accepted, details?.cover_choice])
}
export function changedDetails(before?: BookDetails, after?: BookDetails) {
  return detailFields.filter(field => !same(before?.answer ? before.answer.book[field] : after?.basis?.[field], after?.answer?.book[field]))
}

/** Undo each unchanged field, preserving every field edited after this history entry. */
export function rollbackDetailsFields(current: BookDetails, before: BookDetails | undefined, after: BookDetails): BookDetails {
  if (detailsSignature(current) === detailsSignature(after)) return before ?? {attempted_at: Date.now(), original: true}
  if (!current.answer || current.original !== after.original) return current
  const answer = {...current.answer, book: {...current.answer.book}, origins: {...current.answer.origins}}
  const accepted = new Set(current.accepted ?? ['title', 'authors', 'series', 'description'])
  // Name and position have one acceptance flag. Undo them together or keep the later edit.
  const seriesChanged = !same(current.answer.book.series_name, after.answer?.book.series_name)
    || !same(current.answer.book.series_index, after.answer?.book.series_index)
  for (const field of detailFields) {
    const task = group(field)
    if (task === 'series' && seriesChanged) continue
    if (!same(current.answer.book[field], after.answer?.book[field]) ||
      (task && (current.accepted?.includes(task) ?? true) !== (after.accepted?.includes(task) ?? true))) continue
    const value = before?.answer ? before.answer.book[field] : current.basis?.[field]
    if (value !== undefined) Object.assign(answer.book, {[field]: value})
    answer.origins[field] = before?.answer?.origins[field] ?? 'file'
    if (task && (before?.original || (before?.accepted && !before.accepted.includes(task)) || !before?.answer)) accepted.delete(task)
  }
  return {...current, answer, accepted: [...accepted] as TidiedField[]}
}
