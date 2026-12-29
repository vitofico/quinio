import { expect, it } from 'vitest'
import { languages, legacyCatalogs, translator } from './language'
import { fileSize, preferredLanguage } from './locales'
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

import ts from 'typescript'
import { readerStrings } from './reader/strings'

it('resolves literal and conditional translation calls in the corresponding catalog', () => {
  const sources = import.meta.glob(['./**/*.tsx', './**/*.ts', '!./**/*.test.*'], {query: '?raw', eager:true, import:'default'}) as Record<string, string>
  const known = new Set([...Object.keys(messages), ...legacyCatalogs.flatMap(group => Object.keys(group))])
  const issues: string[] = []
  for (const [file, text] of Object.entries(sources)) {
    const source = ts.createSourceFile(file, text, ts.ScriptTarget.Latest)
    function check(node: ts.Expression) {
      if (ts.isConditionalExpression(node)) { check(node.whenTrue); check(node.whenFalse); return }
      if (!ts.isStringLiteralLike(node) || !node.text) return
      if (file.startsWith('./reader/')) {
        if (['de','es','it','fr'].some(lang => readerStrings(lang)(node.text) !== node.text)) return
      } else if (known.has(node.text)) return
      issues.push(file + ':' + (source.getLineAndCharacterOfPosition(node.getStart(source)).line + 1) + ' ' + node.text)
    }
    function visit(node: ts.Node) {
      if (ts.isCallExpression(node) && ts.isIdentifier(node.expression)) {
        const arg = node.expression.text === 't' ? node.arguments[0] :
          node.expression.text === 'interpolate' ? node.arguments[1] : undefined
        if (arg) check(arg)
      }
      ts.forEachChild(node, visit)
    }
    visit(source)
  }
  expect(issues).toEqual([])
})

it('starts in the first language of the browser that Quinio speaks', () => {
  expect(preferredLanguage(['ca', 'es-ES', 'en'])).toBe('es')
  expect(preferredLanguage(['IT'])).toBe('it')
  expect(preferredLanguage(['ja'])).toBe('en')
})

it('shows sizes in the units and the number format a reader expects', () => {
  expect(fileSize(0, 'en')).toBe('0 kB')
  expect(fileSize(120, 'en')).toBe('1 kB')
  expect(fileSize(820_000, 'en')).toBe('820 kB')
  expect(fileSize(1_234_567, 'en')).toBe('1.2 MB')
  expect(fileSize(1_234_567, 'de')).toBe('1,2 MB')
  expect(fileSize(1_073_741_824, 'en')).toBe('1.1 GB')
})
