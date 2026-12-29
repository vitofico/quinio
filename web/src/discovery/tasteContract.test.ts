// @vitest-environment node
import {expect, test} from 'vitest'
import cases from '../../../contracts/taste.v1.json'
import {bookGenre, estimateTaste} from './taste'

test('classifies subjects like Android', () => {
  for (const [subject, genre] of Object.entries(cases.genres)) expect([subject, bookGenre([subject])]).toEqual([subject, genre])
  expect(bookGenre(['Roman law', 'Roman policier'])).toBe('FICTION')
})

test('matches Android across learning thresholds', () => {
  const books = Array.from({length: 74}, (_, i) => ({
    bookKey: String(i), subjects: [i % 2 ? 'Fiction' : 'Philosophy'], language: i % 3 ? 'it' : 'fr',
    words: 32000, finished: i % 3 === 0, notes: i % 7,
  }))
  const sessions = books.flatMap((b, i) => Array.from({length: 2 + i % 5}, (_, j) => ({
    bookKey: b.bookKey, startedAt: (i * 2 + j) * 86400000, utcOffsetSeconds: 0,
    activeSeconds: 600 + 100 * (i % 13), progressionRead: 0.1,
  })))
  for (const [n, expected] of Object.entries(cases.appreciationByVotes)) {
    const votes = new Map(books.slice(1, Number(n) + 1).map((b, i) => [b.bookKey, i % 2 ? 5 : 3] as const))
    const estimates = estimateTaste(books, sessions, votes)
    const targets = cases.targets.map(i => estimates.get(String(i))!)
    expect(targets.map(s => s.engagement)).toEqual(cases.engagement)
    expect(targets.map(s => s.confidence)).toEqual(cases.confidence)
    expect(targets.map(s => s.appreciation)).toEqual(expected)
  }
})
