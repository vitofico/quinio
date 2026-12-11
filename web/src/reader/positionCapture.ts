/** Own the single pending viewport refinement; durable page turns are saved separately. */
export function positionCapture(delay = 140) {
  let timer: ReturnType<typeof setTimeout> | undefined
  let pending: (() => void) | undefined
  const cancel = () => {
    clearTimeout(timer)
    timer = undefined
    pending = undefined
  }
  const flush = () => {
    const task = pending
    cancel()
    task?.()
  }
  return {
    schedule(task: () => void) {
      cancel()
      pending = task
      timer = setTimeout(flush, delay)
    },
    flush,
    cancel,
  }
}

export function pageDirection(declared: 'ltr' | 'rtl' | undefined, textDirection: string | undefined) {
  return (declared ?? textDirection) === 'rtl'
}
