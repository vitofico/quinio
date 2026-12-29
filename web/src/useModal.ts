import { useLayoutEffect, useRef } from 'react'

/**
 * Shows a dialog over the page while it is on it. The dialog closes before React takes it away: only then
 * does the browser give focus back to the control that opened it.
 */
export function useModal(open = true) {
  const dialog = useRef<HTMLDialogElement>(null)
  useLayoutEffect(() => {
    const node = dialog.current
    if (!node || !open) return
    node.showModal()
    return () => node.close()
  }, [open])
  return dialog
}
