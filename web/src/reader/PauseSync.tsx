import { useEffect, useRef, useState } from 'react'
import type { Replica } from '../data'
import type { PauseBookmark } from './preferences'
import { parseLocator } from './anchors'
import { pauseDecision, readPause, writePause, type PauseRequest, type PauseSharing, type PauseState } from './pauseSharing'

/** What tells one side of a conflict from the other: its note, its passage and how far into the book it is. */
function PauseVersion({bookmark, t}: {bookmark: PauseBookmark | null; t: (key: string) => string}) {
  const position = parseLocator(bookmark?.locator)?.locations?.totalProgression
  const passage = bookmark?.passage ?? ''
  return <>
    <p>{bookmark?.note || t('No pause note')}</p>
    {passage && <blockquote>{passage.length > 150 ? passage.slice(0, 150) + '…' : passage}</blockquote>}
    {typeof position === 'number' && <p>{t('Book position')} · {Math.round(position * 100)}%</p>}
  </>
}

/** Sharing is per account/edition and off until the reader explicitly enables it. */
export function PauseSync({storage, bookId, local, request, apply, t}: {
  storage: Replica; bookId: string; local: PauseBookmark | null; request?: PauseRequest
  apply: (bookmark: PauseBookmark | null) => Promise<void>; t: (key: string) => string
}) {
  const [sharing, setSharing] = useState<PauseSharing>({enabled: false, baseline: null, revision: 0})
  const sharingRef = useRef(sharing); sharingRef.current = sharing
  const [ready, setReady] = useState(false)
  const [conflict, setConflict] = useState<PauseState>()
  const [status, setStatus] = useState('')
  const [refresh, setRefresh] = useState(0)
  const [busy, setBusy] = useState(false)
  const consent = useRef(0)
  const manual = useRef<AbortController | undefined>(undefined)
  useEffect(() => () => { consent.current++; manual.current?.abort() }, [request, bookId])
  const key = 'pause-sync:' + bookId
  useEffect(() => {
    let live = true
    void storage.getBookmark<PauseSharing>(key).then(value => {
      if (live) { if (value) setSharing(value); setReady(true) }
    }).catch(() => { if (live) setStatus('Could not load pause sharing') })
    const unsubscribe = storage.subscribe?.(() => {
      if (!sharingRef.current.enabled) return
      void storage.getBookmark<PauseSharing>(key).then(value => {
        if (!live || !sharingRef.current.enabled || value?.enabled) return
        consent.current++
        manual.current?.abort()
        sharingRef.current = { ...sharingRef.current, enabled: false }
        setSharing(sharingRef.current)
        setBusy(false)
        setStatus('')
        setConflict(undefined)
      }).catch(() => { if (live) setStatus('Could not load pause sharing') })
    })
    return () => { live = false; unsubscribe?.() }
  }, [storage, key])
  useEffect(() => {
    const online = () => setRefresh(value => value + 1)
    window.addEventListener('online', online)
    return () => window.removeEventListener('online', online)
  }, [])
  const serializedLocal = JSON.stringify(local)
  const applyRef = useRef(apply); applyRef.current = apply
  useEffect(() => {
    if (!ready || !sharing.enabled || !request) return
    const stop = new AbortController()
    const bookmark: PauseBookmark | null = JSON.parse(serializedLocal)
    const remember = async (state: PauseState) => {
      if (stop.signal.aborted || !sharingRef.current.enabled) return
      const next = {enabled: true, baseline: state.bookmark, revision: state.revision}
      await storage.setBookmark(key, next, true)
      if (!stop.signal.aborted && sharingRef.current.enabled) { setSharing(next); setConflict(undefined); setStatus('Pause note synced') }
    }
    setBusy(true)
    void (async () => {
      const remote = await readPause(request, bookId, stop.signal)
      if (stop.signal.aborted) return
      const action = pauseDecision(sharingRef.current.baseline, bookmark, remote.bookmark)
      if (action === 'conflict') { setConflict(remote); setStatus('Pause notes differ. Choose which version to use.'); return }
      if (action === 'download') {
        await applyRef.current(remote.bookmark)
        await remember(remote)
      } else if (action === 'upload') {
        const result = await writePause(request, bookId, bookmark, remote.revision, stop.signal)
        if (stop.signal.aborted) return
        if (result.conflict) { setConflict(result.state); setStatus('Pause notes differ. Choose which version to use.') }
        else await remember(result.state)
      } else await remember(remote)
    })().catch(() => { if (!stop.signal.aborted) setStatus('Could not sync pause note. Your local note is safe.') })
      .finally(() => { if (!stop.signal.aborted) setBusy(false) })
    return () => stop.abort()
  }, [ready, sharing.enabled, request, bookId, storage, key, serializedLocal, refresh])
  async function enable(enabled: boolean) {
    const generation = ++consent.current
    manual.current?.abort()
    const next = {...sharingRef.current, enabled}
    if (!enabled) { sharingRef.current = next; setSharing(next); setBusy(false) }
    try {
      await storage.setBookmark(key, next)
      if (consent.current !== generation) return
      sharingRef.current = next
      setSharing(next); setConflict(undefined); setStatus('')
    } catch { setStatus('Could not save pause sharing') }
  }
  async function resolve(useRemote: boolean) {
    if (!request || !conflict || !sharingRef.current.enabled) return
    const generation = consent.current
    const stop = new AbortController()
    manual.current?.abort(); manual.current = stop
    const current = () => !stop.signal.aborted && consent.current === generation && sharingRef.current.enabled
    setBusy(true)
    try {
      let chosen = conflict
      if (!useRemote) {
        const result = await writePause(request, bookId, local, conflict.revision, stop.signal)
        if (!current()) return
        if (result.conflict) { setConflict(result.state); return }
        chosen = result.state
      }
      if (!current()) return
      if (useRemote) await apply(chosen.bookmark)
      if (!current()) return
      const next = {enabled: true, baseline: chosen.bookmark, revision: chosen.revision}
      await storage.setBookmark(key, next, true)
      if (!current()) return
      setSharing(next)
      setConflict(undefined)
      setStatus('Pause note synced')
    } catch { if (current()) setStatus('Could not sync pause note. Your local note is safe.') }
    finally { if (current()) setBusy(false) }
  }
  return <section className="qr-fields" aria-label={t('Pause sharing')}>
    <label><input type="checkbox" checked={sharing.enabled} disabled={!ready || (!request && !sharing.enabled)} onChange={event => void enable(event.target.checked)} />{t('Sync this pause note')}</label>
    <p>{t('Off by default. Enabling shares this book’s pause note with your account. Turning it off keeps the server copy.')}</p>
    {sharing.enabled && <button type="button" disabled={busy || !request} onClick={() => setRefresh(value => value + 1)}>{t('Sync now')}</button>}
    {status && <p role="status">{t(status)}</p>}
    {conflict && <>
      <h4>{t('Local pause note')}</h4><PauseVersion bookmark={local} t={t} />
      <h4>{t('Server pause note')}</h4><PauseVersion bookmark={conflict.bookmark} t={t} />
      <div className="qr-actions">
        <button type="button" disabled={busy} onClick={() => void resolve(false)}>{t('Keep local pause')}</button>
        <button type="button" disabled={busy} onClick={() => void resolve(true)}>{t('Use server pause')}</button>
      </div>
    </>}
  </section>
}
