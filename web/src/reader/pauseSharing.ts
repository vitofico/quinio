import type { PauseBookmark } from './preferences'
export interface PauseState { revision: number; bookmark: PauseBookmark | null }
export interface PauseSharing { enabled: boolean; baseline: PauseBookmark | null; revision: number }
export type PauseRequest = (path: string, init?: RequestInit) => Promise<Response>
export const samePause = (a: PauseBookmark | null, b: PauseBookmark | null) =>
  a === null || b === null ? a === b : a.locator === b.locator && a.note === b.note && a.passage === b.passage
export function pauseDecision(baseline: PauseBookmark | null, local: PauseBookmark | null, remote: PauseBookmark | null) {
  if (samePause(local, remote)) return 'same'
  if (samePause(local, baseline)) return 'download'
  if (samePause(remote, baseline)) return 'upload'
  return 'conflict'
}
export async function readPause(request: PauseRequest, bookId: string, signal?: AbortSignal): Promise<PauseState> {
  const response = await request('/library/v1/pause/' + encodeURIComponent(bookId), {signal})
  if (!response.ok) throw new Error('Could not sync pause note')
  return response.json()
}
export async function writePause(request: PauseRequest, bookId: string, bookmark: PauseBookmark | null, expectedRevision: number, signal?: AbortSignal): Promise<{state: PauseState; conflict: boolean}> {
  const response = await request('/library/v1/pause/' + encodeURIComponent(bookId), {
    method: 'PUT', headers: {'Content-Type': 'application/json'}, signal,
    body: JSON.stringify({bookmark, expected_revision: expectedRevision}),
  })
  if (response.status === 409) {
    const body = await response.json()
    if (body.detail === 'pause_conflict' && body.current) return {state: body.current, conflict: true}
  }
  if (!response.ok) throw new Error('Could not sync pause note')
  return {state: await response.json(), conflict: false}
}
