import { afterEach, describe, expect, it, vi } from 'vitest'
import { cleanup, fireEvent, render, screen } from '@testing-library/react'
import { Catalog } from './Catalog'

const root = (body: string) => `<feed xmlns="http://www.w3.org/2005/Atom" xmlns:opds="http://opds-spec.org/2010/catalog">
  <title>Books</title>${body}</feed>`

const entry = (title: string) => `<entry><title>${title}</title>
  <link rel="http://opds-spec.org/acquisition" type="application/epub+zip" href="/book.epub"/></entry>`

afterEach(cleanup)

describe('catalog filters', () => {
  it('uses the catalog’s own facet groups and follows their links', async () => {
    const url = 'https://catalog.example/opds'
    const facet = (label: string, query: string, active: boolean) =>
      `<link rel="http://opds-spec.org/facet" title="${label}" href="?${query}" opds:facetGroup="Genre"
        ${active ? 'opds:activeFacet="true"' : ''}/>`
    const request = vi.fn(async (href: string) => {
      const filtered = new URL(href).searchParams.has('mystery')
      return new Response(root(facet('All genres', 'all', !filtered) +
        facet('Mystery', 'mystery', filtered) + entry(filtered ? 'A mystery' : 'Every book')))
    })
    render(<Catalog url={url} request={request} onAcquire={async () => undefined} />)
    const genre = await screen.findByRole('combobox', { name: 'Genre' }) as HTMLSelectElement
    fireEvent.change(genre, { target: { value: '1' } })
    await screen.findByRole('button', { name: 'A mystery' })
    expect(request.mock.calls.map(([href]) => href)).toEqual([url, url + '?mystery'])
    expect(genre.selectedOptions[0].textContent).toBe('Mystery')
    expect(screen.queryByRole('combobox', { name: 'Language' })).toBeNull()
  })

  it('browses and searches Italian Gutenberg books across pages and can clear the filter', async () => {
    const url = 'https://www.gutenberg.org/ebooks.opds/'
    const request = vi.fn(async (href: string) => {
      const search = new URL(href).searchParams
      const query = search.get('query')
      const next = query === 'l.it' && !search.has('start_index')
        ? '<link rel="next" href="?query=l.it&amp;start_index=26"/>' : ''
      return new Response(root(next + entry(search.has('start_index') ? 'Second page' : query ?? 'All books')))
    })
    render(<Catalog url={url} request={request} onAcquire={async () => undefined} />)
    await screen.findByRole('button', { name: 'All books' })
    const language = screen.getByRole('combobox', { name: 'Language' }) as HTMLSelectElement
    const italian = screen.getByRole('option', { name: 'Italian' }) as HTMLOptionElement
    fireEvent.change(language, { target: { value: italian.value } })
    await screen.findByRole('button', { name: 'l.it' })
    fireEvent.click(screen.getByRole('button', { name: 'Next page' }))
    await screen.findByRole('button', { name: 'Second page' })
    expect(language.selectedOptions[0].textContent).toBe('Italian')
    fireEvent.change(screen.getByRole('searchbox'), { target: { value: 'Dante' } })
    fireEvent.click(screen.getByRole('button', { name: 'Search' }))
    await screen.findByRole('button', { name: 'l.it Dante' })
    fireEvent.change(language, { target: { value: '0' } })
    await screen.findByRole('button', { name: 'Dante' })
    expect(request.mock.calls.map(([href]) => new URL(href).searchParams.get('query')))
      .toEqual([null, 'l.it', 'l.it', 'l.it Dante', 'Dante'])
  })
})

describe('catalog reading handoff', () => {
  it('offers Read now after acquisition and restores its exact feed and selected book on return', async () => {
    const url = 'https://catalog.example/opds'
    const request = vi.fn(async (href: string) => href.endsWith('.epub')
      ? new Response(new Uint8Array([80, 75, 3, 4])) : new Response(root(entry('Chosen'))))
    const session = {}
    const read = vi.fn()
    const props = {url, request, session, onRead: read, onAcquire: async () => 'book-key'}
    const {unmount} = render(<Catalog {...props} />)
    fireEvent.click(await screen.findByRole('button', {name: 'Chosen'}))
    fireEvent.click(screen.getByRole('button', {name: 'Download EPUB'}))
    fireEvent.click(await screen.findByRole('link', {name: 'Read now'}))
    expect(read).toHaveBeenCalledWith('book-key')
    unmount()
    render(<Catalog {...props} />)
    await screen.findByRole('heading', {name: 'Chosen'})
    expect(screen.getByRole('link', {name: 'Read now'}).getAttribute('href')).toBe('#/read/book-key')
    expect(request).toHaveBeenCalledTimes(2)
  })
})
