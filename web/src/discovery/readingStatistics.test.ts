// @vitest-environment node
import { expect, it } from 'vitest'
import { readingStatistics } from './readingStatistics'

it('groups reading by its original local time and splits midnight across days', () => {
  const stats = readingStatistics([{
    id: '1', bookId: 'a', title: 'Book A',
    startedAt: Date.UTC(2026, 0, 1, 22, 58), utcOffsetMinutes: 60, seconds: 420, words: 1400,
  }], new Date(2026, 0, 2, 12))
  expect(stats.today).toBe(300)
  expect(stats.week.at(-2)?.seconds).toBe(120)
  expect(stats.hours[23]).toBe(120)
  expect(stats.hours[0]).toBe(300)
  expect(stats.currentStreak).toBe(1)
  expect(stats.pace).toBe(200)
})

it('keeps skim time and excludes its implausible pace', () => {
  const base = {id: '1', bookId: 'a', title: 'Book A', startedAt: Date.UTC(2026, 0, 2, 12), utcOffsetMinutes: 0}
  const stats = readingStatistics([
    {...base, seconds: 300, words: 1000},
    {...base, id: '2', bookId: 'skim', seconds: 300, words: 60_000},
  ], new Date(2026, 0, 2, 12))
  expect(stats.total).toBe(600)
  expect(stats.pace).toBe(200)
})

it('clips a midnight crossing in the recorded offset, including book time, habits and pace', () => {
  const base = {id: '1', bookId: 'a', title: 'Book A', startedAt: Date.UTC(2026, 0, 1, 22, 55),
    utcOffsetMinutes: 60, seconds: 600, words: 2000}
  const stats = readingStatistics([
    base, {...base, id: '2', bookId: 'old', startedAt: Date.UTC(2025, 11, 31)},
  ], new Date(2026, 0, 8, 12), 'week')
  expect(stats.total).toBe(300)
  expect(stats.books).toHaveLength(1)
  expect(stats.books[0][1].seconds).toBe(300)
  expect(stats.hours[0]).toBe(300)
  expect(stats.hours[23]).toBe(0)
  expect(stats.pace).toBe(200)
  expect(stats.longest).toBe(3)
  expect(stats.chart.bars).toHaveLength(7)
  expect(stats.chart.bars[0].seconds).toBe(300)
  expect(stats.dailyAverage).toBe(43)
  expect(stats.activeDays).toBe(1)
})

it('bounds all-time charts even with sparse histories and excludes out-of-range sessions', () => {
  const row = {id: '1', bookId: 'a', title: 'Book A', startedAt: Date.UTC(1969, 5, 1), utcOffsetMinutes: 0, seconds: 60}
  const now = new Date(2026, 1, 28, 12)
  const stats = readingStatistics([row], now, 'all')
  expect(stats.chart.bars.length).toBeLessThanOrEqual(24)
  expect(stats.chart.unit).toBe('year')
  expect(stats.chart.bars[0].seconds).toBe(60)
  expect(stats.activeDays).toBe(1)
  const year = readingStatistics([row], now, 'year')
  expect(year.chart.bars).toHaveLength(12)
  expect(year.total).toBe(0)
  expect(year.books).toHaveLength(0)
})

it('filters skim pace before combining sessions for the same title', () => {
  const row = {bookId:'same',title:'Title',utcOffsetMinutes:0,startedAt:Date.now()}
  const stats = readingStatistics([
    {...row,id:'1',seconds:300,words:1000},
    {...row,id:'2',seconds:30,words:5000},
  ])
  expect(stats.total).toBe(330)
  expect(stats.pace).toBe(200)
})
