import {act, cleanup, renderHook, waitFor} from '@testing-library/react'
import {afterEach, expect, it, vi} from 'vitest'
import {openReplica, type Replica} from './data'
import {empty, useReplica} from './useReplica'

vi.mock('./data', () => ({openReplica: vi.fn()}))

function database() {
  return {
    close: vi.fn(),
    snapshot: vi.fn(async () => empty),
    subscribe: vi.fn(() => () => {}),
    sync: vi.fn(async () => {}),
    syncCovers: vi.fn(async () => {}),
  } as unknown as Replica
}

afterEach(() => {
  cleanup()
  vi.restoreAllMocks()
  vi.useRealTimers()
})

it('rejects canceled imports and closes a late database after changing accounts', async () => {
  const report = vi.fn(), old = database(), current = database()
  let resolve!: (db: Replica) => void
  vi.mocked(openReplica).mockReturnValueOnce(new Promise(done => {resolve = done})).mockResolvedValueOnce(current)
  const {result, rerender} = renderHook(name => useReplica(name, undefined, report, false), {initialProps:'previous'})
  const first = result.current.storage()
  rerender('active')
  await expect(first).rejects.toMatchObject({name:'AbortError'})
  await act(async () => { resolve(old); await expect(result.current.storage()).resolves.toBe(current) })
  expect(old.close).toHaveBeenCalledOnce()
  expect(result.current.replica).toBe(current)
  expect(report).not.toHaveBeenCalled()
})

it('reports a failed storage open and rejects pending imports', async () => {
  const report = vi.fn()
  vi.mocked(openReplica).mockRejectedValueOnce(new Error('unavailable'))
  const {result} = renderHook(() => useReplica('guest', undefined, report, false))
  await act(async () => { await expect(result.current.storage()).rejects.toThrow('Storage is unavailable.') })
  expect(result.current.unavailable).toBe(true)
  expect(report).toHaveBeenCalledOnce()
})

it('polls covers only while visible on a cover-bearing route and refreshes on return', async () => {
  const report = vi.fn(), request = vi.fn(), store = database()
  vi.mocked(openReplica).mockResolvedValueOnce(store)
  vi.spyOn(document, 'visibilityState', 'get').mockReturnValue('visible')
  const {result,rerender} = renderHook(visible => useReplica('account', request, report, true, visible), {initialProps:false})
  await waitFor(() => expect(result.current.replica).toBe(store))
  vi.useFakeTimers()
  await vi.advanceTimersByTimeAsync(120_000)
  expect(store.syncCovers).not.toHaveBeenCalled()
  rerender(true)
  expect(store.syncCovers).toHaveBeenCalledOnce()
  await vi.advanceTimersByTimeAsync(60_000)
  expect(store.syncCovers).toHaveBeenCalledTimes(2)
  rerender(false)
  await vi.advanceTimersByTimeAsync(120_000)
  expect(store.syncCovers).toHaveBeenCalledTimes(2)
})

it('tells the reader once that sync fails, in plain words, and takes it back when sync works again', async () => {
  const report = vi.fn(), request = vi.fn(), store = database()
  const offline = 'Quinio could not reach the server to sync. Your changes are kept in this browser.'
  vi.mocked(store.sync).mockRejectedValueOnce(new TypeError('Failed to fetch'))
    .mockRejectedValueOnce(new DOMException('Sync timed out', 'TimeoutError'))
  vi.mocked(openReplica).mockResolvedValueOnce(store)
  const {result} = renderHook(() => useReplica('account', request, report, true))
  await waitFor(() => expect(result.current.syncStatus.failed).toBe(true))
  for (const attempt of [2, 3]) {
    await act(async () => { window.dispatchEvent(new Event('online')) })
    await waitFor(() => expect(store.sync).toHaveBeenCalledTimes(attempt))
    await waitFor(() => expect(result.current.busy).toBe(false))
  }
  expect(result.current.syncStatus.failed).toBe(false)
  expect(report.mock.calls).toEqual([[offline], ['', offline]])
})
