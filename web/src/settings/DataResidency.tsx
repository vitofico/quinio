import type { ShelfBook } from '../data'

export function DataResidency({books, sync, pending, hosting, activitySync, ai, syncAvailable, aiAvailable, t}: {
  books: ShelfBook[]; sync: boolean; pending: number; hosting: boolean; activitySync: boolean; ai: boolean; syncAvailable: boolean; aiAvailable: boolean; t: (key: string) => string;
}) {
  const localFiles = books.filter(book => book.hasDownload).length
  const hostedFiles = books.filter(book => Boolean(book.hosted_book_id)).length
  return <section>
    <h3>{t('Where your data lives')}</h3>
    <p>{t('Browser storage can be lost when site data is cleared or the device is lost. A signed-in account does not automatically back up every file.')}</p>
    <dl>
      <dt>{t('Library, progress and passages')}</dt>
      <dd>{t(sync ? 'This browser and your connected account. Local-only editions stay here; pending edits need a successful sync.' : 'This browser only. Connect an account to sync supported reading data.')}
        {sync && <> {pending} {t('pending changes')}</>}
        {' '}<a href="#/settings/account">{t('Account')}</a>
        {syncAvailable && <> · <a href="#/settings/sync">{t('Sync now')}</a></>}</dd>
      <dt>{t('Book files')}</dt><dd>{localFiles} {t('downloaded here')}; {hosting ? hostedFiles : 0} {t('known server copies')}.
        {' '}{t('Catalog files can be downloaded again while that source remains available. Imported files need a separate saved or hosted copy.')}
      </dd>
      <dt>{t('Reading activity')}</dt><dd>{t(activitySync ? 'Shared with your account because activity sync is on in this browser.' : 'Activity stays in this browser unless you enable activity sync.')}
        {' '}<a href="#/profile/statistics">{t('Reading statistics')}</a></dd>
      <dt>{t('Memory bookmarks')}</dt><dd>{t('Local by default. Per-book pause sync sends the bookmark and its note to your account only when enabled in the reader.')}</dd>
      <dt>{t('AI inputs')}</dt><dd>{t(ai ? 'Enabled tasks can send their disclosed inputs to the configured provider. Selected passage discussions can include the notes you choose.' : 'AI generation is off for this account. Public catalog, cover and ISBN requests can still contact their sources.')}
        {aiAvailable && <> <a href="#/settings/ai">{t('AI settings')}</a></>}</dd>
      <dt>{t('Catalogs and ISBN lookup')}</dt><dd>{t('Your chosen catalog and Open Library receive requests when you use their online features. Saved catalog requests may pass through your Quinio server.')}</dd>
      <dt>{t('Device backups')}</dt><dd>{t('This browser does not manage system backups. Android backup settings apply separately to the Android app; keep an exported copy of irreplaceable files and notes.')}</dd>
    </dl>
  </section>
}
