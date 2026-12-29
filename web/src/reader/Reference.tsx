import { useState } from 'react'
import { mountChapter } from './publication'
import type { Epub } from '../books/epub'

const selector = 'p,h1,h2,h3,h4,h5,h6,li,blockquote,pre,dt,dd'

export function referenceBlocks(doc: Document) {
  return Array.from(doc.body.querySelectorAll(selector)).filter(node =>
    node.textContent?.trim() && !node.querySelector(selector) && !node.closest('[hidden],[aria-hidden="true"]'))
}

export function readingReference(epub: Epub, index: number, doc: Document, range?: Range) {
  const hash = epub.identity.content_hash
  const linear = epub.spine.filter(item => item.linear !== false).indexOf(epub.spine[index])
  if (linear < 0) return ''
  const blocks = referenceBlocks(doc)
  let block = blocks.findIndex(element => !!range && element.contains(range.startContainer))
  if (block === -1) block = blocks.findIndex(element => Array.from(element.getClientRects()).some(rect =>
    rect.bottom > 0 && rect.top < doc.documentElement.clientHeight && rect.right > 0 && rect.left < doc.documentElement.clientWidth))
  if (block === -1 || !/^[a-f\d]{12}/i.test(hash)) return ''
  return 'Q1-' + hash.slice(0, 12).toLowerCase() + '-' + (linear + 1) + '-' + (block + 1)
}

export function resolveReference(epub: Epub, raw: string) {
  const parts = /^Q1-([a-f\d]{12})-([1-9]\d*)-([1-9]\d*)$/i.exec(raw.trim())
  if (!parts) return
  if (parts[1].toLowerCase() !== epub.identity.content_hash.slice(0, 12).toLowerCase()) return 'other'
  const resource = epub.spine.filter(item => item.linear !== false)[Number(parts[2]) - 1]
  if (!resource) return
  const index = epub.spine.indexOf(resource)
  const block = Number(parts[3]) - 1
  const chapter = epub.spine[index]
  if (!chapter) return
  const doc = document.implementation.createHTMLDocument('')
  const release = mountChapter(doc, epub, chapter.href, false)
  try {
    if (referenceBlocks(doc)[block]) return {index, block}
  } finally { release() }
}

interface Props {
  epub: Epub
  current: () => string
  jump: (index: number, block: number) => void
  t: (key: string) => string
}

export function Reference({epub, current, jump, t}: Props) {
  const [input, setInput] = useState('')
  const [code, setCode] = useState('')
  const [notice, setNotice] = useState('')
  async function copy() {
    const value = current()
    setCode(value)
    if (!value) { setNotice(t('Reference unavailable')); return }
    try {
      await navigator.clipboard.writeText(value)
      setNotice(t('Reference copied'))
    } catch { setNotice(t('Reference unavailable')) }
  }
  return <details>
    <summary>{t('Reading reference')}</summary>
    <div className="qr-fields">
      <button type="button" onClick={() => void copy()}>{t('Copy reference')}</button>
      {code && <code>{code}</code>}
      <form className="qr-fields" onSubmit={event => {
        event.preventDefault()
        try {
          const result = resolveReference(epub, input)
          if (result === 'other') setNotice(t('This reference belongs to a different edition.'))
          else if (result) jump(result.index, result.block)
          else setNotice(t('Reference unavailable'))
        } catch { setNotice(t('Reference unavailable')) }
      }}>
        <label>{t('Reading reference')}<input value={input} placeholder="Q1-…-1-1" maxLength={60} enterKeyHint="go"
          onChange={event => { setInput(event.target.value); setNotice('') }} /></label>
        <button type="submit" disabled={!input.trim()}>{t('Open reference')}</button>
      </form>
      {notice && <p role="status">{notice}</p>}
    </div>
  </details>
}
