import type { Route } from '@playwright/test'

/** A small stateful legacy reading API; progress intentionally has no delta cursor. */
export function readingSyncFixture() {
  const progress = new Map<string, Record<string, unknown>>()
  const highlights = new Map<string, Record<string, unknown>>()
  return async (route: Route) => {
    const request = route.request(), path = new URL(request.url()).pathname
    if (path.endsWith('/progress')) {
      if (request.method() === 'POST') {
        const results = request.postDataJSON().items.map((item: Record<string, unknown>) => {
          const document = item.document as {content_hash: string}
          const old = progress.get(document.content_hash)
          const accepted = !old || String(item.client_updated_at) >= String(old.client_updated_at)
          if (accepted) progress.set(document.content_hash, item)
          return {document, status: accepted ? 'accepted' : 'stale', server_client_updated_at: progress.get(document.content_hash)!.client_updated_at}
        })
        return route.fulfill({json: {results}})
      }
      return route.fulfill({json: {items: [...progress.values()], server_time: new Date().toISOString()}})
    }
    if (request.method() === 'POST') {
      const results = request.postDataJSON().items.map((item: Record<string, unknown>) => {
        highlights.set(String(item.id), item)
        return {status: 'accepted', item}
      })
      return route.fulfill({json: {results}})
    }
    return route.fulfill({json: {items: [...highlights.values()], next_cursor: '0', has_more: false}})
  }
}
