// @vitest-environment node
import { afterEach, describe, expect, it, vi } from 'vitest'
import { pageDirection, positionCapture } from './positionCapture'
afterEach(() => vi.useRealTimers())
describe('position capture lifecycle', () => {
  it('flushes the last page before the debounce fires and never reports it twice', () => {
    vi.useFakeTimers()
    const capture = positionCapture()
    const old = vi.fn(), latest = vi.fn()
    capture.schedule(old)
    capture.schedule(latest)
    capture.flush()
    vi.runAllTimers()
    expect(old).not.toHaveBeenCalled()
    expect(latest).toHaveBeenCalledTimes(1)
  })
  it('cancels a refinement before a temporary navigation', () => {
    vi.useFakeTimers()
    const capture = positionCapture(), save = vi.fn()
    capture.schedule(save)
    capture.cancel()
    capture.flush()
    vi.runAllTimers()
    expect(save).not.toHaveBeenCalled()
  })
  it('honors spine direction independently of text, retaining the chapter fallback', () => {
    expect(pageDirection('rtl', 'ltr')).toBe(true)
    expect(pageDirection('ltr', 'rtl')).toBe(false)
    expect(pageDirection(undefined, 'rtl')).toBe(true)
    expect(pageDirection(undefined, undefined)).toBe(false)
  })
})
