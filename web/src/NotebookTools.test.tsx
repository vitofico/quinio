import 'fake-indexeddb/auto'
import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { openReplica, type Highlight } from './data'
import { Passages } from './Passages'
import { FormattedNote } from './FormattedNote'
import { notebook } from './notebook'
import { applyFilters, allFilters, emptyOrganisation, linkedIds, organisationKey, setTags, type Organisation } from './notebookOrganisation'

const one: Highlight = {id:'1', book_title:'Moon', book_author:'Ada',text:'Good moon',comment:'secret',
  document:{content_hash:'moon'}, locator:'{"href":"first"}',colour:'YELLOW', created_at:new Date(2026,1,1,23,59,59).getTime(), updated_at:1}
const two: Highlight = {...one, id:'2', book_title:'Sun',book_author:'Ben',text:'Good sun',document:{content_hash:'sun'},colour:'GREEN',comment:null}
const props = {books:[],passages:[one,two],t:(s: string) => s, open:vi.fn(),report:vi.fn()}
const click = (name:string | RegExp) => fireEvent.click(screen.getByRole('button',{name}))
beforeEach(() => {
  HTMLDialogElement.prototype.showModal = function () { this.open = true }
  HTMLDialogElement.prototype.close = function () { this.open = false }
})
afterEach(cleanup)

it('isolates edition deep links and filters the live notebook without changing exports from other books', () => {
  render(<Passages {...props} bookKey="moon" />)
  expect(screen.getByText('Good moon')).toBeTruthy()
  expect(screen.queryByText('Good sun')).toBeNull()
  click('Export notebook (1)')
  click('Preview export')
  const preview = () => document.querySelector('pre')!.textContent
  expect(preview()).toEqual(notebook([one],'md',false,false))
  expect(preview()).not.toContain('secret')
  fireEvent.click(screen.getByLabelText(/Include private comments/))
  fireEvent.click(screen.getByLabelText(/Include locations/))
  fireEvent.change(screen.getByLabelText('Preview format'),{target:{value:'json'}})
  expect(preview()).toEqual(notebook([one],'json',true,true))
  click('Quotations only')
  expect(preview()).toEqual(notebook([one],'json',false,false))
})

it('combines author, book, colour, tag, inclusive local dates and note presence', () => {
  const data = setTags(emptyOrganisation,'1','night, night, dream')
  expect(data.tags['1']).toEqual(['night','dream'])
  const filter = {book:'moon',author:'Ada',colour:'YELLOW',tag:'night',notes:'yes',after:'2026-02-01',before:'2026-02-01'}
  expect(applyFilters([one,two],filter,data)).toEqual([one])
  for (const [key,value] of Object.entries({...filter,book:'sun',author:'Ben',colour:'GREEN',tag:'day',notes:'no',after:'2026-02-02',before:'2026-01-31'}))
    expect(applyFilters([one],{...allFilters,[key]:value},data)).toEqual([])
})

it('keeps tags, legend and two-way references local, with deleted passages unavailable as targets', async () => {
  const storage = await openReplica(crypto.randomUUID())
  const read = () => storage.getPreference<Organisation>(organisationKey)
  const tombstone = {...two,id:'3',text:'Gone',deleted_at:3}
  const view = render(<Passages {...props} passages={[one,two,tombstone]} storage={storage} bookKey="moon" />)
  try {
    click(/^Passage details/)
    const tags = await screen.findByLabelText('Tags, separated by commas')
    fireEvent.change(tags,{target:{value:'night'}})
    fireEvent.change(screen.getByLabelText(/Meaning for all/),{target:{value:'Ideas'}})
    click('Save labels')
    await screen.findByText('#night')
    fireEvent.change(screen.getByLabelText('Find a passage to link'),{target:{value:'Sun'}})
    expect(screen.queryByText(/Gone/)).toBeNull()
    click(/Link passage · Sun/)
    await screen.findByText('Unlink')
    const data = (await read())!
    expect(data.legend.YELLOW).toBe('Ideas')
    expect(data.tags['1']).toEqual(['night'])
    expect(linkedIds(data,'2')).toEqual(['1'])
    expect(JSON.stringify(data)).not.toContain('secret')
    click(/Sun · Good sun/)
    expect(within(screen.getByRole('dialog')).getByText('Moon · Good moon')).toBeTruthy()
    click('Unlink')
    await waitFor(() => expect(screen.queryByText('Unlink')).toBeNull())
    expect((await read())!.links).toEqual([])
  } finally { view.unmount(); storage.close() }
})

it('saves plain text via the normal highlight writer, without local tags or links', async () => {
  const save = vi.fn(async (_item:Highlight) => {})
  render(<Passages {...props} books={[{key:"moon",title:"Moon",synced:true,localOnly:false,hasDownload:false}]} storeHighlight={save} bookKey="moon" />)
  click('Random passage')
  fireEvent.change(screen.getByLabelText('Private comment'),{target:{value:'**Idea**\n- first'}})
  expect(screen.getByRole('listitem').textContent).toBe('first')
  expect(screen.getByText('Idea').tagName).toBe('STRONG')
  click('Save comment')
  await waitFor(() => expect(save).toHaveBeenCalledWith({...one,comment:'**Idea**\n- first',updated_at:expect.any(Number)}))
})

