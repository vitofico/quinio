import { useEffect, useId, useRef, useState } from 'react'
import type { AccountRequest } from './useAccount'

type Grants = { library: boolean; excerpts: boolean; comments: boolean }
type Settings = { grants: Grants; reviewed: boolean }
const path = '/library/v1/assistant-access'

export function AssistantAccess({ request, t = label => label }: {
  request: AccountRequest; t?: (label: string) => string;
}) {
  const [settings, setSettings] = useState<Settings>()
  const [draft, setDraft] = useState<Grants>()
  const [preview, setPreview] = useState<{ for: string; data: unknown }>()
  const [busy, setBusy] = useState(false)
  const [unavailable, setUnavailable] = useState(false)
  const [message, setMessage] = useState('')
  const [retry, setRetry] = useState(0)
  const controller = useRef(new AbortController())
  const saveHint = useId()
  const previewed = !!draft && preview?.for === JSON.stringify(draft)
  useEffect(() => {
    const operation = new AbortController()
    controller.current = operation
    setSettings(undefined)
    setDraft(undefined)
    setPreview(undefined)
    setUnavailable(false)
    setBusy(false)
    setMessage('')
    void request(path, { signal: operation.signal, cache: 'no-store' }).then(async response => {
      if (response.status === 404 || response.status === 405) {
        if (!operation.signal.aborted) setUnavailable(true)
        return
      }
      if (!response.ok) throw new Error()
      const value = await response.json() as Settings
      if (!operation.signal.aborted) { setSettings(value); setDraft(value.grants) }
    }).catch(() => {
      if (!operation.signal.aborted) setMessage('Could not load assistant sharing choices.')
    })
    return () => operation.abort()
  }, [request, retry])

  async function send(mode: 'preview' | 'save', grants: Grants) {
    const operation = controller.current
    setBusy(true)
    setMessage('')
    try {
      const response = await request(mode === 'preview' ? path + '/preview' : path, {
        method: mode === 'preview' ? 'POST' : 'PUT', signal: operation.signal,
        headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(grants), cache: 'no-store',
      })
      if (!response.ok) throw new Error()
      const value: unknown = await response.json()
      if (operation.signal.aborted) return
      if (mode === 'preview') setPreview({ for: JSON.stringify(grants), data: value })
      else {
        setSettings(value as Settings)
        setDraft((value as Settings).grants)
        setPreview(undefined)
        setMessage('Assistant sharing choices saved.')
      }
    } catch {
      if (!operation.signal.aborted) setMessage('Could not update assistant sharing choices.')
    } finally { if (!operation.signal.aborted) setBusy(false) }
  }

  return <section aria-label={t('Connected assistant sharing')}>
    <h3>{t('Connected assistant sharing')}</h3>
    <p>{t('Choose what read-only assistants may receive. These choices apply to all assistants connected to this account. Account sync and AI generation have separate controls.')}</p>
    <p>{t('Turning sharing off stops future reads. It cannot remove information an assistant already received.')}</p>
    {unavailable && <p>{t('This server does not offer assistant sharing controls yet.')}</p>}
    {message && <p role="status">{t(message)} {!draft && !unavailable && <button type="button" onClick={() => setRetry(value => value + 1)}>{t('Retry')}</button>}</p>}
    {!draft && !message && !unavailable && <p role="status">{t('Loading assistant sharing choices…')}</p>}
    {draft && <fieldset disabled={busy}>
      <legend>{t('Data shared with assistants')}</legend>
      {!settings?.reviewed && <p>{t('Existing integrations retain their previous access until you save these choices.')}</p>}
      {([
        ['library', 'Library metadata and reading progress'],
        ['excerpts', 'Saved passage text and reading locations'],
        ['comments', 'Your comments on saved passages'],
      ] as const).map(([field, label]) => <label className="check" key={field}>
        <input type="checkbox" checked={draft[field]} onChange={event => {
          setDraft({ ...draft, [field]: event.target.checked }); setPreview(undefined)
        }} />{t(label)}
      </label>)}
      <p>{t('Search matches only shared categories. Withheld fields are shown as null. Reading locations require both library and passage sharing.')}</p>
      <div className="actions">
        <button type="button" onClick={() => void send('preview', draft)}>{t('Preview shared data')}</button>
        <button type="button" disabled={!previewed} aria-describedby={previewed ? undefined : saveHint} onClick={() => void send('save', draft)}>{t('Save sharing choices')}</button>
        <button type="button" onClick={() => void send('save', { library: false, excerpts: false, comments: false })}>{t('Stop assistant sharing')}</button>
      </div>
      {!previewed && <p className="hint" id={saveHint}>{t('Preview these choices before saving.')}</p>}
      {preview && <details open><summary>{t('Example of what an assistant would receive')}</summary>
        <p>{t('This is a small example from your account using the choices above. Previewing does not save them.')}</p>
        <pre className="assistant-preview">{JSON.stringify(preview.data, null, 2)}</pre>
      </details>}
    </fieldset>}
  </section>
}
