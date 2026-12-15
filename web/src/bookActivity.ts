import { useEffect, useState } from 'react'
import type { Progress, ReadingSession, Replica } from './data'

const empty: ReadingSession[] = []

/** Keep account switches and history resets from flashing the previous history. */
export function useLocalSessions(storage?: Replica | null, cutoff = 0): ReadingSession[] {
  const [history, setHistory] = useState<{ storage: Replica; cutoff: number; sessions: ReadingSession[] }>()
  useEffect(() => {
    if (!storage) return
    const replica = storage
    let generation = 0
    function load() {
      const current = ++generation
      void replica.readingStatistics().then(([recording, rows]) => {
        if (current === generation) setHistory({ storage: replica, cutoff, sessions: recording.enabled
          ? rows.filter(row => row.startedAt > cutoff) : empty })
      }).catch(() => { if (current === generation) setHistory(undefined) })
    }
    load()
    const unsubscribe = replica.subscribeReading(load)
    return () => { generation++; unsubscribe() }
  }, [storage, cutoff])
  return history && history.storage === storage && history.cutoff === cutoff ? history.sessions : empty
}

/** Use measured forward reading only. A seek or the byte length of an EPUB cannot give a pace. */
export function remainingMinutes(key: string, progress?: Progress, sessions: readonly ReadingSession[] = []) {
  if (!progress || progress.document.content_hash !== key || progress.finished_at || progress.abandoned_at ||
    !(progress.percent > 0 && progress.percent < 1)) return
  let seconds = 0, fraction = 0
  for (const row of sessions) {
    if (row.bookId !== key || !row.progressionRead || !(row.seconds >= 30 && row.progressionRead > 0 &&
      row.progressionRead <= 1 && Number.isFinite(row.seconds))) continue
    seconds += row.seconds
    fraction += row.progressionRead
  }
  if (seconds < 120 || fraction < 0.01) return
  return Math.ceil((1 - progress.percent) * seconds / (fraction * 60))
}
