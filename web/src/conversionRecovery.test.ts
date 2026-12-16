// @vitest-environment node
import { expect, it } from 'vitest'
import examples from '../../contracts/conversion-recovery.v1.json'
import { recoveryAction } from './conversionRecovery'

it('follows the same versioned recovery examples as Android', () => {
  expect(examples.version).toBe(1)
  for (const sequence of examples.sequences) {
    for (const [state, imported, expected] of sequence.events) {
      expect(recoveryAction(String(state), Boolean(imported)), sequence.name).toBe(expected)
    }
    expect(sequence.events.filter(event => event[2] === 'import').length).toBeLessThanOrEqual(1)
  }
})
