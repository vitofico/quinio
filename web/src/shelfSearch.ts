import type { ShelfBook } from './data'

export type Facets = {
  author?: string
  language?: string
  subject?: string
  downloaded?: boolean
  series?: string
}
export function namedAuthors(book: ShelfBook) {
  return book.authors?.length ? book.authors : book.author ? [book.author] : []
}
function normalize(text: string) {
  return text
    .toLowerCase()
    .normalize('NFD')
    .replace(/\p{M}/gu, '')
    .replace(/[^\p{L}\p{N}]+/gu, ' ')
    .trim()
}
// A single edit or adjacent swap, only for longer words. Never approximate numbers or ISBNs.
function near(term: string, word: string) {
  if (Math.abs(term.length - word.length) > 1 || /\d/.test(word)) return false
  let i = 0
  while (i < term.length && term[i] === word[i]) i++
  if (term.length !== word.length)
    return (
      term.slice(i + Number(term.length > word.length)) === word.slice(i + Number(word.length > term.length))
    )
  return (
    term.slice(i + 1) === word.slice(i + 1) ||
    (term[i] === word[i + 1] && term[i + 1] === word[i] && term.slice(i + 2) === word.slice(i + 2))
  )
}
/** The searchable words of a book. A library is searched again on every key, so each book is prepared once. */
const words = new WeakMap<ShelfBook, string>()
function wordsOf(book: ShelfBook) {
  let text = words.get(book)
  if (text === undefined) {
    text = normalize(
      [
        book.title,
        ...namedAuthors(book),
        book.series_name,
        book.language,
        book.isbn,
        book.isbn?.replace(/[- ]/g, ''),
        ...(book.subjects ?? []),
      ].join(' '),
    )
    words.set(book, text)
  }
  return text
}
export function shelfQuery(search: string) {
  const terms = normalize(search).split(' ').filter(Boolean)
  return (book: ShelfBook) => {
    if (!terms.length) return !search.trim() || book.title.includes(search.trim())
    const text = wordsOf(book)
    return terms.every(
      (term) =>
        text.includes(term) ||
        (term.length >= 5 && !/\d/.test(term) && text.split(' ').some((word) => near(term, word))),
    )
  }
}
