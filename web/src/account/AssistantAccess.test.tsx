import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { AssistantAccess } from './AssistantAccess'

const full = { library: true, excerpts: true, comments: true }
afterEach(cleanup)

describe('assistant sharing choices', () => {
  it('previews a library-only choice before saving it', async () => {
    const request = vi.fn(async (_path: string, init?: RequestInit) => {
      if (init?.method === 'POST') return Response.json({ library: [{ title: 'Book' }], highlights: [{ text: null, comment: null }] })
      if (init?.method === 'PUT') return Response.json({ grants: JSON.parse(String(init.body)), reviewed: true })
      return Response.json({ grants: full, reviewed: false })
    })
    render(<AssistantAccess request={request} />)
    const comments = await screen.findByLabelText('Your comments on saved passages')
    fireEvent.click(comments)
    fireEvent.click(screen.getByLabelText('Saved passage text and reading locations'))
    const save = screen.getByText('Save sharing choices') as HTMLButtonElement
    expect(save.disabled).toBe(true)
    expect(document.getElementById(save.getAttribute('aria-describedby')!)?.textContent).toBe('Preview these choices before saving.')
    fireEvent.click(screen.getByText('Preview shared data'))
    await screen.findByText('Example of what an assistant would receive')
    expect(screen.queryByText('Preview these choices before saving.')).toBeNull()
    expect(request.mock.calls[1][0]).toBe('/library/v1/assistant-access/preview')
    expect(JSON.parse(String(request.mock.calls[1][1]?.body))).toEqual({ library: true, excerpts: false, comments: false })
    fireEvent.click(screen.getByText('Save sharing choices'))
    await screen.findByText('Assistant sharing choices saved.')
    expect(request.mock.calls[2][1]?.method).toBe('PUT')
    expect(JSON.parse(String(request.mock.calls[2][1]?.body))).toEqual({ library: true, excerpts: false, comments: false })
  })

  it('revokes assistant reads without an account sign-out action', async () => {
    const request = vi.fn(async (_path: string, init?: RequestInit) => Response.json({
      grants: init?.body ? JSON.parse(String(init.body)) : full, reviewed: true,
    }))
    render(<AssistantAccess request={request} />)
    await screen.findByLabelText('Library metadata and reading progress')
    fireEvent.click(screen.getByText('Stop assistant sharing'))
    await waitFor(() => expect(request).toHaveBeenCalledTimes(2))
    expect(JSON.parse(String(request.mock.calls[1][1]?.body))).toEqual({ library: false, excerpts: false, comments: false })
    await screen.findByText('Assistant sharing choices saved.')
  })

  it('explains compatibility when a server lacks controls', async () => {
    render(<AssistantAccess request={async () => new Response(null, { status: 404 })} />)
    await screen.findByText('This server does not offer assistant sharing controls yet.')
    expect(screen.queryByText('Save sharing choices')).toBeNull()
  })
})
