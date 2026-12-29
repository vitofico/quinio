import { useEffect, useState } from 'react'

/** Blank while the app starts, so a fast start does not flash a message. */
export function Splash({ t }: { t: (key: string) => string }) {
  const [slow, setSlow] = useState(false)
  useEffect(() => {
    const timer = window.setTimeout(() => setSlow(true), 1000)
    return () => window.clearTimeout(timer)
  }, [])
  return (
    <div className="splash" aria-busy="true">
      <p role="status">{slow && t('Opening library…')}</p>
    </div>
  )
}
