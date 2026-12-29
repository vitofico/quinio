/** A file named after its book, such as "Dune - notes.md", or `fallback` when the title gives no name. */
export function bookFile(title: string | null | undefined, ending: string, fallback: string) {
  const name = [...(title ?? '').replace(/[\\/:*?"<>|\u0000-\u001f]+/g, ' ').replace(/\s+/g, ' ').trim()].slice(0, 100).join('').trim()
  return name ? name + ending : fallback
}

/** Keep the object URL long enough for browsers to start their download. */
export function saveEpubCopy(blob: Blob, title: string) {
  const url = URL.createObjectURL(blob)
  const anchor = document.createElement('a')
  anchor.href = url
  anchor.download = bookFile(title, '.epub', 'quinio.epub')
  document.body.append(anchor)
  anchor.click()
  anchor.remove()
  window.setTimeout(() => URL.revokeObjectURL(url), 30_000)
}
