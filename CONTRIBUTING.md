# Contributing to Quinio / Quinio Server

Thanks for considering a contribution. This is a small, opinionated
project; please read this before opening a PR.

## Ground rules

- **Scope is deliberately narrow.** Quinio is an EPUB reader for people
  using their own books offline, with optional OPDS catalogs and Quinio
  Server. PRs that drag in cloud SDKs, analytics,
  ads, or third-party sync backends will be closed.
- **No telemetry, ever.** Crash reporting, usage analytics, performance
  pingbacks — all out of scope.
- **Optional accounts.** Keep offline reading independent of sign-in.
  Native Quinio accounts and OPDS logins serve separate purposes. Support
  existing Calibre-Web deployments and the [account transition](docs/independent-login-migration.md).
  Discuss additional identity providers before introducing one.

## Translations

Translation fixes and new languages are welcome. See the
[translation guide](docs/translating.md) for the XML-only workflow, scaffold
command, glossary and checks. Translations follow the same license and CLA
requirements as other contributions.

## Development setup

See [`docs/development.md`](docs/development.md). Short version:

### Pre-commit hooks (recommended)

```sh
# One-time install (uses the .pre-commit-config.yaml in the repo).
pip install pre-commit       # or: uv tool install pre-commit
pre-commit install
```

The hooks run on every commit and mirror the cheap parts of CI: ruff
on the server, file hygiene, secret detection. Gradle is intentionally
not in pre-commit (too slow for a hook); CI catches Android build
issues. To run all hooks against the whole tree once:

```sh
pre-commit run --all-files
```

### Build / test


```sh
# Android
scripts/dgradle :app:assembleDebug
scripts/dgradle test
scripts/dgradle lint

# Server
cd server
uv sync --locked --extra dev --python 3.12
uv run --no-sync pytest tests/unit
uv run --no-sync ruff check .
uv run --no-sync ruff format --check .
uv run --no-sync ty check --baseline ty-baseline.json quinio_server quire_server tests
uv run --no-sync pytest
```

Both halves must build and test green before a PR is merged. CI will
tell you if they don't.

## Pull requests

- Branch from `main`. One topic per PR.
- Keep diffs reviewable: under ~400 lines is ideal, under ~800 lines is
  acceptable, beyond that needs a reason.
- Update docs in the same PR as code. Stale docs are worse than missing
  docs.
- For Android UI changes, attach before/after screenshots.
- For server schema changes, include the Alembic migration. Migrations
  are append-only — once shipped, immutable.

## Commit messages

Gitmoji + conventional commits. Examples:

```
:sparkles: feat: add bookmarks sync endpoint
:bug: fix: handle 401 from calibre-web during auth probe
:memo: docs: clarify identity precedence
:white_check_mark: test: cover the alias-merge transaction
:construction_worker: ci: pin actions to commit SHAs
:wrench: chore: bump renovate config
```

Common gitmoji used here: `:sparkles:` (feat), `:bug:` (fix),
`:memo:` (docs), `:white_check_mark:` (tests), `:construction_worker:`
(CI), `:wrench:` (chore), `:construction:` (scaffolding / WIP),
`:art:` (refactor/style), `:fire:` (removals), `:lock:` (security),
`:page_facing_up:` (legal/license).

## Identity rules for Android, Python and the web

Update [the shared fixtures](core/identity/src/test/resources/identity/) with any
change to identifier normalization. The server links to those cases through
`server/fixtures/identity`. Keep all three consumers compatible in one PR.

| Implementation | Focused check |
|---|---|
| [Kotlin](core/identity/) | `scripts/dgradle :core:identity:test` |
| [Python](server/quinio_server/core/identity.py) | From `server/`, run `uv run --no-sync pytest tests/unit/test_identity.py` |
| [Browser](web/src/books/epub.ts) | `pnpm --dir web exec vitest run src/books/epub.test.ts` |

Normalization and sampling raw EPUB bytes are separate operations. Android
and the browser compute sampled hashes. Verify both small and large reference
inputs, retain older hash versions and test mixed-version sync before
changing how the server interprets identity.

## Tests

- New behaviour needs a test. Bug fixes need a regression test.
- For the server, prefer integration tests against the real Postgres
  testcontainer over mock-heavy unit tests.
