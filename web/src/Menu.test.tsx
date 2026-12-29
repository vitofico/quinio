import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react'
import { afterEach, expect, it } from 'vitest'
import { ask } from './ask'
import { Menu } from './Menu'

afterEach(cleanup)

it('gives focus back to the menu button after a question is cancelled', async () => {
  HTMLDialogElement.prototype.showModal = function () { this.open = true }
  render(<Menu label="More actions">
    <button onClick={() => void ask('Remove?', { confirm: 'Remove', cancel: 'Cancel' })}>Remove book</button>
  </Menu>)
  const toggle = screen.getByRole('button', { name: 'More actions' })
  fireEvent.click(toggle)
  const item = screen.getByRole('button', { name: 'Remove book' })
  item.focus()
  fireEvent.click(item)
  expect(item.isConnected).toBe(false)
  const dialog = screen.getByRole('alertdialog', { name: 'Remove?' })
  expect(document.activeElement).toBe(screen.getByRole('button', { name: 'Cancel' }))
  fireEvent(dialog, new Event('close'))
  await waitFor(() => expect(document.activeElement).toBe(toggle))
})
