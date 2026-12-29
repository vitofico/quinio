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
