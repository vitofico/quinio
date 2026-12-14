import { cleanup, fireEvent, render, screen } from '@testing-library/react'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { Passages } from './Passages'
import type { Highlight } from './data'
const rows: Highlight[] = [{id:'1', document:{content_hash:'edition'},locator:'{}',text:'È una frase',comment:'note',book_title:'Libro',colour:'YELLOW',created_at:1,updated_at:1}]
afterEach(cleanup)
describe('offline notebook controls', () => {
  it('supports selection and export with no AI/account service', async () => {
    render(<Passages passages={rows} books={[]} t={key => key} open={vi.fn()} report={vi.fn()} />)
    fireEvent.click(screen.getByRole('button', {name:'Select'}))
    expect(screen.queryByRole('button', {name:'Think it through'})).toBeNull()
    fireEvent.click(screen.getByRole('checkbox', {name:'Select: È una frase'}))
    fireEvent.click(screen.getByText(/^Export notebook/))
    expect((await screen.findByRole('button', {name:'Export Markdown'})).getAttribute('disabled')).toBeNull()
    expect(screen.getByRole('status').textContent).toBe('Selected: 1')
  })
  it('never exports or selects a tombstoned passage', () => {
    render(<Passages passages={[{...rows[0],deleted_at:2}]} books={[]} t={key => key} open={vi.fn()} report={vi.fn()} />)
    expect(screen.getByText('No saved passages')).toBeTruthy()
    expect(screen.queryByText('È una frase')).toBeNull()
  })
})

describe('book disclosures', () => {
  const notebook = [
    { ...rows[0], book_author: 'Ada' },
    { ...rows[0], id: '2', document: { content_hash: 'other' }, book_author: 'Leo', text: 'Second edition' },
    { ...rows[0], id: '3', text: 'Another line', comment: null },
    { ...rows[0], id: '4', deleted_at: 4 },
  ]
  function show() {
    render(<Passages passages={notebook} books={[]} t={key => key} open={vi.fn()} report={vi.fn()} />)
  }
  const button = (name: string | RegExp) => screen.getByRole('button', { name })
  const click = (name: string | RegExp) => fireEvent.click(button(name))

  it('groups interleaved rows by edition, skipping deleted passages and keeping export independent of folds', () => {
    show()
    expect(screen.queryAllByRole('article')).toHaveLength(0)
    expect(button(/Libro Ada 2 passages/).getAttribute('aria-expanded')).toBe('false')
    expect(button(/Libro Leo 1 passage/).getAttribute('aria-expanded')).toBe('false')
    expect(screen.queryByText(/^Export this book/)).toBeNull()
    click(/Libro Ada/)
    expect(screen.getAllByRole('article')).toHaveLength(2)
    expect(button(/Export this book · Libro \(2\)/)).toBeTruthy()
    click('Expand all')
    expect(screen.getAllByRole('article')).toHaveLength(3)
    click('Collapse all')
    expect(screen.queryAllByRole('article')).toHaveLength(0)
    expect(button('Export notebook (3)')).toBeTruthy()
  })

  it('shows only matches, reopens on refinement and restores prior disclosures when cleared', () => {
    show()
    click(/Libro Ada/)
    const search = (value: string) => fireEvent.change(screen.getByRole('searchbox'), { target: { value } })
    search('note')
    expect(screen.getAllByRole('article')).toHaveLength(2)
    expect(screen.queryByText('Another line')).toBeNull()
    click('Collapse all')
    search('note second')
    expect(screen.getByText('Second edition')).toBeTruthy()
    expect(button('Export notebook (1)')).toBeTruthy()
    click('Show all passages')
    expect(button(/Libro Ada/).getAttribute('aria-expanded')).toBe('true')
    expect(button(/Libro Leo/).getAttribute('aria-expanded')).toBe('false')
  })

  it('keeps the selection visible in the folded row and restores checked boxes', () => {
    show()
    click('Select')
    click(/Libro Ada/)
    fireEvent.click(screen.getByRole('checkbox', { name: 'Select: Another line' }))
    click(/Libro Ada/)
    expect(button(/Libro Ada 2 passages Selected: 1/)).toBeTruthy()
    expect(button('Export notebook (1)')).toBeTruthy()
    click(/Libro Ada/)
    expect((screen.getByRole('checkbox', { name: 'Select: Another line' }) as HTMLInputElement).checked).toBe(true)
  })
})
