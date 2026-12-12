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
