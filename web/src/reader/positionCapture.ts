/** Own the single pending viewport refinement; durable page turns are saved separately. */
export function positionCapture(delay = 140) {
  let timer: ReturnType<typeof setTimeout> | undefined
  let pending: (() => void) | undefined
  let leave: (() => void) | undefined
  const cancel = () => {
    clearTimeout(timer)
    timer = undefined
    pending = undefined
    leave = undefined
  }
  const run = () => {
    const task = pending
    cancel()
    task?.()
  }
  const flush = () => {
    leave?.()
    run()
  }
  return {
    /** `leaving` also runs on a flush, when the page may be gone before the task can measure it. */
    schedule(task: () => void, leaving?: () => void) {
      cancel()
      pending = task
      leave = leaving
      timer = setTimeout(run, delay)
    },
    flush,
    cancel,
  }
}

export function pageDirection(declared: 'ltr' | 'rtl' | undefined, textDirection: string | undefined) {
  return (declared ?? textDirection) === 'rtl'
}
