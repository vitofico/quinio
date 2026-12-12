import {SyncError, type Highlight} from './types'
import type { HighlightsPush, ProgressPush, Queued } from './wire'
type LibraryEdit = Extract<Queued, {kind: 'library'}>
type ProgressEdit = Extract<Queued, {kind: 'progress'}>
type HighlightEdit = Extract<Queued, {kind: 'highlight'}>
export type ReadingBatch = {kind: 'progress'; entries: ProgressEdit[]} | {kind: 'highlight'; entries: HighlightEdit[]}
function batches<T extends {value: unknown}>(entries: T[], maximum: number, bytes: number): T[][] {
  const output: T[][] = []
  let current: T[] = [], size = 0
  for (const entry of entries) {
    const count = new TextEncoder().encode(JSON.stringify(entry.value)).length
    if (current.length && (current.length >= maximum || size + count > bytes)) { output.push(current); current = []; size = 0 }
    current.push(entry); size += count
  }
  if (current.length) output.push(current)
  return output
}
/** Keep edition admission isolated; batch only independent reading mutations. */
export function pushPlan(queue: Queued[], maximum = 100, byteLimit = 512_000): {library: LibraryEdit[]; reading: ReadingBatch[]} {
  return {
    library: queue.filter((entry): entry is LibraryEdit => entry.kind === 'library'),
    reading: [
      ...batches(queue.filter((entry): entry is ProgressEdit => entry.kind === 'progress'), maximum, byteLimit).map(entries => ({kind: 'progress' as const, entries})),
      ...batches(queue.filter((entry): entry is HighlightEdit => entry.kind === 'highlight'), maximum, byteLimit).map(entries => ({kind: 'highlight' as const, entries})),
    ],
  }
}
export function progressAcknowledgements(entries: ProgressEdit[], response: ProgressPush) {
  if (response.results.length !== entries.length) throw new Error('Incomplete progress acknowledgement')
  const remaining = new Set(entries)
  return response.results.map(ack => {
    if (!ack.document || !['accepted', 'stale'].includes(ack.status) || !Number.isFinite(Date.parse(ack.server_client_updated_at))) throw new Error('Invalid progress acknowledgement')
    const entry = [...remaining].find(item => item.value.document.content_hash === ack.document.content_hash)
    if (!entry) {
      // A legacy server can resolve by metadata alone. That is not confirmation
      // that the sent edition was stored. Keep it recoverable on this device.
      const collision = [...remaining].find(item =>
        !!item.value.document.metadata_id && item.value.document.metadata_id === ack.document.metadata_id)
      if (collision) throw new SyncError(409, 'metadata_id_conflict', collision.value.document.content_hash)
      throw new Error('Unexpected progress acknowledgement')
    }
    remaining.delete(entry)
    return {entry, ack}
  })
}
export function highlightAcknowledgements(entries: HighlightEdit[], response: HighlightsPush): Array<{entry: HighlightEdit; winner: Highlight}> {
  if (response.results.length !== entries.length) throw new Error('Incomplete highlight acknowledgement')
  const remaining = new Map(entries.map(entry => [entry.value.id, entry]))
  return response.results.map(result => {
    const entry = remaining.get(result.item?.id)
    if (!entry) throw new Error('Unexpected highlight acknowledgement')
    remaining.delete(entry.value.id)
    return {entry, winner: result.item}
  })
}

/** A successful push can be stale, so its follow-up must repair from the full snapshot. */
export function progressPullPlan(savedCursor: string | undefined, stale: boolean) {
  const cursor = stale || !savedCursor ? 'start' : savedCursor
  const repair = '/sync/v1/progress?since=1970-01-01T00:00:00.000Z&cursor=start'
  return {cursor, repair, path: cursor === 'start' ? repair : '/sync/v1/progress?since=1970-01-01T00:00:00.000Z&cursor=' + encodeURIComponent(cursor)}
}
