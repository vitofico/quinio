import { gzipSync } from 'node:zlib';

/** Account for actual startup tags separately from the entire offline installation. */
export function bundleMetrics(files) {
  const html = files.get('index.html')?.toString() ?? '';
  const startup = new Set([...html.matchAll(/(?:src|href)=["']([^"']+\.js)["']/g)]
    .map(match => match[1].replace(/^\/quire\//, '').replace(/^\//, '')));
  const assets = [...files].map(([path, bytes]) => ({path, bytes: bytes.length,
    gzipBytes: gzipSync(bytes).length, startup: startup.has(path)}));
  const total = values => values.reduce((sum, item) => sum + item.bytes, 0);
  return {
    startupJsGzipBytes: assets.filter(item => item.startup).reduce((sum, item) => sum + item.gzipBytes, 0),
    offlineBytes: total(assets),
    fontsBytes: total(assets.filter(item => /\.(?:ttf|otf|woff2?)$/.test(item.path))),
    imageBytes: total(assets.filter(item => /\.(?:webp|png|jpe?g|svg)$/.test(item.path))),
    assets,
  };
}
export function checkBundle(metrics, budgets) {
  for (const [name, maximum] of Object.entries(budgets)) {
    if (!Number.isFinite(metrics[name])) throw new Error(`Unknown bundle metric: ${name}`);
    if (metrics[name] > maximum) throw new Error(`${name}: ${metrics[name]} exceeds budget ${maximum}`);
  }
}
