import { act, cleanup, renderHook, waitFor } from '@testing-library/react'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { useHostingConsent } from './useHostingConsent'
import type { Replica } from '../data'

afterEach(cleanup)
function library() {
  let on = false
  return {getPreference: vi.fn(async () => on), setPreference: vi.fn(async (_key: string, value: boolean) => { on = value })} as unknown as Replica
}
describe('account upload consent', () => {
  it('only enables changes after opening and reading the active account', async () => {
    const storage = library(), report = vi.fn()
    let answer!: (value: boolean) => void
    vi.spyOn(storage, 'getPreference').mockImplementation(() => new Promise(resolve => { answer = resolve }) as never)
    const {result, rerender} = renderHook((current: Replica | null) => useHostingConsent(current, report),
      {initialProps: null as Replica | null})
    expect(result.current[2]).toBe(false)
    rerender(storage)
    expect(result.current[2]).toBe(false)
    await act(async () => answer(true))
    expect(result.current[2]).toBe(true)
    expect(result.current[0]).toBe(true)
    rerender(null)
    expect(result.current[2]).toBe(false)
    expect(result.current[0]).toBe(false)
  })
  it('starts each account off and restores only that account choice', async () => {
    localStorage.setItem('quire-ui:keep-on-server', 'on')
    const a = library(), b = library(), report = vi.fn()
    const {result, rerender} = renderHook(({storage}) => useHostingConsent(storage, report), {initialProps: {storage: a}})
    expect(result.current[0]).toBe(false)
    await act(() => result.current[1](true))
    rerender({storage: b})
    expect(result.current[0]).toBe(false)
    await waitFor(() => expect(b.getPreference).toHaveBeenCalled())
    rerender({storage: a})
    await waitFor(() => expect(result.current[0]).toBe(true))
  })
  it('does not let a delayed startup read undo a fresh toggle', async () => {
    let answer!: (value: boolean) => void
    const storage = library()
    vi.spyOn(storage, 'getPreference').mockImplementation(() => new Promise(resolve => { answer = resolve }) as never)
    const report = vi.fn()
    const {result} = renderHook(() => useHostingConsent(storage, report))
    await act(() => result.current[1](true))
    await act(async () => answer(false))
    expect(result.current[0]).toBe(true)
  })
})
