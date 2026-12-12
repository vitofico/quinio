const stores = ['books', 'epubs', 'library', 'progress', 'highlights', 'localProgress', 'localHighlights', 'queue', 'settings'] as const
export type Store = (typeof stores)[number]

export function result<T>(request: IDBRequest<T>): Promise<T> {
  return new Promise((resolve, reject) => {
    request.onsuccess = () => resolve(request.result)
    request.onerror = () => reject(request.error)
  })
}

export async function openStorage(namespace: string): Promise<IDBDatabase> {
  const request = indexedDB.open(`quire-web:${namespace}`, 2)
  request.onupgradeneeded = (event) => {
    if (event.oldVersion < 1) for (const store of stores) request.result.createObjectStore(store)
    if (event.oldVersion < 2) {
      const tx = request.transaction!
      tx.objectStore('books').createIndex('metadata', 'book.metadata_id')
      tx.objectStore('library').createIndex('metadata', 'metadata_id')
    }
  }
  return new Promise<IDBDatabase>((resolve, reject) => {
    let blocked = false
    request.onblocked = () => {
      blocked = true
      reject(new Error('Close other Quinio tabs and reload to upgrade this library.'))
    }
    request.onerror = () => reject(request.error)
    request.onsuccess = () => {
      const db = request.result
      if (blocked) return db.close()
      db.onversionchange = () => db.close()
      resolve(db)
    }
  })
}

export async function transaction<T>(
  db: IDBDatabase,
  names: Store[],
  mode: IDBTransactionMode,
  action: (store: (name: Store) => IDBObjectStore) => Promise<T>,
): Promise<T> {
  const tx = db.transaction(names, mode)
  const completion = new Promise<void>((resolve, reject) => {
    tx.oncomplete = () => resolve()
    tx.onabort = () => reject(tx.error ?? new Error('Storage transaction aborted'))
  })
  try {
    const [value] = await Promise.all([action((name) => tx.objectStore(name)), completion])
    return value
  } catch (error) {
    try {
      tx.abort()
    } catch {
      // A failed request can already have aborted the transaction.
    }
    throw error
  }
}

export const pausePending = 'pause-pending:'
export const prefixRange = (prefix: string) => IDBKeyRange.bound(prefix, prefix + '\uffff')

export function clearStorage(db: IDBDatabase, discardPending: boolean): Promise<void> {
  return transaction(db, [...stores], 'readwrite', async (store) => {
    if (!discardPending && (await result(store('queue').count()) > 0 ||
        await result(store('settings').count(prefixRange(pausePending))) > 0 ||
        (await result<Array<{syncRefused?: boolean; deleted_at?: number}>>(store('localHighlights').getAll()))
          .some(row => row.syncRefused && row.deleted_at == null))) {
      throw new Error('Changes are waiting to sync')
    }
    await Promise.all(stores.map((name) => result(store(name).clear())))
    // A warm version-one tab may have cached records with no revision marker.
    // Publish a fresh generation even when clearing a previously unversioned store.
    const generation = crypto.randomUUID()
    await Promise.all(stores.map(name => result(store('settings').put(generation, 'snapshot-revision:' + name))))
  })
}
