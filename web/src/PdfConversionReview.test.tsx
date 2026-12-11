// @vitest-environment jsdom
import { cleanup, fireEvent, render, screen } from '@testing-library/react'
import { afterEach, expect, it, vi } from 'vitest'
import { PdfConversionReview, reviewLocator } from './PdfConversionReview'

afterEach(cleanup)
it('links mapped pages and preserves honest fallback with checked controls', async () => {
  const open = vi.fn(), check = vi.fn().mockRejectedValueOnce(new Error('disk full'))
  render(<PdfConversionReview t={key => key} onOpen={open} onCheck={check}
    item={{ id: 'one', name: 'PDF', bytes: 1, stage: 'review', book: 'book', checkedPages: [2],
      pages: [{ page: 1, label: null, href: 'OEBPS/ch.xhtml#source' }, { page: 2, label: null }] }} />)
  fireEvent.click(screen.getByText('Open surrounding text'))
  expect(open).toHaveBeenCalledWith('book', reviewLocator('OEBPS/ch.xhtml#source'))
  expect(screen.getByText('Check this page in the source PDF.')).toBeTruthy()
  const boxes = screen.getAllByRole('checkbox') as HTMLInputElement[]
  expect(boxes[1].checked).toBe(true)
  fireEvent.click(boxes[0])
  expect(check).toHaveBeenCalledWith(1, true)
  expect(boxes[0].getAttribute('aria-disabled')).toBe('true')
  expect((await screen.findByRole('alert')).textContent).toBe('review.saveFailed')
  expect(boxes[0].getAttribute('aria-disabled')).toBe('false')
})
it('does not turn unsupported worker links into destinations', () => {
  for (const href of ['https://example.test/a#b', '../a#b', '/a#b', 'a', 'a?x#b']) expect(reviewLocator(href)).toBeUndefined()
})
