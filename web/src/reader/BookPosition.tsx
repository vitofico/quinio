import type { Epub } from '../books/epub'
import { chapterSearchText } from './publication'
import { useEffect, useRef, useState } from 'react'
import type { navigation } from './navigation'

interface Props {
  epub: Epub
  label?: string
  progress: number
  navigationIndex: ReturnType<typeof navigation>
  rtl: boolean
  t: (key: string) => string
  onSeek: (index: number, fraction: number) => void
}

export function BookPosition({epub, label, progress, navigationIndex, rtl, t, onSeek}: Props) {
  const pointer = useRef<number | null>(null)
  const [preview, setPreview] = useState<number | null>(null)
  const percent = preview ?? Math.round(progress * 100)
  const { count, chapterAt } = navigationIndex
  const chapter = (value: number) => Math.min(count - 1, Math.floor(value * count / 100))
  const index = chapterAt(chapter(percent))
  const [excerpt, setExcerpt] = useState('')
  const previewIndex = preview == null ? -1 : index
  useEffect(() => {
    setExcerpt('')
    if (previewIndex < 0) return
    const timer = window.setTimeout(() => {
      try { setExcerpt(chapterSearchText(epub, epub.spine[previewIndex].href).trim().slice(0, 150)) }
      catch { /* Still show the chapter title and distance. */ }
    }, 180)
    return () => clearTimeout(timer)
  }, [epub, previewIndex])
  const distance = percent - Math.round(progress * 100)
  const where = (navigationIndex.sections.get(index)?.[0]?.title || t('Chapter') + ' ' + (index + 1)) + ' · ' + percent + '%'
  // Set while a move made with the keyboard waits for the reader to pause.
  const settle = useRef<number | undefined>(undefined)
  const latest = useRef(commit)
  latest.current = commit
  useEffect(() => () => clearTimeout(settle.current), [])
  function commit(value: number) {
    cancel()
    const target = chapter(value)
    onSeek(chapterAt(target), value * count / 100 - target)
  }
  function cancel() {
    clearTimeout(settle.current)
    settle.current = undefined
    pointer.current = null
    setPreview(null)
  }
  /** Leaving the slider, or Enter, takes a keyboard move at once. */
  function finish() {
    if (settle.current !== undefined && preview !== null) commit(preview)
    else cancel()
  }
  return <>
    <input type="range" aria-label={t('Book position')} dir={rtl ? 'rtl' : 'ltr'}
      min="0" max="100" step="1" value={percent} title={percent + '%'} aria-valuetext={where}
      onPointerDown={event => {
        clearTimeout(settle.current)
        settle.current = undefined
        pointer.current = event.pointerId
        event.currentTarget.setPointerCapture?.(event.pointerId)
      }}
      onChange={event => {
        const value = +event.target.value
        setPreview(value)
        if (pointer.current !== null) return
        // Each key moves one percent, often within the same page: only where the reader stops is worth opening.
        clearTimeout(settle.current)
        settle.current = window.setTimeout(() => latest.current(value), 500)
      }}
      onPointerUp={event => {
        if (pointer.current === event.pointerId) {
          if (preview === null) cancel()
          else commit(preview)
        }
      }}
      onPointerCancel={cancel} onLostPointerCapture={cancel} onBlur={finish}
      onKeyDown={event => {
        if (event.key === 'Escape') cancel()
        else if (event.key === 'Enter') finish()
      }} />
    {label !== '' && <span className="qr-progress-text" title={label}>{label ?? percent + '%'}</span>}
    {preview !== null && <output className="qr-seek-preview" aria-live="off">
      {where} ({distance > 0 ? '+' : ''}{distance}%)
      {excerpt && <small>{excerpt}</small>}
    </output>}
  </>
}
