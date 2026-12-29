import { Fragment, type ReactNode } from 'react'

// Comments stay plain text on the wire and in every export. Never interpret HTML or load embedded media.
const brackets: Record<string, string> = { ')': '(', ']': '[', '}': '{' }

/** The address without the punctuation of the sentence around it. Its own brackets stay. */
function trimLink(token: string) {
  let link = token
  for (;;) {
    const last = link.slice(-1), opening = brackets[last]
    const loose = opening ? link.split(last).length > link.split(opening).length : /[.,;:!?"”’»]/u.test(last)
    if (!loose) return link
    link = link.slice(0, -1)
  }
}

function inline(text: string) {
  return text.split(/(https:\/\/[^\s<>]+|\*\*[^*]+\*\*|\*[^*]+\*)/gu).map((token, i) => {
    if (!(i % 2)) return token
    if (token.startsWith('**')) return <strong key={i}>{token.slice(2, -2)}</strong>
    if (token.startsWith('*')) return <em key={i}>{token.slice(1, -1)}</em>
    const link = trimLink(token)
    if (!URL.canParse(link)) return token
    return <Fragment key={i}>
      <a href={link} target="_blank" rel="noopener noreferrer">{link}</a>{token.slice(link.length)}
    </Fragment>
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
