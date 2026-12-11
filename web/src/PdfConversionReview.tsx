import type { Conversion } from './convert'

/** A target is a reader locator, never an externally navigable worker URL. */
export function reviewLocator(href: string): string | undefined {
  const [path, fragment] = href.split('#')
  if (!path || !fragment || /(^\/|\\|:|\?)/.test(path) || path.split('/').includes('..')) return
  return JSON.stringify({ href: path, type: 'application/xhtml+xml', locations: { fragments: [fragment] } })
}

export function PdfConversionReview({ item, t, onCheck, onOpen }: {
  item: Conversion
  t: (key: string) => string
  onCheck: (page: number, checked: boolean) => void
  onOpen?: (book: string, locator: string) => void
}) {
  return <>
    {item.reason && <p className="hint conversion-detail">{item.reason}</p>}
    {!!item.pages?.length && <ul className="pages" aria-label={t('Pages to check')}>
      {item.pages.map(page => {
        const locator = page.href && reviewLocator(page.href)
        const label = t('Page {page}').replace('{page}', String(page.page))
        return <li key={page.page}>
          <label><input type="checkbox" aria-label={t('Mark page {page} as checked').replace('{page}', String(page.page))} checked={item.checkedPages?.includes(page.page) ?? false}
            onChange={event => onCheck(page.page, event.target.checked)} />
            <span className="conversion-page-label">{label}{page.label && page.label !== String(page.page) ? ` (${page.label})` : ''}</span>
            {' '}{t('Checked')}
          </label>{' '}
          {locator && item.book && onOpen
            ? <button type="button" onClick={() => onOpen(item.book!, locator)}>{t('Open surrounding text')}</button>
            : <span className="hint">{t('Check this page in the source PDF.')}</span>}
        </li>
      })}
    </ul>}
  </>
}
