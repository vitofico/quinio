// Rebuild after a runtime dependency, font, or shared notice change with
// node scripts/web-notices.mjs --write from web/. pnpm links transitive
// runtime dependencies next to each installed package's real directory.
import { readFileSync, realpathSync, writeFileSync, readdirSync } from 'node:fs'
import { dirname, join, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'

const root = fileURLToPath(new URL('../', import.meta.url))
const output = join(root, 'src/legal/notices.txt')
const read = file => readFileSync(file, 'utf8').replace(/[ \t]+$/gm, '').trim()
const licenses = new Map()
function collect(directory) {
  const pkg = JSON.parse(read(join(directory, 'package.json')))
  for (const name of Object.keys(pkg.dependencies ?? {}).sort()) {
    const installed = realpathSync(directory === root ? join(root, 'node_modules', name)
      : resolve(dirname(directory), name))
    const {version} = JSON.parse(read(join(installed, 'package.json')))
    const id = name + '@' + version
    if (licenses.has(id)) continue
    const text = read(join(installed, 'LICENSE'))
    if (!text) throw new Error('Empty license for ' + id)
    licenses.set(id, text)
    collect(installed)
  }
}
collect(root)
const fonts = ['Lora', 'Literata']
const text = [
  'Quinio Web',
  'Browser runtime dependencies\n' + [...licenses.keys()].join('\n'),
  'Bundled browser fonts\n' + fonts.join('\n'),
  'Client license', read(join(root, '../LICENSE')),
  'Shared Quinio project notice (also covers Android and server components)', read(join(root, '../NOTICE')),
  ...[...licenses].flatMap(([name, license]) => [name, license]),
  ...fonts.flatMap(name => [name, read(join(root, '../reader/src/main/assets/fonts/OFL-' + name + '.txt'))]),
].join('\n\n') + '\n'

if (process.argv.includes('--write')) {
  writeFileSync(output, text)
} else {
  if (readFileSync(output, 'utf8') !== text) {
    throw new Error('Browser notices changed. Run node scripts/web-notices.mjs --write from web/ and review the diff.')
  }
  const assets = readdirSync(join(root, 'dist/assets'))
  for (const asset of assets.filter(name => /\.(woff2?|ttf|otf)$/i.test(name))) {
    if (!fonts.some(name => asset.startsWith(name + '-'))) throw new Error('Missing font notice for ' + asset)
  }
  for (const name of fonts) {
    if (!assets.some(asset => asset.startsWith(name + '-'))) throw new Error('Unused browser font entry ' + name)
  }
}
