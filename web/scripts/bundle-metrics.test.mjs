import assert from 'node:assert/strict';
import { test } from 'vitest';
import { bundleMetrics, checkBundle } from './bundle-metrics.mjs';
test('counts entry/preload scripts separately from lazy code and fonts', () => {
  const metrics = bundleMetrics(new Map([
    ['index.html', Buffer.from('<script src="/quire/assets/index.js"></script><link rel="modulepreload" href="/quire/assets/vendor.js">')],
    ['assets/index.js', Buffer.from('entry')], ['assets/vendor.js', Buffer.from('vendor')],
    ['assets/Reader.js', Buffer.from('lazy')], ['assets/book.ttf', Buffer.alloc(100)],
  ]));
  assert.equal(metrics.fontsBytes, 100);
  assert.equal(metrics.assets.find(item => item.path === 'assets/Reader.js').startup, false);
  assert.equal(metrics.startupJsGzipBytes, metrics.assets.filter(item => item.startup).reduce((sum, item) => sum + item.gzipBytes, 0));
  assert.throws(() => checkBundle(metrics, {offlineBytes: 1}), /exceeds budget/);
  assert.doesNotThrow(() => checkBundle(metrics, {offlineBytes: metrics.offlineBytes}));
});
