import { useEffect, useRef, useState } from 'react'
import type { Highlight } from './data'
import { bookFile } from './books/download'

const palettes = {
  Paper: ['#f9f0e2', '#30261e', '#93582e'],
  Sage: ['#e1ebdf', '#193b32', '#356148'],
  Midnight: ['#172c40', '#f7eedc', '#9fd8cb'],
}

function wrap(ctx: CanvasRenderingContext2D, text: string) {
  const lines: string[] = []
  for (const paragraph of text.split('\n')) {
    let line = ''
    for (const word of paragraph.split(/\s+/u)) {
      if (line && ctx.measureText(line + ' ' + word).width > 900) {
        lines.push(line)
        line = ''
      }
      if (ctx.measureText(word).width <= 900) line += (line ? ' ' : '') + word
      else for (const char of word) {
        if (ctx.measureText(line + char).width > 900) {
          lines.push(line)
          line = ''
        }
        line += char
      }
    }
    lines.push(line)
  }
  return lines
}

export function QuoteCard({item, t}: {item: Highlight; t: (key:string) => string}) {
  const [theme, setTheme] = useState<keyof typeof palettes>('Paper')
  const [valid, setValid] = useState(false)
  const canvas = useRef<HTMLCanvasElement>(null)
  useEffect(() => {
    const node = canvas.current
    const ctx = node?.getContext('2d')
    const source = [item.book_title, item.book_author].filter(Boolean).join(' — ')
    if (!node || !ctx || item.text.length + source.length > 3000) return setValid(false)
    const [paper, ink, accent] = palettes[theme]
    const size = item.text.length > 350 ? 40 : item.text.length > 150 ? 50 : 64
    ctx.font = size + 'px Georgia, serif'
    const quote = wrap(ctx, item.text)
    ctx.font = '32px Georgia, serif'
    const credit = wrap(ctx, source)
    const height = 300 + quote.length * size * 1.36 + credit.length * 45
    if (height > 3200) return setValid(false)
    node.height = Math.max(1080, Math.ceil(height))
    ctx.fillStyle = paper
    ctx.fillRect(0, 0, node.width, node.height)
    ctx.fillStyle = accent
    ctx.font = '150px Georgia, serif'
    ctx.fillText('“', 82, 155)
    ctx.fillStyle = ink
    ctx.font = size + 'px Georgia, serif'
    let y = (node.height - height) / 2 + 160 + size
    for (const line of quote) {
      ctx.fillText(line, 90, y)
      y += size * 1.36
    }
    ctx.fillStyle = accent
    ctx.font = '32px Georgia, serif'
    y += 36
    for (const line of credit) {
      ctx.fillText(line, 90, y)
      y += 45
    }
    setValid(true)
  }, [theme, item])
  function download() {
    const link = document.createElement('a')
    link.href = canvas.current!.toDataURL('image/png')
    link.download = bookFile(item.book_title, ' - ' + t('Quotation card') + '.png', 'quinio.png')
    link.click()
  }
  return <section className="notebook-card">
    <div className="actions">
      {Object.keys(palettes).map(name => <button key={name} aria-pressed={name === theme}
        onClick={() => setTheme(name as keyof typeof palettes)}>{t(name)}</button>)}
    </div>
    <canvas hidden={!valid} ref={canvas} width="1080" aria-label={t('Quotation card')} />
    {valid ? <button onClick={download}>{t('Download PNG')}</button> :
      <p>{t('Card unavailable. Try a shorter passage.')}</p>}
  </section>
}