it('never renders HTML or makes arbitrary URI schemes clickable', () => {
  // Punctuation of the sentence stays out of the address.
  const href = (text: string) => {
    const view = render(<FormattedNote text={text} />)
    expect(view.container.textContent).toBe(text)
    const link = view.container.querySelector('a')!.getAttribute('href')
    view.unmount()
    return link
  }
  expect(href('See this (https://x.com/a).')).toBe('https://x.com/a')
  expect(href('https://en.wikipedia.org/wiki/A_(b)')).toBe('https://en.wikipedia.org/wiki/A_(b)')
  expect(href('(https://en.wikipedia.org/wiki/A_(b)), then')).toBe('https://en.wikipedia.org/wiki/A_(b)')
  expect(href('“https://x.com/a?b=1”!')).toBe('https://x.com/a?b=1')
  render(<FormattedNote text={'<img src=x> *test* javascript:alert(0) https://example.com/'} />)
  expect(screen.queryByRole('img')).toBeNull()
  expect(screen.getAllByRole('link')).toHaveLength(1)
  expect(screen.getByRole('link').getAttribute('rel')).toContain('noreferrer')
})

it('keeps orphaned and conflicted comments readable without queuing an edit', () => {
  const save = vi.fn()
  const view = render(<Passages {...props} storeHighlight={save} bookKey="moon" />)
  click('Random passage')
  const dialog = within(screen.getByRole('dialog'))
  expect(dialog.getByText('secret')).toBeTruthy()
  expect(dialog.queryByLabelText('Private comment')).toBeNull()
  view.rerender(<Passages {...props} books={[{key:'moon',title:'Moon',synced:false,localOnly:false,hasDownload:true,editionConflict:true}]}
    storeHighlight={save} bookKey="moon" />)
  expect(dialog.queryByLabelText('Private comment')).toBeNull()
  expect(save).not.toHaveBeenCalled()
})

it('never shows labels from a different account even when the passage identifiers coincide', async () => {
  const first = await openReplica(crypto.randomUUID())
  const second = await openReplica(crypto.randomUUID())
  try {
    await first.setPreference(organisationKey, setTags(emptyOrganisation,one.id,'private-first'))
    await second.setPreference(organisationKey, setTags(emptyOrganisation,one.id,'private-second'))
    const view = render(<Passages {...props} storage={first} bookKey="moon" />)
    await screen.findByText('#private-first')
    view.rerender(<Passages {...props} storage={second} bookKey="moon" />)
    expect(screen.queryByText('#private-first')).toBeNull()
    await screen.findByText('#private-second')
    expect(screen.queryByText('#private-first')).toBeNull()
  } finally { first.close(); second.close() }
})

it('asks before a closed passage or a linked one discards an unsaved comment or tag', async () => {
  const storage = await openReplica(crypto.randomUUID())
  try {
    await storage.setPreference(organisationKey, {...emptyOrganisation, links: [['1','2']]})
    render(<Passages {...props} storage={storage} storeHighlight={vi.fn()} bookKey="moon"
      books={[{key:'moon',title:'Moon',synced:true,localOnly:false,hasDownload:true}]} />)
    click(/^Passage details/)
    const dialog = screen.getByRole('dialog', {name:'Passage details'})
    const answer = async (value: string) => {
      const question = await waitFor(() => {
        const found = document.querySelector<HTMLDialogElement>('body > dialog.ask')
        expect(found).toBeTruthy()
        return found!
      })
      question.returnValue = value
      fireEvent(question, new Event('close'))
      await waitFor(() => expect(question.isConnected).toBe(false))
    }
    const comment = within(dialog).getByLabelText('Private comment') as HTMLTextAreaElement
    fireEvent.change(comment, {target:{value:'A long thought'}})
    const escape = new Event('cancel', {cancelable:true})
    fireEvent(dialog, escape)
    expect(escape.defaultPrevented).toBe(true)
    await answer('cancel')
    expect(comment.value).toBe('A long thought')
    fireEvent.change(comment, {target:{value:'secret'}})
    fireEvent.change(await within(dialog).findByLabelText('Tags, separated by commas'), {target:{value:'night'}})
    fireEvent.click(await within(dialog).findByRole('button', {name:/^Sun · Good sun/}))
    await answer('cancel')
    expect(within(dialog).getByRole('heading', {name:'Moon'})).toBeTruthy()
    fireEvent.click(within(dialog).getByRole('button', {name:'Close'}))
    await answer('confirm')
    await waitFor(() => expect(dialog.isConnected).toBe(false))
    // Nothing unsaved: it closes at once.
    click(/^Passage details/)
    fireEvent.click(screen.getByRole('button', {name:'Close'}))
    expect(screen.queryByRole('dialog')).toBeNull()
  } finally { storage.close() }
})
