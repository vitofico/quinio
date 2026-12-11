import { describe, expect, it, vi } from 'vitest'
import { importBatch, ImportCancelled } from './import'

const files = () => ['good.epub', 'bad.epub', 'other.epub'].map(name => new File(['epub'], name))
describe('batch imports', () => {
  it('keeps valid files in either order and identifies a duplicate', async () => {
    for (const batch of [files(), files().reverse()]) {
      const outcomes = await importBatch(batch, async file => {
        if (file.name === 'bad.epub') throw new Error('Invalid EPUB')
        return {key: file.name, status: file.name === 'other.epub' ? 'duplicate' : 'imported'}
      })
      expect(outcomes.filter(item => item.status === 'failed').map(item => item.file.name)).toEqual(['bad.epub'])
      expect(outcomes.filter(item => item.status === 'imported' || item.status === 'duplicate')).toHaveLength(2)
    }
  })
  it.each([new ImportCancelled(), new DOMException('Full', 'QuotaExceededError')])('stops deliberately for %s and preserves unattempted files', async error => {
    const acquire = vi.fn(async () => { throw error })
    const outcomes = await importBatch(files(), acquire)
    expect(acquire).toHaveBeenCalledTimes(1)
    expect(outcomes.slice(1).map(item => item.status)).toEqual(['not-attempted', 'not-attempted'])
  })
})
