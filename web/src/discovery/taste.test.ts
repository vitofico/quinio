import { expect, it } from 'vitest'
import { sampledDifficulty } from '../reader/useReadingSession'
import { estimateTaste, type TasteBook, type TasteSession } from './taste'

const book = {bookKey:'a', subjects:['Romanzo storico'], language:'it-IT', words:50_000}
function sessions(bookKey: string, ...days: number[]): TasteSession[] {
  return days.map(d => ({bookKey, startedAt:d*86400000, utcOffsetSeconds:0, activeSeconds:1200, progressionRead:.1}))
}
const estimate = (target: TasteBook, rows: TasteSession[]) => estimateTaste([target], rows, new Map()).get('a')!

it('does not turn a preview, idle time or a single unfinished session into a rating', () => {
  const unknown = estimate(book, [])
  expect(unknown).toMatchObject({genre:'FICTION', difficulty:'light', language:'it-IT', confidence:0,
    appreciation:null, engagement:null, reasons:['INSUFFICIENT']})
  expect(estimate(book, sessions('a',1))).toEqual(unknown)
  const rows = sessions('a',1,2,3)
  expect(estimate(book, rows.map(s => ({...s, activeSeconds:59})))).toEqual(unknown)
  expect(estimate(book, rows.map(s => ({...s, progressionRead:0})))).toEqual(unknown)
  expect(estimate(book, rows.map(s => ({...s, progressionRead:undefined}))).engagement).toBe(73)
})

it('matches Android active-day and short finish fixtures, without counting holidays as interruptions', () => {
  const target = {...book, finished:true}
  expect(estimate(target, sessions('a',1))).toMatchObject({engagement:50, appreciation:55, reasons:['FINISHED']})
  const regular = estimate(target, sessions('a',1,2,3))
  expect(regular).toMatchObject({engagement:73, appreciation:73, confidence:51, reasons:['PREFERRED','CONTINUITY','FINISHED']})
  expect(estimate(target, sessions('a',1,20,99))).toEqual(regular)
  expect(estimate(target, [...sessions('a',1,20,99), ...sessions('b',2,3,4,5,6)]) .engagement).toBeLessThan(73)
  expect(estimate(book, sessions('a',1,2,3))).toMatchObject({engagement:73, appreciation:68})
  const manual = {...book, subjects:['Manuale di matematica']}
  expect(estimate({...manual, abandoned:true}, sessions('a',1,2,3))).toEqual(estimate({...manual, finished:true}, sessions('a',1,2,3)))
})

it('normalizes subject labels and uses only actual traversal for rereads', () => {
  const rows = sessions('a',1,2,3).map(s => ({...s, progressionRead:.45, wordsRead:6000}))
  const others = sessions('b',4,5,6).map(s => ({...s, wordsRead:3000}))
  const scores = estimateTaste([{...book, notes:5}, {...book, bookKey:'b', progress:1}], [...rows, ...others], new Map())
  expect(scores.get('a')?.reasons).toEqual(expect.arrayContaining(['REREADING','PACE','NOTES']))
  expect(scores.get('b')?.reasons).not.toContain('REREADING')
  expect(estimate({...book, subjects:['Non-fiction']}, []).genre).toBe('ESSAY')
  expect(estimate({...book, subjects:['Wörterbuch']}, []).genre).toBe('REFERENCE')
})

it('matches Android leave-one-out calibration thresholds and discards invalid votes', () => {
  function trained(count: number, labels: (i:number) => number) {
    const books = [...Array(count)].map((_,i) => ({...book, bookKey:String(i+1), subjects:[i%2 ? 'Science':'Fiction']}))
    const votes = new Map(books.map((b,i) => [b.bookKey, labels(i+1)]))
    books.push(book)
    return estimateTaste(books, books.flatMap(b => sessions(b.bookKey,1,2,3)), votes).get('a')!
  }
  expect(trained(5, () => 5).appreciation).toBe(50)
  expect(trained(6, () => 5)).toMatchObject({appreciation:75, engagement:50, calibrationCount:6})
  expect(trained(49, i => i%2 ? 5 : 1).appreciation).toBe(51)
  expect(trained(50, i => i%2 ? 5 : 1).appreciation).toBe(86)
  const books = Array.from({length:21},(_,i) => ({...book, bookKey:String(i), finished:i%2===0}))
  const rows = books.flatMap(b => sessions(b.bookKey,1,2,3))
  const votes = new Map(books.slice(1).map(b => [b.bookKey, b.finished ? 5 : 1]))
  const target = () => estimateTaste(books, rows, votes).get('0')!
  const original = target()
  expect(original.calibrationCount).toBe(20)
  votes.set('0', 1)
  expect(target()).toEqual(original)
  votes.set('20', 99)
  expect(target().appreciation).toBeLessThan(original.appreciation!)
  expect(target().engagement).toBe(original.engagement)
})

it('uses only sufficiently long samples for reading difficulty', () => {
  expect(sampledDifficulty('Hello.')).toBeUndefined()
  expect(sampledDifficulty(('word '.repeat(10)+'. ').repeat(16))).toBe('light')
  expect(sampledDifficulty(('prolonged '.repeat(25)+'. ').repeat(8))).toBe('advanced')
})
