import type { Epub } from '../books/epub'

function normalizedHref(href: string) {
  const path = href.split('#', 1)[0].replace(/^\/+|^\.\//g, '')
  try { return decodeURIComponent(path) } catch { return path }
}

/** Keep original resource indexes for locators, including for auxiliary content. */
export function spineNavigation(epub: Epub) {
  const byHref = new Map<string, number>()
  const linear = new Set<number>()
  const ordinal: number[] = []
  epub.spine.forEach((chapter, i) => {
    const key = normalizedHref(chapter.href)
    if (!byHref.has(key)) byHref.set(key, i)
    ordinal.push(linear.size)
    if (chapter.linear !== false) linear.add(i)
  })
  const resource = (href: string) => byHref.get(normalizedHref(href)) ?? -1
  function adjacent(current: number, step: number) {
    for (let i = current + step; i >= 0 && i < epub.spine.length; i += step) {
      if (!linear.size || linear.has(i)) return i
    }
    return -1
  }
  const first = adjacent(-1, 1)
  const last = adjacent(epub.spine.length, -1)
  const indexes = Array.from(linear)
  const chapterAt = (position: number) => indexes[position] ?? position
  const count = linear.size || epub.spine.length
  const isLinear = (index: number) => !linear.size || linear.has(index)
  function progression(index: number, fraction: number) {
    const before = linear.size ? ordinal[index] : index
    return (before + (isLinear(index) ? fraction : 0)) / count
  }
  return { resource, adjacent, first, last, count, isLinear, progression, chapterAt }
}
