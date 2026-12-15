import type { ReactNode } from 'react'

// Comments stay plain text on the wire and in every export. Never interpret HTML or load embedded media.
function inline(text: string) {
  return text.split(/(https:\/\/[^\s<>]+|\*\*[^*]+\*\*|\*[^*]+\*)/gu).map((token, i) => {
    if (!(i % 2)) return token
    if (token.startsWith('**')) return <strong key={i}>{token.slice(2, -2)}</strong>
    if (token.startsWith('*')) return <em key={i}>{token.slice(1, -1)}</em>
    if (!URL.canParse(token)) return token
    return <a key={i} href={token} target="_blank" rel="noopener noreferrer">{token}</a>
  })
}

export function FormattedNote({text}: {text: string}) {
  if (!/\*|^- |https:\/\//mu.test(text)) return <p style={{whiteSpace:'pre-wrap'}}>{text}</p>
  const blocks: ReactNode[] = []
  let bullets: ReactNode[] = []
  for (const [i, line] of text.split('\n').entries()) {
    if (line.startsWith('- ')) bullets.push(<li key={i}>{inline(line.slice(2))}</li>)
    else {
      if (bullets.length) blocks.push(<ul key={'list' + i}>{bullets}</ul>)
      bullets = []
      blocks.push(<div key={i}>{inline(line)}{!line && <br />}</div>)
    }
  }
  if (bullets.length) blocks.push(<ul key="last">{bullets}</ul>)
  return <div style={{overflowWrap:'anywhere'}}>{blocks}</div>
}
