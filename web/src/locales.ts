export const languages = {
  en: 'English',
  es: 'Español',
  it: 'Italiano',
  fr: 'Français',
  de: 'Deutsch',
}

/** The first of the browser's languages that Quinio speaks. */
export function preferredLanguage(wanted: readonly string[]) {
  return wanted.map((tag) => tag.split('-')[0].toLowerCase()).find((base) => Object.hasOwn(languages, base)) ?? 'en'
}

/** Text as searches compare it: case and accents do not count, so “garcia” finds “García”. */
export const fold = (text: string) => text.normalize('NFKD').replace(/\p{M}/gu, '').toLowerCase()

const collators = new Map<string, Intl.Collator>()

/** Orders names as the app's language does, and the numbers in them by value: volume 2 before volume 10. */
export function collator(language = document.documentElement.lang || 'en') {
  let found = collators.get(language)
  if (!found) collators.set(language, (found = new Intl.Collator(language, { numeric: true })))
  return found
}

/** Bytes as the reader reads them: 820 kB, 12.5 MB, 1.2 GB. Only nothing at all is 0 kB. */
export function fileSize(bytes: number, language = document.documentElement.lang || 'en') {
  const [unit, scale] = bytes >= 1e9 ? ['gigabyte', 1e9] as const : bytes >= 1e6 ? ['megabyte', 1e6] as const : ['kilobyte', 1e3] as const
  return new Intl.NumberFormat(language, { style: 'unit', unit, maximumFractionDigits: unit === 'kilobyte' ? 0 : 1 }).format(bytes && Math.max(1, bytes / scale))
}
