const markup = /<\/?[a-z][^>]*>|<!--|&(?:#\d+|#x[\da-f]+|[a-z][a-z\d]*);/i
const blocks = 'address,article,blockquote,br,dd,div,dl,dt,figure,h1,h2,h3,h4,h5,h6,hr,li,ol,p,pre,section,table,td,th,tr,ul'

/** A description written in HTML as prose, on one line. Text without markup stays as it is. */
export function plainText(description: string): string {
  if (!markup.test(description)) return description
  // A parsed document is inert: it runs no script and loads no image.
  const { body } = new DOMParser().parseFromString(description, 'text/html')
  body.querySelectorAll('script,style').forEach(element => element.remove())
  body.querySelectorAll(blocks).forEach(element => { element.before(' '); element.after(' ') })
  return (body.textContent ?? '').replace(/\s+/g, ' ').trim()
}
