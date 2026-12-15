import { bytesToHex, utf8ToBytes } from '@noble/hashes/utils.js'
import { sha256 } from '@noble/hashes/sha2.js'
import type { CatalogPick, Lists } from '../ReadingLists'
import type { OpdsPublication } from './opds'

// Neither the feed URL nor acquisition links belong in preferences. Either may contain a private path.
export function catalogPick(catalogId: string, url: string, publication: OpdsPublication): CatalogPick {
  const id = bytesToHex(sha256(utf8ToBytes(JSON.stringify([catalogId, url, publication.epubHref]))))
  return { id, catalogId, title: publication.title, author: publication.authors.join(', ') }
}

export function enqueuePublication(old: Lists, pick: CatalogPick, bookKey?: string): Lists {
  const catalog = old.catalog ?? []
  if (bookKey) {
    return {
      ...old,
      queue: old.queue.includes(bookKey) ? old.queue : [...old.queue, bookKey],
      catalog: catalog.filter(item => item.id !== pick.id),
    }
  }
  return catalog.some(item => item.id === pick.id) ? old : { ...old, catalog: [...catalog, pick] }
}
