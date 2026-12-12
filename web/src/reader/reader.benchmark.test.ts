import { writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { expect, it } from 'vitest'
import { bookSearch } from './bookSearch'
import { type Epub } from '../books/epub'

it.skipIf(process.env.QUINIO_READER_BENCHMARK !== '1')('compares identical searches across 200 chapters', () => {
  const epub = {
    spine: Array.from({length: 200}, (_, i) => ({href: String(i)})),
    text: (href: string) => '<html xmlns="http://www.w3.org/1999/xhtml"><body><p>' +
      ('Reading café 字 chapter ' + href + ' ').repeat(100) + '</p></body></html>',
  } as unknown as Epub
  const queries = Array.from({length: 5}, (_, i) => 'chapter ' + i)
  function measure(budget?: number) {
    const search = bookSearch(epub, budget)
    const start = performance.now()
    const matches = queries.map(query => epub.spine.flatMap((_, i) => search.chapter(i, query, 1000)))
    const elapsed = performance.now() - start
    search.clear()
    return {matches, elapsed}
  }
  const cached: number[] = [], uncached: number[] = []
  let counts: number[] = []
  for (let round = 0; round < 4; round++) {
    const [warm, cold] = round % 2 ? [measure(), measure(0)] : [measure(0), measure()].reverse()
    expect(warm.matches).toEqual(cold.matches)
    counts = warm.matches.map(results => results.length)
    expect(counts.every(count => count > 0)).toBe(true)
    cached.push(warm.elapsed)
    uncached.push(cold.elapsed)
  }
  function median(samples: number[]) {
    const sorted = samples.slice().sort((a,b) => a - b)
    return (sorted[1] + sorted[2]) / 2
  }
  const metrics = {
    chapters: epub.spine.length, queries: queries.length, counts, rounds: cached.length,
    uncachedMedianMs: median(uncached), cachedMedianMs: median(cached),
  }
  writeFileSync(process.env.QUINIO_BENCHMARK_OUTPUT ?? join(tmpdir(), 'quinio-search-measurement.json'), JSON.stringify(metrics, null, 2))
  console.log('Quinio search measurement', JSON.stringify(metrics))
}, 90_000)
