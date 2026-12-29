import { useEffect } from 'react'

export const canStayAwake = () => 'wakeLock' in navigator

/** Keeps the screen on while `on` and the page is visible: the browser drops the lock each time it is hidden. */
export function useStayAwake(on: boolean) {
  useEffect(() => {
    if (!on || !canStayAwake()) return
    let lock: WakeLockSentinel | undefined
    let live = true
    const held = () => lock && !lock.released
    const hold = () => {
      if (document.visibilityState !== 'visible' || held()) return
      navigator.wakeLock.request('screen').then(next => {
        if (live && !held()) lock = next
        else void next.release()
      }).catch(() => { /* Refused, on a low battery for example: the screen dims as usual. */ })
    }
    hold()
    document.addEventListener('visibilitychange', hold)
    return () => {
      live = false
      document.removeEventListener('visibilitychange', hold)
      void lock?.release()
    }
  }, [on])
}
