import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react'
import { afterEach, expect, it, vi } from 'vitest'
import type { Epub } from '../books/epub'
import { Appearance } from './Appearance'
import { defaults } from './preferences'
import { pageTap, PastTerms, readingTime, readTools, SelectionLookup, units } from './ReadingTools'

afterEach(cleanup)

it('distinguishes physical tap preferences from default RTL navigation', () => {
  expect(pageTap(20, 100, 'Standard', true)).toBe(1)
  expect(pageTap(20, 100, 'Standard', false)).toBe(-1)
  expect(pageTap(10, 100, 'Left-handed', false)).toBe(1)
  expect(pageTap(90, 100, 'Right-handed', true)).toBe(1)
  expect(pageTap(50, 100, 'Left-handed', true)).toBe(0)
  expect(pageTap(10, 100, 'Disabled', true)).toBe(0)
})

it('counts local text units, accounts for current chapter progress and omits incomplete estimates', () => {
  expect(units('Luce e città 東京')).toBe(5)
  expect(readingTime([200, 320, 600], 1, .5, 200)).toEqual({chapter: 1, total: 4})
  expect(readingTime([200, -1], 0, .5, 200)).toEqual({chapter: 1, total: undefined})
  expect(readingTime([0], 0, .5, 200)).toBeUndefined()
})

it('sanitizes stored controls and typography presets', () => {
  const values = readTools(JSON.parse('{"footer":"foo","taps":true,"pace":-1,"saved":[{},{"name":"mine","settings":{"size":40}}]}'))
  expect(values).toEqual({...readTools(), saved: [{name:'mine', settings: expect.objectContaining({size: defaults.size})}]})
})

it('shows names only from the verified past and never requests later chapters', async () => {
  const text = vi.fn(() => '<html xmlns="http://www.w3.org/1999/xhtml"><body><p>Helena Helena</p></body></html>')
  const epub = {spine: [{href:'one'},{href:'two'},{href:'three'}], text} as unknown as Epub
  const choose = vi.fn()
  render(<PastTerms epub={epub} boundary={{index:1, prefix:'Marta Marta'}} choose={choose} t={x => x} />)
  fireEvent.click(await screen.findByText('Marta'))
  expect(choose).toHaveBeenCalledWith('Marta')
  expect(screen.getByText('Helena')).toBeDefined()
  expect(text.mock.calls).toEqual([['one']])
})

it('requires choosing an external provider before showing a bounded, encoded, no-referrer link', () => {
  render(<SelectionLookup quote={'The river & rain? ' + 'Å'.repeat(400)} lang="it" past={vi.fn()} t={x => x} />)
  expect(document.querySelector('a')).toBeNull()
  fireEvent.click(screen.getByText('Look up selection'))
  fireEvent.click(screen.getByText('Google Translate'))
  const link = screen.getByRole('link') as HTMLAnchorElement
  const params = new URL(link.href).searchParams
  expect(params.get('text')).toBe('The river & rain? ' + 'Å'.repeat(282))
  expect(params.get('tl')).toBe('it')
  expect(link.rel).toContain('noreferrer')
})

it('offers live preview, named presets and fine-grained paragraph controls', async () => {
  const update = vi.fn(), apply = vi.fn(), change = vi.fn()
  const props = {tools: readTools(), update, apply, change, lang:'en', edition:false, setEdition:vi.fn(), zoom:1, setZoom:vi.fn()}
  const renderSample = (size:number) => <Appearance {...props} preferences={{...defaults, size}} />
  const view = render(renderSample(18))
  expect(screen.getByText('The valley filled with light.').parentElement?.style.fontSize).toBe('18px')
  view.rerender(renderSample(23))
  expect(screen.getByText('The valley filled with light.').parentElement?.style.fontSize).toBe('23px')
  fireEvent.click(screen.getByText('Reading presets'))
  fireEvent.click(screen.getByText('Bedtime'))
  expect(apply).toHaveBeenCalledWith(expect.objectContaining({palette:'midnight'}))
  fireEvent.change(screen.getByLabelText('Preset name'), {target:{value:'Winter'}})
  fireEvent.click(screen.getByText('Save preset'))
  expect(update).toHaveBeenCalledWith({saved:[{name:'Winter',settings:{...defaults, size:23}}]})
  fireEvent.click(screen.getByText('Paragraphs'))
  fireEvent.change(screen.getByLabelText('Paragraph spacing'), {target:{value:'1.25'}})
  await waitFor(() => expect(change).toHaveBeenCalledWith({paragraphSpacing:1.25}))
})
