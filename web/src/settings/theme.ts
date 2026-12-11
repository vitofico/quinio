/**
 * The browser saves a theme family and a brightness mode. Each family supplies both palettes.
 * index.html reads the same keys before the app loads, so the first paint
 * already has the theme: a change here belongs there too.
 */
export type ThemeMode = 'system' | 'light' | 'dark'
export const themeFamilies = {
  'paper-ink': { light: 'paper', dark: 'ink', names: ['Paper', 'Ink'] },
  malachite: { light: 'malachite-light', dark: 'malachite-dark', names: ['Malachite'] },
  aegean: { light: 'aegean-light', dark: 'aegean-dark', names: ['Aegean'] },
} as const
export type ThemeFamily = keyof typeof themeFamilies
export type Theme = (typeof themeFamilies)[ThemeFamily]['light' | 'dark']

export interface ThemeChoice {
  mode: ThemeMode
  family: ThemeFamily
}

export const themeModes: ThemeMode[] = ['system', 'light', 'dark']
export const defaultTheme: ThemeChoice = { mode: 'system', family: 'paper-ink' }

export const backgroundStyles = ['original', 'curves', 'plain'] as const
export type BackgroundStyle = (typeof backgroundStyles)[number]
export const backgroundNames: Record<BackgroundStyle, string> = {
  original: 'Original ink', curves: 'Printed curves', plain: 'Plain',
}

export function readBackgroundStyle(value: string | null): BackgroundStyle {
  if (value === 'curves') return 'curves'
  if (value === 'plain' || value === 'off') return 'plain'
  return 'original'
}

export function readThemeChoice(read: (key: string) => string | null): ThemeChoice {
  const legacy = read('theme')?.toLowerCase() ?? null
  const savedMode = read('theme-mode')
  const mode = savedMode === 'light' || savedMode === 'dark' || savedMode === 'system' ? savedMode
    : legacy === 'paper' || legacy === 'sage' ? 'light'
    : legacy === 'ink' || legacy === 'midnight' ? 'dark'
    : defaultTheme.mode
  const savedFamily = read('theme-family')
  if (savedFamily && Object.hasOwn(themeFamilies, savedFamily)) return { mode, family: savedFamily as ThemeFamily }

  const light = read('theme-light')
  const dark = read('theme-dark')
  const lightFamily = (light === 'sage' || light === 'midnight-light' ? 'aegean' : familyForPalette(light, 'light'))
    ?? (legacy === 'sage' ? 'aegean' : legacy === 'paper' ? 'paper-ink' : undefined)
  const darkFamily = (dark === 'midnight' ? 'aegean' : familyForPalette(dark, 'dark'))
    ?? (legacy === 'midnight' ? 'aegean' : legacy === 'ink' ? 'paper-ink' : undefined)
  // Keep the visible palette for a fixed mode. In System, Aegean replaces either retired variant.
  const replacesRetiredPalette = mode === 'system' && (lightFamily === 'aegean' || darkFamily === 'aegean')
  const family = (replacesRetiredPalette ? 'aegean' : mode === 'dark' ? darkFamily ?? lightFamily : lightFamily ?? darkFamily)
    ?? defaultTheme.family
  return { mode, family }
}

function familyForPalette(palette: string | null, brightness: 'light' | 'dark'): ThemeFamily | undefined {
  return (Object.keys(themeFamilies) as ThemeFamily[]).find((family) => themeFamilies[family][brightness] === palette)
}

export function isDarkMode(mode: ThemeMode, deviceDark: boolean): boolean {
  return mode === 'dark' || (mode === 'system' && deviceDark)
}

export function resolveTheme(choice: ThemeChoice, deviceDark: boolean): Theme {
  return themeFamilies[choice.family][isDarkMode(choice.mode, deviceDark) ? 'dark' : 'light']
}
