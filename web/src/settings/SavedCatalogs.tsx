import { useEffect, useRef, useState } from 'react'
import { RemoveSavedCatalog } from '../books/RemoveSavedCatalog'
import { distinctSaved, listSavedCatalogs, movedOrder, reorderSavedCatalogs, type SavedCatalog } from '../books/saved'
import type { Translate } from './Settings'

type ApiRequest = (path: string, init?: RequestInit) => Promise<Response>

/** The catalogs kept in the Quinio account, in the order every device shows them: move or remove one. */
export function SavedCatalogs({ saved, request, onChange, onRemoved, t }: {
  saved: SavedCatalog[]
  request: ApiRequest
  onChange: (saved: SavedCatalog[]) => void
  onRemoved: (catalog: SavedCatalog) => void
  t: Translate
}) {
  const [busy, setBusy] = useState(false),
    [failed, setFailed] = useState('')
  const list = useRef<HTMLUListElement>(null)
  const moved = useRef<{ id: string; by: -1 | 1 }>(undefined)
  const shown = distinctSaved([...saved].sort((a, b) => a.position - b.position), false)

  // A row that changes place takes its buttons out of the page for a moment, and the keyboard's
  // place with them: it goes back to the same arrow, or to the other one at the end of the list.
  useEffect(() => {
    const last = moved.current
    if (busy || !last) return
    moved.current = undefined
    const row = [...list.current?.children ?? []].find((item) => (item as HTMLElement).dataset.catalog === last.id)
    const active = document.activeElement
    if (!row || (active && active !== document.body && !row.contains(active))) return
    const [up, down] = row.querySelectorAll('button')
    const [same, other] = last.by < 0 ? [up, down] : [down, up]
    ;(same.disabled ? other : same).focus()
  }, [busy])

  async function move(catalog: SavedCatalog, by: -1 | 1) {
    if (busy) return
    moved.current = { id: catalog.id, by }
    setBusy(true)
    setFailed('')
    try {
      onChange(await reorderSavedCatalogs(request, movedOrder(saved, catalog.id, by)))
    } catch (reason) {
      setFailed(t(reason instanceof Error ? reason.message : String(reason)))
      // The list may have changed on another device, which the server refuses an
      // order for: the list as it now stands lets the next move go through.
      await listSavedCatalogs(request).then(onChange, () => undefined)
    } finally {
      setBusy(false)
    }
  }

  return (
    <>
      <p className="hint">
        {t('Catalogs you add here or in the Quinio app on Android are kept in your Quinio account and appear on all your devices.')}
      </p>
      {shown.length ? (
        <ul className="catalog-rows" ref={list}>
          {shown.map((catalog, index) => (
            <li key={catalog.id} data-catalog={catalog.id} className="setting">
              <div className="setting-text">
                <span className="setting-label">{catalog.name}</span>
                <p className="hint">{catalog.host.replace(/^https?:\/\//, '')}</p>
              </div>
              <div className="setting-control actions">
                <button type="button" className="ghost" disabled={index === 0} aria-disabled={busy || index === 0}
                  onClick={() => void move(catalog, -1)}>
                  <span aria-hidden="true">↑</span>
                  <span className="visually-hidden">{t('Move {name} up').replace('{name}', catalog.name)}</span>
                </button>
                <button type="button" className="ghost" disabled={index === shown.length - 1} aria-disabled={busy || index === shown.length - 1}
                  onClick={() => void move(catalog, 1)}>
                  <span aria-hidden="true">↓</span>
                  <span className="visually-hidden">{t('Move {name} down').replace('{name}', catalog.name)}</span>
                </button>
                <RemoveSavedCatalog catalog={catalog} saved={saved} request={request} onRemoved={onRemoved} t={t} compact />
              </div>
            </li>
          ))}
        </ul>
      ) : (
        <p>{t('No catalogs are saved to your account yet.')}</p>
      )}
      {failed && <p role="alert">{failed}</p>}
      <p className="actions"><a className="button" href="#/catalog">{t('Add or browse catalogs')}</a></p>
    </>
  )
}
