import type { Replica, ReplicaSnapshot } from '../data'
import { discoveryJson, jsonBody, type DiscoveryRequest } from './api'

export type Rating = {book_key: string; stars: number | null; updated_at: number}
type Ratings = {enabled: boolean; rows: Rating[]; pending: string[]; acknowledged?: string[]}
const preference = 'book-ratings-v1'
const initial: Ratings = {enabled: false, rows: [], pending: []}

function valid(row: Rating) {
  return typeof row.book_key === 'string' && !!row.book_key.trim() && !row.book_key.includes('\0') &&
    [...row.book_key].length <= 256 && Number.isSafeInteger(row.updated_at) && row.updated_at >= 0 &&
    (row.stars === null || (Number.isInteger(row.stars) && row.stars >= 1 && row.stars <= 5))
}

// An explicit clear wins a timestamp tie, then the higher rating. The same
// order is applied on Android and the server, including to pending edits.
function wins(a: Rating, b: Rating) {
  return a.updated_at === b.updated_at ? (a.stars ?? 6) >= (b.stars ?? 6) : a.updated_at > b.updated_at
}

export function mergeRatings(local: Ratings, remote: Rating[]): Ratings {
  const rows = new Map(local.rows.map(row => [row.book_key, row]))
  const pending = new Set(local.pending)
  const acknowledged = new Set(local.acknowledged)
  for (const row of remote) {
    if (!valid(row)) throw new Error('Invalid rating')
    acknowledged.add(row.book_key)
    const old = rows.get(row.book_key)
    if (!old || wins(row, old)) {
      rows.set(row.book_key, row)
      pending.delete(row.book_key)
    }
  }
  return {...local, rows: [...rows.values()], pending: [...pending], acknowledged: [...acknowledged]}
}

export async function readRatings(store: Replica) {
  return await store.getPreference<Ratings>(preference) ?? initial
}

export function enableRatingSync(store: Replica, enabled: boolean) {
  return store.updatePreference<Ratings>(preference, (value = initial) => ({...value, enabled}))
}

export function rateBook(store: Replica, key: string, stars: number | null, now = Date.now()) {
  return store.updatePreference<Ratings>(preference, (value = initial) => {
    const rows = new Map(value.rows.map(row => [row.book_key, row]))
    const old = rows.get(key)
    const row = {book_key: key, stars, updated_at: Math.max(now, (old?.updated_at ?? -1) + 1)}
    if (!valid(row)) throw new Error('Invalid rating')
    if (old?.stars === stars) return value
    rows.set(key, row)
    return {...value, rows: [...rows.values()], pending: [...new Set([...value.pending, key])]}
  })
}

// Only previously admitted library identities can cross the account boundary.
// This excludes browser-only editions even after their local file is removed.
export function admittedKeys(snapshot: ReplicaSnapshot) {
  return snapshot.books.filter(book => book.synced && !book.localOnly && !book.editionConflict).map(book => book.key)
}

// Removing a book must not strand an explicit clear of a previously shared
// rating. Only a prior server response can establish this exception.
function admittedRows(snapshot: ReplicaSnapshot, value: Ratings) {
  const keys = new Set(admittedKeys(snapshot))
  const present = new Set(snapshot.books.map(b => b.key))
  const known = new Set(value.acknowledged)
  return (row: Rating) => keys.has(row.book_key) || (row.stars === null && known.has(row.book_key) &&
    !present.has(row.book_key) && !snapshot.isolatedEditions?.has(row.book_key))
}

/** Only explicit stars and tombstones cross the network. A missed acknowledgment stays pending. */
export async function syncRatings(store: Replica, request: DiscoveryRequest, signal: AbortSignal) {
  let value = await readRatings(store)
  if (!value.enabled) return value
  const allowed = admittedRows(await store.snapshot(), value)
  const pending = new Set(value.pending)
  const changes = value.rows.filter(row => pending.has(row.book_key) && allowed(row))
  // An empty batch pulls changes when all local rows are already acknowledged.
  for (let start = 0; start < Math.max(1, changes.length); start += 100) {
    const eligible = start ? admittedRows(await store.snapshot(), value) : allowed
    value = await readRatings(store)
    if (!value.enabled) break
    signal.throwIfAborted()
    const batch = changes.slice(start, start + 100).filter(eligible)
    const result = await discoveryJson<{ratings: Rating[]}>(request, '/library/v1/book-ratings',
      jsonBody('POST', {ratings: batch}, signal))
    signal.throwIfAborted()
    if (!Array.isArray(result.ratings)) throw new Error('Missing ratings')
    const returned = new Map(result.ratings.map(row => [row.book_key, row]))
    for (const row of batch) {
      const match = returned.get(row.book_key)
      if (!match || !wins(match, row)) throw new Error('Missing rating acknowledgment')
    }
    // A user could have kept an edition local while this request was in flight.
    const stillShared = admittedRows(await store.snapshot(), value)
    value = await store.updatePreference<Ratings>(preference, (current = initial) => {
      signal.throwIfAborted()
      return current.enabled ? mergeRatings(current, result.ratings.filter(stillShared)) : current
    })
  }
  return value
}
