import { afterEach, describe, expect, it, vi } from 'vitest'
import { act, cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { Catalog } from './Catalog'
import type { Replica } from '../data'
import { useTransfers } from './transfers'

const root = (body: string) => `<feed xmlns="http://www.w3.org/2005/Atom" xmlns:opds="http://opds-spec.org/2010/catalog">
  <title>Books</title>${body}</feed>`

const entry = (title: string) => `<entry><title>${title}</title>
  <link rel="http://opds-spec.org/acquisition" type="application/epub+zip" href="/book.epub"/></entry>`

afterEach(() => {
  cleanup()
  vi.useRealTimers()
  vi.unstubAllGlobals()
})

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

const book = (title: string) => `<entry><title>${title}</title>
  <link rel="http://opds-spec.org/acquisition" type="application/epub+zip" href="/${title}.epub"/>
  <link rel="http://opds-spec.org/image" type="image/png" href="/${title}.png"/></entry>`
const home = 'https://catalog.example/opds'
const signalOf = (init?: RequestInit) => new Promise<never>((_, reject) =>
  init?.signal?.addEventListener('abort', () => reject(init.signal!.reason)))
const epub = new Uint8Array([80, 75, 3, 4])

describe('catalog page loads', () => {
  /** A catalog whose next page never answers until `works` is set. */
  function stalling() {
    const state = {works: false}
    const request = vi.fn(async (href: string, init?: RequestInit) => {
      if (!href.endsWith('?2')) return new Response(root('<link rel="next" href="?2"/>' + entry('First')))
      return state.works ? new Response(root(entry('Second'))) : signalOf(init)
    })
    return {state, request}
  }

  it('gives up on a silent catalog and offers the same page again', async () => {
    const {state, request} = stalling()
    render(<Catalog url={home} request={request} onAcquire={async () => undefined} />)
    await screen.findByRole('button', {name: 'First'})
    vi.useFakeTimers()
    fireEvent.click(screen.getByRole('button', {name: 'Next page'}))
    await act(() => vi.advanceTimersByTimeAsync(11_000))
    expect(screen.queryByRole('button', {name: 'Retry'})).toBeNull()
    await act(() => vi.advanceTimersByTimeAsync(1_000))
    vi.useRealTimers()
    expect(screen.getByRole('alert').textContent).toBe('The catalog took too long to answer.')
    expect(screen.getByRole<HTMLButtonElement>('button', {name: 'First'}).disabled).toBe(false)
    state.works = true
    fireEvent.click(screen.getByRole('button', {name: 'Retry'}))
    await screen.findByRole('button', {name: 'Second'})
    expect(screen.queryByRole('alert')).toBeNull()
    expect(screen.getByRole('button', {name: 'Back'})).toBeTruthy()
  })

  it('stops waiting when asked, and keeps the page it had', async () => {
    const {request} = stalling()
    render(<Catalog url={home} request={request} onAcquire={async () => undefined} />)
    await screen.findByRole('button', {name: 'First'})
    fireEvent.click(screen.getByRole('button', {name: 'Next page'}))
    expect(screen.getByRole<HTMLButtonElement>('button', {name: 'First'}).disabled).toBe(true)
    fireEvent.click(screen.getByRole('button', {name: 'Cancel'}))
    expect(screen.getByRole<HTMLButtonElement>('button', {name: 'First'}).disabled).toBe(false)
    await act(async () => {})
    expect(screen.queryByRole('alert')).toBeNull()
    expect(screen.queryByRole('button', {name: 'Retry'})).toBeNull()
  })

  it('starts a new page at its heading and returns to the place it was left at', async () => {
    const {state, request} = stalling()
    state.works = true
    const scrollTo = vi.fn()
    vi.stubGlobal('scrollTo', scrollTo)
    render(<Catalog url={home} request={request} onAcquire={async () => undefined} />)
    await screen.findByRole('button', {name: 'First'})
    // The first page opens by itself, so it leaves the focus alone.
    expect(document.activeElement).toBe(document.body)
    vi.stubGlobal('scrollY', 900)
    fireEvent.click(screen.getByRole('button', {name: 'Next page'}))
    await screen.findByRole('button', {name: 'Second'})
    expect(document.activeElement).toBe(screen.getByRole('heading', {level: 1}))
    expect(scrollTo.mock.lastCall).toEqual([0, 0])
    fireEvent.click(screen.getByRole('button', {name: 'Back'}))
    expect(document.activeElement).toBe(screen.getByRole('heading', {level: 1}))
    expect(scrollTo.mock.lastCall).toEqual([0, 900])
  })

  it('says in the form that the sign-in was refused', async () => {
    const request = vi.fn(async () => new Response('', {status: 401}))
    const signIn = vi.fn(async () => { throw new Error('The catalog requires valid credentials') })
    render(<Catalog url={home} request={request} signInCatalog={signIn} onAcquire={async () => undefined} />)
    const password = await screen.findByLabelText('Catalog password')
    expect(screen.queryByRole('alert')).toBeNull()
    for (let attempt = 1; attempt <= 2; attempt++) {
      fireEvent.submit(password.closest('form')!)
      await waitFor(() => expect(signIn).toHaveBeenCalledTimes(attempt))
      const alert = await within(password.closest('form')!).findByRole('alert')
      expect(password.getAttribute('aria-describedby')).toBe(alert.id)
      expect(document.activeElement).toBe(password)
      password.blur()
    }
  })
})

describe('catalog books', () => {
  it('returns to the book whose details were closed, without fetching its covers again', async () => {
    vi.stubGlobal('scrollTo', vi.fn())
    vi.stubGlobal('URL', Object.assign(URL, {createObjectURL: () => 'blob:cover', revokeObjectURL: () => {}}))
    const request = vi.fn(async (href: string) => href.endsWith('.png')
      ? new Response('cover', {headers: {'content-type': 'image/png'}})
      : new Response(root(book('One') + book('Two') + book('Three'))))
    const {container} = render(<Catalog url={home} request={request} onAcquire={async () => undefined} />)
    await screen.findByRole('button', {name: 'Three'})
    const shown = (count: number) => waitFor(() => expect(container.querySelectorAll('img')).toHaveLength(count))
    await shown(3)
    for (let visit = 0; visit < 2; visit++) {
      vi.stubGlobal('scrollY', 700)
      fireEvent.click(screen.getByRole('button', {name: 'Three'}))
      await shown(1)
      fireEvent.click(screen.getByRole('button', {name: 'Close details'}))
      expect(document.activeElement).toBe(screen.getByRole('button', {name: 'Three'}))
      expect(vi.mocked(window.scrollTo).mock.lastCall).toEqual([0, 700])
      await shown(3)
    }
    expect(request.mock.calls.filter(([href]) => href.endsWith('.png'))).toHaveLength(3)
  })

  it('asks for a cover once it is about to be seen', async () => {
    const watched: {element: Element; show: () => void}[] = []
    vi.stubGlobal('IntersectionObserver', class {
      constructor(private seen: (entries: {isIntersecting: boolean}[]) => void) {}
      observe(element: Element) { watched.push({element, show: () => this.seen([{isIntersecting: true}])}) }
      disconnect() {}
    })
    const request = vi.fn(async (href: string) => href.endsWith('.png')
      ? new Response('', {status: 404}) : new Response(root(book('One') + book('Two'))))
    render(<Catalog url={home} request={request} onAcquire={async () => undefined} />)
    const second = await screen.findByRole('button', {name: 'Two'})
    const covers = () => request.mock.calls.map(([href]) => href).filter(href => href.endsWith('.png'))
    expect(covers()).toEqual([])
    act(() => watched.find(({element}) => second.contains(element))!.show())
    await waitFor(() => expect(covers()).toEqual(['https://catalog.example/Two.png']))
  })
})

describe('catalog downloads', () => {
  /** A catalog with one book whose bytes the test sends. */
  function slow(size?: number) {
    let body!: ReadableStreamDefaultController<Uint8Array>
    const request = vi.fn(async (href: string, init?: RequestInit) => {
      if (!href.endsWith('.epub')) return new Response(root(entry('Chosen')))
      const stream = new ReadableStream<Uint8Array>({start(controller) {
        body = controller
        init?.signal?.addEventListener('abort', () => controller.error(init.signal!.reason))
      }})
      return new Response(stream, {headers: size ? {'content-length': String(size)} : {}})
    })
    return {request, send: (bytes: Uint8Array) => act(async () => body.enqueue(bytes)), end: () => act(async () => body.close())}
  }

  it('shows how far a download is and stops it when asked', async () => {
    const {request, send} = slow(8)
    const onAcquire = vi.fn(async () => 'key')
    render(<Catalog url={home} request={request} onAcquire={onAcquire} />)
    fireEvent.click(await screen.findByRole('button', {name: 'Chosen'}))
    fireEvent.click(screen.getByRole('button', {name: 'Download EPUB'}))
    await act(async () => {})
    await send(epub)
    const download = await screen.findByRole<HTMLButtonElement>('button', {name: 'Downloading… 50%'})
    expect(download.disabled).toBe(true)
    fireEvent.click(screen.getByRole('button', {name: 'Cancel'}))
    await waitFor(() => expect(download.textContent).toBe('Download EPUB'))
    expect(download.disabled).toBe(false)
    expect(document.activeElement).toBe(download)
    expect(screen.queryByRole('button', {name: 'Cancel'})).toBeNull()
    expect(screen.queryByRole('alert')).toBeNull()
    expect(onAcquire).not.toHaveBeenCalled()
  })

  it('finishes a download after the reader left the page, but not after the catalog changed', async () => {
    const replica = {getPreference: async () => undefined, setPreference: async () => {}} as unknown as Replica
    function Transfers() {
      const {items} = useTransfers(replica)
      return <output>{Object.values(items).map(item => `${item.title} ${item.busy ? 'busy' : item.key}`).join()}</output>
    }
    render(<Transfers />)
    const {request, send, end} = slow()
    const onAcquire = vi.fn(async () => 'key')
    const props = {request, onAcquire, queueReplica: replica}
    const left = render(<Catalog url={home} {...props} />)
    fireEvent.click(await screen.findByRole('button', {name: 'Chosen'}))
    fireEvent.click(screen.getByRole('button', {name: 'Download EPUB'}))
    await act(async () => {})
    left.unmount()
    expect(screen.getByRole('status').textContent).toBe('Chosen busy')
    await send(epub)
    await end()
    await waitFor(() => expect(screen.getByRole('status').textContent).toBe('Chosen key'))
    expect(onAcquire).toHaveBeenCalledTimes(1)

    const changed = render(<Catalog url={home} {...props} />)
    fireEvent.click(await screen.findByRole('button', {name: 'Chosen'}))
    fireEvent.click(screen.getByRole('button', {name: 'Download EPUB'}))
    await act(async () => {})
    changed.rerender(<Catalog url={home + '/other'} {...props} />)
    await waitFor(() => expect(screen.getAllByRole('status')[0].textContent).toBe(''))
    expect(onAcquire).toHaveBeenCalledTimes(1)
  })
})
