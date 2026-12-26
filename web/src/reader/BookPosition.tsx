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
  function commit(value: number) {
    pointer.current = null
    setPreview(null)
    const target = chapter(value)
    onSeek(chapterAt(target), value * count / 100 - target)
  }
  function cancel() {
    pointer.current = null
    setPreview(null)
  }
  return <>
    <input type="range" aria-label={t('Book position')} dir={rtl ? 'rtl' : 'ltr'}
      min="0" max="100" step="1" value={percent} title={percent + '%'}
      onPointerDown={event => {
        pointer.current = event.pointerId
        event.currentTarget.setPointerCapture?.(event.pointerId)
      }}
      onChange={event => {
        if (pointer.current === null) commit(+event.target.value)
        else setPreview(+event.target.value)
      }}
      onPointerUp={event => {
        if (pointer.current === event.pointerId) {
          if (preview === null) cancel()
          else commit(preview)
        }
      }}
      onPointerCancel={cancel} onLostPointerCapture={cancel} onBlur={cancel}
      onKeyDown={event => { if (event.key === 'Escape') cancel() }} />
    {label !== '' && <span className="qr-progress-text" title={label}>{label ?? percent + '%'}</span>}
    {preview !== null && <output className="qr-seek-preview">
      {navigationIndex.sections.get(index)?.[0]?.title || t('Chapter') + ' ' + (index + 1)} · {percent}% ({distance > 0 ? '+' : ''}{distance}%)
      {excerpt && <small>{excerpt}</small>}
    </output>}
  </>
}
