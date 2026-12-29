import { useEffect, useState } from 'react'
import { ask } from '../ask'
import { hostingCapabilities, type HostingCapabilities } from '../books/hosted'
import type { DiscoveryRequest } from '../discovery/api'
import { interpolate } from '../discovery/translation'
import { fileSize } from '../locales'
import { useOfflineStatus } from '../offlineStatus'
import { Setting, SwitchSetting, type Translate } from './Settings'

/**
 * The downloads Remove all may clear: those Quinio can fetch again, books the
 * account holds that came from a catalog or, while `hosted`, that the server
 * keeps. The library keeps a book's details, not its file, so any other book
 * added from a file keeps it: that may be its only copy.
 */
export function removableDownloads<Book extends {
  hasDownload: boolean; synced: boolean; localOnly: boolean; opds_href?: string | null; hosted_book_id?: string | null
}>(books: Book[], hosted = false): Book[] {
  return books.filter((book) => book.hasDownload && book.synced && !book.localOnly &&
    (!!book.opds_href || (hosted && !!book.hosted_book_id)))
}

/** Whether the app works offline, what this browser holds, and keeping or clearing the downloads. */
export function StorageSettings({ t, hosted, downloads, removable, removeDownloads }: {
  t: Translate
  /** Books kept on the server are among those Remove all clears. */
  hosted?: boolean
  /** Every downloaded book. */
  downloads: number
  /** Those `removableDownloads` allows. */
  removable: number
  removeDownloads: () => Promise<void>
}) {
  const { ready, update } = useOfflineStatus()
  const [bytes, setBytes] = useState<number>(),
    [persistent, setPersistent] = useState(false)
  const [message, setMessage] = useState(''),
    [removing, setRemoving] = useState(false)
  useEffect(() => {
    let mounted = true
    async function refresh() {
      const estimate = await navigator.storage?.estimate?.()
      const keep = await navigator.storage?.persisted?.()
      if (mounted) {
        setBytes(estimate?.usage)
        setPersistent(keep ?? false)
      }
    }
    void refresh().catch(() => {})
    return () => { mounted = false }
  }, [downloads, ready, update])
  const canPersist = typeof navigator.storage?.persist === 'function'
  return (
    <>
      <dl className="facts">
        <div><dt>{t('Offline use')}</dt><dd>{t(ready ? 'Available offline' : 'Offline app cache unavailable')}</dd></div>
        <div><dt>{t('Downloaded books')}</dt><dd>{downloads}</dd></div>
        {bytes != null && <div><dt>{t('Storage used')}</dt><dd>{fileSize(bytes)}</dd></div>}
      </dl>
      {update && <p className="notice">{t('An update is ready. Close all Quinio tabs and reopen to use it.')}</p>}
      {canPersist && (
        <Setting
          action
          label={t('Keep downloads on this device')}
          description={t('Asks your browser not to clear downloaded books when it runs short of space.')}
        >
          {({ id, describedBy }) => persistent ? (
            <p className="setting-value" id={id}>{t('Downloads protected')}</p>
          ) : (
            <button
              id={id}
              type="button"
              aria-describedby={describedBy}
              onClick={async () => {
                try {
                  const keep = await navigator.storage.persist()
                  setPersistent(keep)
                  setMessage(keep ? '' : t('Storage is managed by your browser'))
                } catch {
                  setMessage(t('Storage is managed by your browser'))
                }
              }}
            >
              {t('Protect downloads')}
            </button>
          )}
        </Setting>
      )}
      {removable > 0 && (
        <Setting
          action
          label={t('Remove all downloaded books')}
          description={t(hosted
            ? 'Frees space in this browser. Books you can download again, from a catalog or from the server, are cleared; other books you added from a file keep theirs. Your library, reading progress and passages stay.'
            : 'Frees space in this browser. Books you can download again from a catalog are cleared; books you added from a file keep theirs. Your library, reading progress and passages stay.')}
        >
          {({ id, describedBy }) => (
            <button
              id={id}
              type="button"
              className="danger"
              aria-describedby={describedBy}
              disabled={removing}
              onClick={async () => {
                const sure = await ask(t('Remove all {count} downloaded books from this browser?').replace('{count}', String(removable)), {
                  confirm: t('Remove all'), cancel: t('Cancel'), destructive: true,
                })
                if (!sure) return
                setRemoving(true)
                setMessage('')
                try {
                  await removeDownloads()
                } catch {
                  setMessage(t('Quinio could not remove every download. Try again.'))
                } finally {
                  setRemoving(false)
                }
              }}
            >
              {t(removing ? 'Removing…' : 'Remove all')}
            </button>
          )}
        </Setting>
      )}
      {message && <p role="status">{message}</p>}
    </>
  )
}

/** Keeping new books on the server, and how much of the account's space they use. */
export function ServerBooks({ t, lang, request, stored, consentReady, keep, onKeepChange }: {
  t: Translate
  lang: string
  request: DiscoveryRequest
  /** How many books the server keeps: the space is read again when it changes. */
  stored: number
  consentReady: boolean
  keep: boolean
  onKeepChange: (on: boolean) => void
}) {
  const [space, setSpace] = useState<HostingCapabilities>(),
    [failed, setFailed] = useState(false),
    [attempt, setAttempt] = useState(0)
  useEffect(() => {
    let live = true
    hostingCapabilities(request).then((answer) => {
      if (!live) return
      setSpace(answer)
      setFailed(false)
    }, () => { if (live) setFailed(true) })
    return () => { live = false }
  }, [request, stored, attempt])
  return (
    <>
      <SwitchSetting
        label={t('Keep new books on the server')}
        description={t('Books you add from a file or convert from a PDF are also kept on your Quinio server, so your other devices can download them. Books from a catalog are not, as they can be downloaded again from there.')}
        checked={keep}
        disabled={!consentReady}
        onChange={onKeepChange}
      />
      {failed ? (
        <p role="alert">
          {t('Quinio could not read how much space your books use on the server.')}{' '}
          <button type="button" onClick={() => setAttempt(attempt + 1)}>{t('Retry')}</button>
        </p>
      ) : space && (
        <dl className="facts">
          <div>
            <dt>{t('Space used on the server')}</dt>
            <dd>{interpolate(t, '{used} of {allowance}', { used: fileSize(space.used_bytes, lang), allowance: fileSize(space.allowance_bytes, lang) })}</dd>
          </div>
        </dl>
      )}
    </>
  )
}
