// @vitest-environment node
import { expect, it } from 'vitest'
import { filterReadingHistory } from './ReadingHistoryRemoval'
import type { ReadingSession } from '../data'

it('previews just a selected title and inclusive local date range', () => {
  const session = (id: string, bookId: string, date: string) => ({id, bookId, title: bookId, startedAt: new Date(date).getTime(), seconds: 60, utcOffsetMinutes: 0}) satisfies ReadingSession
  const rows = [session('a', 'one', '2026-12-10T12:00:00'), session('b', 'one', '2026-12-11T12:00:00'), session('c', 'two', '2026-12-10T12:00:00')]
  expect(filterReadingHistory(rows, 'one', '2026-12-10', '2026-12-10').map(row => row.id)).toEqual(['a'])
  expect(filterReadingHistory(rows, '', '', '')).toEqual(rows)
})

it('filters using the original day even across the international date line', () => {
  const session = {id:'1', bookId:'1', title:'A', seconds:30, utcOffsetMinutes:840, startedAt:Date.parse('2026-12-10T18:00Z')}
  expect(filterReadingHistory([session], '', '', '2026-12-10')).toEqual([])
  expect(filterReadingHistory([session], '', '2026-12-11', '2026-12-11')).toEqual([session])
})
