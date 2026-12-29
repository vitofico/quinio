import { cleanup, render, screen } from '@testing-library/react'
import { afterEach, describe, expect, it } from 'vitest'
import { BookDetails } from './BookDetails'
import type { DetailsAnswer, ShelfBook } from './data'
import { fireEvent, waitFor } from '@testing-library/react'
import { vi } from 'vitest'
import { bookConnections } from './BookConnections'
import { remainingMinutes } from './bookActivity'
import type { Highlight, Progress, ReadingSession, Replica, ReplicaSnapshot } from './data'
import { measuredPace } from './BookDuration'

afterEach(cleanup)

function show(description: string) {
  const answer = {
    key: 'k', cached: false, tidy: 'done', cover: { source: null, generated: false },
    book: {
      title: 'Dune', authors: [], series_name: null, series_index: null, description: 'A desert planet.',
      subjects: [], language: null, isbn: null, year: null, publisher: null,
    },
    origins: { title: 'file', description },
  } as unknown as DetailsAnswer
  const book: ShelfBook = {
    key: 'b', title: 'Dune', hasDownload: true, synced: false, localOnly: true, details: { attempted_at: 0, answer },
  }
  render(<BookDetails book={book} t={(key) => key} actions={null} back={null} />)
  return screen.getByText('A desert planet.', { exact: false }).querySelector('.origin')?.textContent
}

describe('where a description came from', () => {
  it('follows the server: cleaned, written, or an origin this client does not know', () => {
    expect(show('ai')).toBe('Tidied by AI')
    cleanup()
    expect(show('ai_written')).toBe('Written by AI')
    cleanup()
    expect(show('a_future_origin')).toBe('Tidied by AI')
    cleanup()
    expect(show('openlibrary')).toBe('From Open Library')
    cleanup()
    expect(show('file')).toBeUndefined()
  })
})


const edition: ShelfBook = {
  key:'abc', title:'Book 2', series_name:'One story', series_index:2, authors:['Writer'],
  language:'en', subjects:['Space'], hasDownload:true, synced:false, localOnly:true,
}
const position: Progress = {
  document:{content_hash:'abc'}, percent:0.5, locator:'x', client_updated_at:'2026-01-01',
}
const session: ReadingSession = {
  id:'one', bookId:'abc', title:'Book 2', startedAt:1234, utcOffsetMinutes:0, seconds:600, progressionRead:0.1,
}
it('uses only meaningful measured reading for the exact edition to estimate remaining time', () => {
  expect(remainingMinutes('abc',position,[session])).toBe(50)
  expect(remainingMinutes('abc',position,[{...session,progressionRead:0}])).toBeUndefined()
  expect(remainingMinutes('abc',position,[{...session,seconds:10}])).toBeUndefined()
  expect(remainingMinutes('other',position,[session])).toBeUndefined()
  expect(remainingMinutes('abc',{...position,finished_at:'2026-01-01'},[session])).toBeUndefined()
})

it('orders the series while separating probable copies and other related books', () => {
  const result = bookConnections({...edition, isbn:'0-8044-2957-X'}, [edition,
    {...edition,key:'isbn13',title:'Elsewhere',series_name:null,authors:['Other'],subjects:[],isbn:'9780804429573'},
    {...edition,key:'c',title:'Book 3',series_index:3},
    {...edition,key:'a',title:'Book 1',series_index:1},
    {...edition,key:'es',language:'es'},
    {...edition,key:'more',title:'Unknown',series_name:null,authors:['Other']},
    {...edition,key:'unrelated',title:'Elsewhere',series_name:null,authors:['Other'],subjects:[]},
  ])
  expect(result.series.map(book=>book.key)).toEqual(['a','abc','c'])
  expect(result.editions.map(book=>book.key)).toEqual(['abc','isbn13','es'])
  expect(result.related.map(row=>row.book.key)).toEqual(['more'])
})

it('links only current, undeleted highlights to the reader and scoped notebook', () => {
  const mark: Highlight = {id:'a', document:{content_hash:'abc'}, locator:'x', book_title:'Book 2',
    colour:'YELLOW', text:'This one', created_at:1, updated_at:1}
  const data: ReplicaSnapshot = {books:[edition], progress:[], pending:0, readyToSync:true,
    highlights:[mark, {...mark,id:'b',deleted_at:3,text:'Gone'}, {...mark,id:'c',document:{content_hash:'c'},text:'Wrong'}]}
  const open = vi.fn()
  render(<BookDetails book={edition} actions={null} back={null} t={key=>key} data={data} openHighlight={open}/>)
  expect(screen.queryByText(/Wrong|Gone/)).toBeNull()
  fireEvent.click(screen.getByText('This one'))
  expect(open).toHaveBeenCalledWith(mark)
  expect(screen.getByRole('link').getAttribute('href')).toBe('#/highlights/abc')
})

it('reveals longer descriptions on request and offers reversible inline display changes', async () => {
  const storage = {setDisplayEdits:vi.fn(), subscribeReading:()=>()=>{}, readingStatistics:async()=>[{enabled:true},[session]]}
  render(<BookDetails book={{...edition,description:'Opening. '.repeat(60)+'Ending.'}}
    storage={storage as unknown as Replica} progress={position} actions={null} back={null} t={key=>key}/>)
  expect(screen.queryByText(/Ending/)).toBeNull()
  fireEvent.click(screen.getByText(/Read full description/))
  expect(screen.getByText(/Ending/)).toBeTruthy()
  fireEvent.click(screen.getByText('Edit title and authors'))
  fireEvent.change(screen.getByLabelText('Title'),{target:{value:'My title'}})
  fireEvent.click(screen.getByRole('button',{name:'Apply'}))
  expect(storage.setDisplayEdits).toHaveBeenCalledWith('abc',{title:'My title'})
  await waitFor(()=>expect(screen.getByText(/left at your pace/)).toBeTruthy())
})


it('offers a whole-book estimate only with sufficient measured history and ignores skimming outliers', () => {
  expect(measuredPace([session, {...session, words:250}])).toBeUndefined()
  expect(measuredPace([{...session, words:2200}, {...session,words:40_000}])).toBe(220)
})

it('remembers the no-spoiler setting and reveals a single description on request', () => {
  const view = (description:string) => render(<BookDetails book={{...edition,description}}
    actions={null} back={null} t={key=>key} />)
  try {
    view('First story')
    fireEvent.click(screen.getByLabelText('Hide descriptions in this browser'))
    expect(screen.queryByText('First story')).toBeNull()
    cleanup()
    view('Second story')
    expect(screen.queryByText('Second story')).toBeNull()
    fireEvent.click(screen.getByText(/Read full description/))
    expect(screen.getByText('Second story')).toBeTruthy()
  } finally { localStorage.removeItem('quire-ui:hide-descriptions') }
})

it('shows the description of a book imported with raw HTML as prose', () => {
  render(<BookDetails book={{key: 'b', title: 'Dune', description: '<p class="description">Sand &amp; spice.</p>',
    hasDownload: true, synced: false, localOnly: true}} t={key => key} actions={null} back={null} />)
  expect(document.querySelector('.description')?.textContent?.trim()).toBe('Sand & spice.')
})
