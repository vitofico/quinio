# Web reader and notebook follow-up

The reader now saves a provisional location on every deliberate turn and owns its pending refinement through one capture lifecycle. Preview jumps do not replace reading progress. OPF page progression controls physical navigation independently of text direction; package language supplies the fallback for assistive reading.

Find shows chapter/context, pages its result list, flags skipped chapters and offers additional 1,000-match batches. Its edition-scoped text cache has a two-million-character bound and disappears when the reader closes. Broken passage locations can be relinked only by an explicit candidate choice; the original locator remains available through Undo. Named bookmarks are separate from the pause question.

Notebook selection and Markdown/versioned JSON export work without AI or an account. Exports follow the current search or explicit selection and can omit comments and locators. Deleted passages are excluded. Comment versions remain local to the account namespace: at most five distinct older nonblank comments per passage, expiring after 30 days, purged on the next read, edit or application open. Deleting a passage erases its history. History can also be erased explicitly.

Pause sharing is off by default for each account and edition. Enabling it uses `/library/v1/pause/{content_hash}`, separate from progress. The server accepts a 4,000-character note and 1,500-character excerpt; writes compare the expected revision and preserve revisioned deletion markers. Divergent local and server edits require a choice. Turning sharing off aborts/fences in-flight client work and retains the server copy; remove the shared pause while sharing is on to erase that copy. Account export and erasure include the new table. The schema migration is `progress_010`; deploy all later migrations normally. Android's adapter uses the same contract.

Updates wait until controlled tabs close; no worker activation or page listener forces a reload over an editor. The offline cache retains one prior public build, bounded to two builds during the transition.

## Storage and replay

Snapshots reuse unchanged raw payloads only after reading durable per-store revisions in the same IndexedDB transaction. A locator write therefore does not reread unchanged notebook or cover records, including after another tab writes. The public Replica facade remains; the ordered push plan and complete acknowledgement validation live in `web/src/data/replay.ts`. Library admission remains isolated before reading mutations. Compatible progress/highlight writes batch up to 100 items or roughly 512 KB. Incomplete/mismatched acknowledgements delete no queued edits, and compare-and-acknowledge preserves newer concurrent edits.

Progress cursors advance atomically with applied rows. Initial reads, pushed progress and repair use a complete snapshot; servers without cursors fall back to complete reads. Closing a namespace aborts further replay.

## Measurements and checks

Commands for focused verification:

```sh
pnpm --dir web exec vitest run src/reader src/notebook.test.ts src/Passages.test.tsx src/data/replica.test.ts src/data/commentHistory.test.ts src/data/replay.test.ts src/offlineUpdate.test.ts scripts/bundle-metrics.test.mjs
pnpm --dir web exec tsc --noEmit
QUINIO_READER_BENCHMARK=1 pnpm --dir web exec vitest run src/reader/reader.benchmark.test.ts
```

The benchmark compares identical ordered results and snippet contexts across
200 synthetic chapters and five queries. Four rounds alternate the default cache
and a zero budget, reporting both median times in the platform temporary directory
or `QUINIO_BENCHMARK_OUTPUT`. Desktop jsdom timings do not predict phone latency.
A separate 30-query normalization workload measured approximately 1,020/13,001 ms at 5,000/50,000 passages before caching and 980/6,714 ms after caching. Actual browser search remains covered by the existing performance fixture.

The production build emits `bundle-metrics.json` with sizes for each asset, including fonts and images. The release candidate measured 204,976 bytes of gzipped startup JavaScript and 2,255,463 bytes of precached files. The limits are 210,000 and 4,000,000 bytes respectively.

The shelf keeps all results mounted up to 1,500 matches. Above that, pages of 250 bound the number of cover listeners and DOM nodes. Search, sorting and bulk actions still use the full set. The 10,000-book Chromium test exercises keyboard paging, return focus, search and the option to show every book.

The illustrated EPUB test uses an on-disk 32 MiB fixture. Playwright buffer uploads inflated the initial aggregate browser RSS by hundreds of MiB in local trials. The test samples process RSS separately during import and reading, decodes the final chapter offline and measures memory again after closing. RSS includes browser caches and shared pages. Use it to compare like-for-like runs. The first-chapter and heap budgets remain enforced. Hardware with constrained memory still needs separate validation.

## Real Android/browser handoff

`.github/workflows/reader-handoff.yaml` runs on changes to the handoff tests, weekly, on explicit dispatch and before Android tagging on main. It uses a disposable PostgreSQL instance, current packaged server/browser, an Android 35 emulator and both current and pinned `v2026.12.10.423` client production code. The current test-only bridge is added to the older checkout; production sources remain pinned.

The bridge imports the identical synthetic EPUB, opens its actual Readium view, captures the installed structural-anchor script's result, and saves an offline annotation through production repositories. Removing `adb reverse` cuts the actual loopback transport (Wi-Fi toggles alone would not). After reconnect, the current browser imports the same archive, resolves the Android passage, changes its comment and chapter, and waits for real server state. Android is disconnected again, then reconnected to verify exact text, note and position. API replies are not mocked. After reconnect, an emulator UI check opens the book to the second chapter
and follows the returned note back to the original passage. The deterministic
bridge bypasses the selection toolbar. A separate current-client test uses the
toolbar, edits a comment, saves it, and reopens the notebook offline.

Local static checks do not qualify the emulator lane. Before release, verify both matrix entries passed for the candidate. Dispatch the workflow if the pull request did not trigger it. Retain the instrumentation logs and Playwright traces on failure; all accounts, credentials and data in this lane are disposable and must never target an operator's server.
