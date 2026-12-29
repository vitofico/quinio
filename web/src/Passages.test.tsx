import 'fake-indexeddb/auto'
import { act, cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { Passages } from './Passages'
import { openReplica, type Highlight, type Replica } from './data'
const rows: Highlight[] = [{id:'1', document:{content_hash:'edition'},locator:'{}',text:'È una frase',comment:'note',book_title:'Libro',colour:'YELLOW',created_at:1,updated_at:1}]
afterEach(cleanup)
describe('offline notebook controls', () => {
  it('supports selection and export with no AI/account service', async () => {
    render(<Passages passages={rows} books={[]} t={key => key} open={vi.fn()} report={vi.fn()} />)
    expect(screen.getByRole('heading', { name: 'Notebook', level: 1 })).toBeTruthy()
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

  it('restores folds per library, including bulk actions, without persisting search folds', async () => {
    const id = crypto.randomUUID()
    const first = await openReplica(id)
    const second = await openReplica(crypto.randomUUID())
    const reopened = await openReplica(id)
    const props = { passages: notebook, books: [], t: (key: string) => key, open: vi.fn(), report: vi.fn() }
    try {
      const view = render(<Passages {...props} storage={first} />)
      click('Expand all')
      click(/Libro Ada/)
      fireEvent.change(screen.getByRole('searchbox'), { target: { value: 'note' } })
      click('Collapse all')
      click('Show all passages')
      view.rerender(<Passages {...props} storage={second} />)
      expect(screen.queryAllByRole('article')).toHaveLength(0)
      click(/Libro Ada/)
      view.unmount()
      render(<Passages {...props} storage={reopened} />)
      await screen.findByText('Second edition')
      expect(screen.queryByText('Another line')).toBeNull()
      expect(props.report).not.toHaveBeenCalled()
    } finally {
      first.close()
      second.close()
      reopened.close()
    }
  })

  it('keeps early clicks while restoring untouched books from a slow read', async () => {
    let finish!: (value: Record<string, boolean>) => void
    const saved = new Promise<Record<string, boolean>>(resolve => { finish = resolve })
    const storage = {
      getPreference: () => saved,
      updatePreference: vi.fn(async () => ({})),
    } as unknown as Replica
    render(<Passages storage={storage} passages={notebook} books={[]} t={key => key} open={vi.fn()} report={vi.fn()} />)
    click(/Libro Ada/)
    await act(async () => finish({ edition: false, other: true }))
    expect(screen.getAllByRole('article')).toHaveLength(3)
    expect(storage.updatePreference).toHaveBeenCalledTimes(1)
  })

  it('remains usable when preference storage fails', async () => {
    const report = vi.fn()
    const storage = {
      getPreference: async () => { throw new Error('unavailable') },
      updatePreference: async () => { throw new Error('unavailable') },
    } as unknown as Replica
    render(<Passages storage={storage} passages={notebook} books={[]} t={key => key} open={vi.fn()} report={report} />)
    click(/Libro Ada/)
    await waitFor(() => expect(report).toHaveBeenCalledTimes(2))
    expect(screen.getByText('Another line')).toBeTruthy()
  })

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

  it('selects only visible search results per book and preserves other choices through export', () => {
    show()
    click('Export notebook (3)')
    click('Expand all')
    const bulk = () => screen.getAllByRole('checkbox', { name: 'Select all shown passages in this book' }) as HTMLInputElement[]
    fireEvent.click(bulk()[1])
    expect(button('Export notebook (1)')).toBeTruthy()
    fireEvent.change(screen.getByRole('searchbox'), { target: { value: 'note' } })
    fireEvent.click(bulk()[0])
    expect(button('Export notebook (2)')).toBeTruthy()
    click('Show all passages')
    expect(bulk()[0].indeterminate).toBe(true)
    expect(bulk()[1].checked).toBe(true)
    fireEvent.click(bulk()[0])
    expect(button('Export notebook (3)')).toBeTruthy()
    fireEvent.click(bulk()[0])
    expect(button('Export notebook (1)')).toBeTruthy()
    fireEvent.click(bulk()[1])
    expect(button('Export notebook (0)')).toBeTruthy()
    expect(button('Export Markdown').hasAttribute('disabled')).toBe(true)
    expect(screen.queryByRole('button', { name: 'Think it through' })).toBeNull()
  })

  it('offers bulk selection for a single book export without enabling unselected exports', () => {
    show()
    click('Expand all')
    click('Export this book · Libro (2)')
    fireEvent.click(screen.getByRole('checkbox', { name: 'Select all shown passages in this book' }))
    expect(button('Export notebook (2)')).toBeTruthy()
    expect(button('Export this book · Libro (0)')).toBeTruthy()
    click('Cancel')
    expect(screen.queryAllByRole('checkbox')).toHaveLength(0)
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

describe('long and copied passages', () => {
  const show = (passages: Highlight[], report = vi.fn()) => {
    render(<Passages passages={passages} books={[]} t={key => key} open={vi.fn()} report={report} />)
    return report
  }

  it('puts a broad search on the page in steps and still counts every match', () => {
    show(Array.from({ length: 2000 }, (_, i) => ({ ...rows[0], id: String(i), text: 'Line ' + i })))
    fireEvent.change(screen.getByRole('searchbox'), { target: { value: 'line' } })
    expect(document.querySelectorAll('article')).toHaveLength(50)
    expect(screen.getByText('2000 passages')).toBeTruthy()
    const more = () => screen.getByRole('button', { name: 'Show more · Libro' })
    expect(more().textContent).toBe('Show more (1950)')
    fireEvent.click(more())
    expect(document.querySelectorAll('article')).toHaveLength(100)
    fireEvent.change(screen.getByRole('searchbox'), { target: { value: 'lin' } })
    expect(document.querySelectorAll('article')).toHaveLength(50)
  })

  it('confirms a copied quote and explains a refused clipboard', async () => {
    const writeText = vi.fn(async () => {})
    Object.defineProperty(navigator, 'clipboard', { configurable: true, value: { writeText } })
    try {
      const report = show([rows[0]])
      fireEvent.click(screen.getByRole('button', { name: /^Copy as quote/ }))
      expect((await screen.findByRole('button', { name: /^Copied\./ })).textContent).toBe('Copied.')
      expect(document.querySelector('[aria-live=polite]')!.textContent).toBe('Copied.')
      expect(writeText).toHaveBeenCalledWith('È una frase — Libro')
      expect(report).not.toHaveBeenCalled()
      await screen.findByRole('button', { name: /^Copy as quote/ }, { timeout: 3000 })
      writeText.mockRejectedValueOnce(new DOMException('denied', 'NotAllowedError'))
      fireEvent.click(screen.getByRole('button', { name: /^Copy as quote/ }))
      await waitFor(() => expect(report).toHaveBeenCalledWith('Could not copy the quote.'))
    } finally { Reflect.deleteProperty(navigator, 'clipboard') }
  })
})
