import { useEffect, useRef } from 'react'
import type { Epub } from '../books/epub'
import { chapterSearchText } from './publication'
import type { ReadingRecording, ReadingSession, Replica } from '../data'

const minimum = 30_000
const idleAfter = 180_000
const chapterWords = new WeakMap<HTMLElement, number>()
const eastAsianCharacters = /[\p{Script=Han}\p{Script=Hiragana}\p{Script=Katakana}]/gu

/** An estimate from one reflowable chapter, spread across the views it occupies. */
export function wordsInView(doc: Document, views: number): number | undefined {
  if (doc.documentElement.hasAttribute('data-quire-fixed')) return
  let count = chapterWords.get(doc.body)
  if (count === undefined) {
    const text = doc.body.innerText || doc.body.textContent || ''
    const characters = text.match(eastAsianCharacters)?.length ?? 0
    const otherWords = text.replace(eastAsianCharacters, ' ').match(/[\p{L}\p{N}]+/gu)?.length ?? 0
    count = characters + otherWords
    chapterWords.set(doc.body, count)
  }
  return count ? count / views : undefined
}

// Same bounded proxy as Android. Persist a band only, never the book text.
export function sampledDifficulty(sample: string): ReadingSession['difficulty'] {
  const words = sample.match(/\p{L}+/gu) ?? []
  const sentences = sample.match(/[.!?…]+/g)?.length ?? 0
  if (words.length < 150 || sentences < 3) return
  const band = (n: number, low: number, high: number) => n <= low ? -1 : n >= high ? 1 : 0
  const score = band(words.length / sentences, 13, 22) +
    band(words.filter(w => w.length >= 8).length / words.length, .12, .24)
  return score > 0 ? 'advanced' : score < 0 ? 'light' : 'standard'
}

function sampleBook(epub: Epub) {
  try {
    const indices = new Set([Math.floor(epub.spine.length / 3), Math.floor(epub.spine.length / 2)])
    return sampledDifficulty([...indices].map(i => chapterSearchText(epub, epub.spine[i].href).slice(0, 6000)).join(' '))
  } catch { return undefined }
}

type Activity = (estimate?: () => number | undefined, forwardFraction?: number) => void

export function useReadingSession(storage: Replica, bookId: string, title: string, ready: boolean, epub: Epub): Activity {
  const activity = useRef<Activity | undefined>(undefined)
  useEffect(() => {
    if (!ready) return
    let recording: ReadingRecording | undefined
    let session: { row: ReadingSession; start: number; lastActivity: number } | undefined
    let released = false
    let difficulty: ReadingSession['difficulty']

    function start(now = performance.now()) {
      if (session || !recording?.enabled || document.hidden) return
      const date = new Date()
      session = {start: now, lastActivity: now, row: {
        id: crypto.randomUUID(), bookId, title, startedAt: date.getTime(),
        utcOffsetMinutes: -date.getTimezoneOffset(), seconds: 0, progressionRead: 0, difficulty,
      }}
    }

    function save(now: number, final: boolean) {
      if (!session || !recording) return
      const idle = now - session.lastActivity >= idleAfter
      // Leave a short checkpoint for abruptly closed tabs. A page turn or a
      // normal exit includes the intervening time while the reader was active.
      const end = idle || !final ? Math.min(now, session.lastActivity + minimum) : now
      const seconds = Math.floor((end - session.start) / 1000)
      if (seconds >= minimum / 1000) {
        void storage.saveReadingSession({...session.row, seconds}, recording.generation).catch(() => {})
      }
      if (final || idle) session = undefined
    }

    const finish = () => save(performance.now(), true)
    const visibility = () => document.hidden ? finish() : start()
    void storage.readReadingRecording().then(value => {
      if (released) return
      recording = value
      if (value.enabled) difficulty = sampleBook(epub)
      start()
    }).catch(() => {})
    activity.current = (estimate, forwardFraction) => {
      if (document.hidden) return
      const now = performance.now()
      if (session && now - session.lastActivity >= idleAfter) save(now, true)
      start(now)
      if (!session) return
      session.lastActivity = now
      if (forwardFraction) session.row.progressionRead = (session.row.progressionRead ?? 0) + forwardFraction
      const words = estimate?.()
      if (words !== undefined) session.row.words = (session.row.words ?? 0) + words
    }
    const timer = window.setInterval(() => save(performance.now(), false), minimum)
    document.addEventListener('visibilitychange', visibility)
    window.addEventListener('pagehide', finish)
    window.addEventListener('pageshow', visibility)
    return () => {
      released = true
      activity.current = undefined
      clearInterval(timer)
      document.removeEventListener('visibilitychange', visibility)
      window.removeEventListener('pagehide', finish)
      window.removeEventListener('pageshow', visibility)
      finish()
    }
  }, [storage, bookId, title, ready, epub])
  return (...args) => activity.current?.(...args)
}
