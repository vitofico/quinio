import { useEffect, useState } from 'react'

/** Whether the app opens without a network, and whether a newer version waits for its tabs to close. */
export function useOfflineStatus() {
  const [status, setStatus] = useState({ ready: false, update: false })
  useEffect(() => {
    let mounted = true
    const worker = navigator.serviceWorker
    const read = () => {
      void worker?.getRegistration().then((registration) => {
        if (mounted) setStatus({ ready: !!registration?.active, update: !!registration?.waiting })
      }, () => undefined)
    }
    read()
    window.addEventListener('quire-offline-status', read)
    worker?.addEventListener('controllerchange', read)
    return () => {
      mounted = false
      window.removeEventListener('quire-offline-status', read)
      worker?.removeEventListener('controllerchange', read)
    }
  }, [])
  return status
}
