import { expect, it } from 'vitest'
import { languages, legacyCatalogs, translator } from './language'
import { messages } from './messages'

const slots = (text: string) => text.match(/\{[a-zA-Z0-9_]+\}/g)?.sort() ?? []

function audit(id: string, english: string, translations: string[]) {
  return Object.keys(languages).slice(1).flatMap((language, index) => {
    const value = translations[index]
    return !value?.trim() || slots(value).join() !== slots(english).join() ? [id + ' · ' + language] : []
  })
}

it('checks every registered locale and interpolation key, including older language packs', () => {
  const issues = legacyCatalogs.flatMap(group => Object.entries(group)
    .flatMap(([key, translations]) => audit(key, key, translations)))
  for (const [id, [english, ...translations]] of Object.entries(messages)) {
    issues.push(...audit(id, english, translations))
  }
  expect(issues).toEqual([])
})

it('identifies an omitted placeholder by locale and stable message ID', () => {
  expect(audit('shelf.count', '{count}', ['{count}', '{count}', 'livres', '{count}'])).toEqual(['shelf.count · fr'])
})

it('resolves translations independently of English changes and supports old copy keys', () => {
  const original = messages['shelf.next'][0]
  try {
    messages['shelf.next'][0] = 'Next in line'
    expect(translator('en')('shelf.next')).toBe('Next in line')
    expect(translator('es')('shelf.next')).toBe('Próxima lectura')
    expect(translator('es')('Remove')).toBe('Quitar')
  } finally { messages['shelf.next'][0] = original }
})