- Use Robolectric for Android module and Compose state tests. For changes to
  passage selection, locators or sync, consult the
  [validation map](docs/development.md#continuous-integration) and
  [real device handoff](docs/web-review-validation.md#real-androidbrowser-handoff).
  Run the current and pinned emulator jobs through **Real Android and browser
  handoff** in Actions when a PR does not trigger them. The repository bridge
  checks wire compatibility. A separate current-client smoke checks the actual picker.

### Load-bearing regressions (don't break these)

- **`tests/integration/test_cache_key_audit.py`** splits the audit into
  two parametrize lists (PR2, 2026-05-16):
  - **`SHARED_CACHE_TABLES`** (`book_insights`, `external_source_cache`,
    `book_themes` (PR3, 2026-05-17), plus future shared-cache tables):
    rows reused across every tenant requesting the same identity + model +
    prompt + tone + language. Carry **no** principal columns (`user_id`,
    `tenant_id`, `subject`, `principal_id`). The cross-tenant cache-hit
    property is load-bearing for hosted Quinio Cloud AI economics. Any PR
    that adds a tenant column to a shared cache, or adds a new shared
    cache without registering it in this list, will break it on purpose.
    Per-call audit data goes on `ai_generation_log` instead.
  - **`SCOPED_ALIAS_TABLES`** (`insight_identity_aliases`): rows whose
    `user_id` is INTENTIONAL cache-key scoping, NOT a tenant-leak. The
    inverse-property test asserts `user_id` IS present on these tables,
    so removing it (which would let user A's OPDS aliases bleed into
    user B's catalog) fails loudly. `tenant_id` / `subject` /
    `principal_id` remain forbidden — only `user_id` is allow-listed.
- **`tests/integration/test_modes.py`** boots the app in each of the
  three deploy modes (full / sync-only / AI-only) against a fresh DB
  and verifies the router set and migration heads. New routers must
  declare their mode gate.
- **`tests/unit/test_ai_identity_resolution.py`** locks in the PR2
  identity-resolution semantics: canonical short-circuit, user-scoped vs
  global alias scope (`SCOPE_BY_SCHEME`), and `AliasConflict` on
  disagreeing canonicals. Any change to the alias scope rules or the
  resolution order must update this test deliberately.

### Cache-version checklist (server + Android together)

Review each dimension independently on every cache-affecting PR. Explain
which changed and why the others remain compatible.

- For prompt changes, update the relevant [prompt version](server/quinio_server/core/ai/prompts.py).
  `PROMPT_VERSION` controls book insights and `READER_PROFILE_PROMPT_VERSION`
  controls profiles. Check the service cache and Android's resolved prompt
  version in [AiDtos](data/ai/src/main/java/io/theficos/ereader/data/ai/AiDtos.kt).
- For response shape changes, review
  [BookInsightPayload.schema_version](server/quinio_server/api/ai_schemas.py)
  and update payload compatibility in Android and the web. Test reading old
  cached payloads and new ones. A prompt-only edit can retain the payload version.
- For a stored Room schema change, bump
  [EReaderDatabase](data/local/src/main/java/io/theficos/ereader/data/local/db/EReaderDatabase.kt),
  register and test a forward migration and export the new schema under
  `data/local/schemas/`. A wire-only change requires no Room migration when
  storage remains compatible.

`book_insights` unique indexes already cover `(metadata_id, model_id,
prompt_version, tone, language)` plus the `content_hash` variant; the
`service.py` orchestrator lock key must include every dimension that
participates in the cache key.

## Code of Conduct

By participating you agree to the [Code of Conduct](CODE_OF_CONDUCT.md).

## Contributor License Agreement

Before a pull request from any contributor other than the maintainer
can be merged, every such contributor on the PR must sign the [Quinio
Contributor License Agreement](CLA.md) by posting a new comment on the
PR containing **exactly**:

```
I have read version 2.0 of the Quinio Contributor License Agreement and I hereby sign the CLA
```

The maintainer reviews PR comments before merge and will not merge a PR
until every required signer has commented the phrase above. Automation
bots that don't author copyrightable changes (`dependabot[bot]`,
`github-actions[bot]`, `renovate[bot]`) are implicitly exempt.

The CLA does **not** change Quinio's outbound licenses: the Android app
stays Apache-2.0 and Quinio Server stays AGPL-3.0-only. What it does is
let the maintainer also license accepted contributions under other
terms, including proprietary ones for a hosted Quinio service, without
re-collecting permission from every past contributor. See `CLA.md` §4.

## License

The Android app and the other client code are licensed under
[Apache-2.0](LICENSE). Quinio Server, everything under `server/`, is
licensed under [AGPL-3.0-only](server/LICENSE). By Submitting a
contribution You agree it is provided under the license of the part of
the Project it changes and under the terms of [the Quinio CLA](CLA.md).
