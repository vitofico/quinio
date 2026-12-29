/** A length of time in the reader's language: 45 sec, 12 min, 10 hr 40 min. */
export function formatDuration(seconds: number, locale: string) {
  const unit = (value: number, name: string) => new Intl.NumberFormat(locale, {
    style: 'unit', unit: name,
  }).format(value)
  const hours = Math.floor(seconds / 3600)
  const minutes = Math.floor(seconds / 60) % 60
  if (hours) return [unit(hours, 'hour'), minutes ? unit(minutes, 'minute') : ''].filter(Boolean).join(' ')
  return minutes ? unit(minutes, 'minute') : unit(seconds, 'second')
}
