<p align="center">
  <img src="docs/assets/readme-cover.svg" alt="Quinio's italic q surrounded by marbled ink." width="100%">
</p>

<h1 align="center">Quinio</h1>

<p align="center">
  <strong>Lose yourself. Keep your place.</strong>
</p>

<p align="center"><em><a href="#why-quinio">Formerly Quire.</a></em></p>

<p align="center">
  An EPUB reader for Android and the web, for the library you keep.<br>
  Import your books, browse OPDS catalogs, and sync your place through a server you own.<br>
  No telemetry. Optional AI, off by default.
</p>

<p align="center">
  <a href="https://github.com/vitofico/quinio/actions/workflows/android-ci.yaml"><img src="https://github.com/vitofico/quinio/actions/workflows/android-ci.yaml/badge.svg" alt="Android CI"></a>
  <a href="https://github.com/vitofico/quinio/actions/workflows/server-ci.yaml"><img src="https://github.com/vitofico/quinio/actions/workflows/server-ci.yaml/badge.svg" alt="Server CI"></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/app-Apache_2.0-blue.svg" alt="App license: Apache 2.0"></a>
  <a href="server/LICENSE"><img src="https://img.shields.io/badge/server-AGPL--3.0--only-blue.svg" alt="Server license: AGPL-3.0-only"></a>
</p>

<p align="center">
  <a href="#install">Install</a> ·
  <a href="#bring-your-books">Bring your books</a> ·
  <a href="#run-your-own-server">Run your own server</a> ·
  <a href="#privacy">Privacy</a>
</p>

<p align="center">
  <a href="docs/assets/readme-library-midnight.webp"><img src="docs/assets/readme-library-midnight.webp" alt="Quinio’s library with a dark theme and a Plain background" width="260"></a>
  &nbsp;&nbsp;
  <a href="docs/assets/readme-reader.png"><img src="docs/assets/readme-reader.png" alt="Reading a real Sherlock Holmes EPUB in Quinio, with the reader's separate page styling" width="260"></a>
</p>

<p align="center"><em>Your shelf, your palette, your reading page. Open a screenshot for the full-resolution view.</em></p>

The screenshots show real public-domain EPUBs imported on a throwaway
emulator; no book files, server addresses or credentials are included. The
[screenshot notes](docs/assets/README.md) say how each was made.

## What Quinio is

- **The Android app** reads EPUBs on your phone or tablet, offline, with no
  account needed.
- **Quinio Web** is the same reader in a browser, served by Quinio Server.
- **Quinio Server** is an optional server you run yourself. It keeps your
  place, highlights and library in step across devices, and can add AI
  features, PDF conversion and book storage if you turn them on.

With them you can read with your own typeface and page colours; get books
from your device, from an OPDS catalog (the feed format that book servers
such as calibre-web and Kavita publish), from free public-domain catalogs or
from a PDF; keep highlights, bookmarks and reading statistics; continue on
one device where you stopped on another; and, if you choose, ask an AI model
about your books and highlights.

## Install

Quinio runs on **Android 8.0 or newer**. Get it from [F-Droid], add the
[GitHub repository to Obtainium][Obtainium-add], or download an APK from
[Releases]. Obtainium follows GitHub Releases. F-Droid rebuilds each release
from source and checks it against the developer-signed APK, on its own
schedule, so it may offer an earlier version.

<a href="https://f-droid.org/packages/io.theficos.quire/">
  <img src="https://fdroid.gitlab.io/artwork/badge/get-it-on.png" alt="Get it on F-Droid" height="80">
</a>
<a href="https://apps.obtainium.imranr.dev/redirect?r=obtainium://add/https://github.com/vitofico/quinio">
  <img src="https://raw.githubusercontent.com/ImranR98/Obtainium/main/assets/graphics/badge_obtainium.png" alt="Get it on Obtainium" height="80">
</a>

The app's package id is still `io.theficos.quire`, so updates install over
earlier Quire versions. On first launch, choose **Connect to my server** to
sign in, or use Quinio offline only and tap **+** to import an EPUB. For
historical Play Protect warnings, see
[#108](https://github.com/vitofico/quinio/issues/108).

Quinio Web needs a Quinio Server: see [Run your own server](#run-your-own-server).

## Reading

- **Make it yours.** Tap the page and open **Aa** for the font, size,
  spacing, margins and page theme. **Settings → Appearance** sets the app
  itself. Choose **Paper / Ink**, **Malachite**, or **Aegean**, then set
  **System**, **Light**, or **Dark** mode and pick a background.
- **Keep a useful shelf.** Search, sort, continue reading, and hide finished
  or abandoned books. Tap a book's info icon, or long-press it, for its
  description, series, publisher, subjects, ISBN, progress and file size.
- **Keep passages.** Turn on Highlight mode to save passages in colour, and
  open **More → Highlights** to browse them and jump back. **Copy as quote**
  adds the title and author. Highlights work offline and sync through Quinio
  Server: see [Reader highlights](docs/reader-highlights.md).
- **Leave yourself a way back.** **More → Pause & resume** saves a bookmark
  with an optional note and shows roughly how much of the book is left to the
  next section or chapter. The bookmark stays on that device: see
  [Pause and return](docs/reader-pause.md).
- **See how you read.** **Profile → Statistics** shows
  reading time, streaks, speed, and how long a book has left at your pace,
  plus your library's counts when you use Quinio Server. Recording is on by
  default and stays on the device unless you turn on **Sync reading
  activity**: see [Reading statistics](docs/reading-statistics.md).
- **Rate a book.** Give it one to five stars in book details or skip the
  optional question when you finish. With enough reading history, Quinio
  estimates enjoyment locally and explains the signals behind the estimate.
  Your own rating takes precedence. Find your [reading profile](docs/reading-statistics.md#ratings-and-estimated-enjoyment)
  under **Profile → My tastes** on Android or **Discover** on the web.
- **Hear from Quinio only if you ask.** **Settings → Habits and goals → Notifications and quiet**
  offers alerts for new books in your catalogs, a daily reading reminder, and
  Do Not Disturb while a book is open. All three are off until you turn them
  on: see [Notifications and quiet](docs/notifications.md).
- **Save a copy.** **Save EPUB as…**, from a book's long-press menu or the
  reader's **More**, puts the file anywhere Android's file picker can write.

**Settings → What's new** lists recent features and where to find them.

<details>
<summary>More screenshots: reader preferences and the loading screen</summary>

<p align="center">
  <a href="docs/assets/readme-reader-preferences.png"><img src="docs/assets/readme-reader-preferences.png" alt="Reader preferences: separate Light, Dark, Sepia and Dark sepia page themes and font families." width="260"></a>
  &nbsp;
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="docs/assets/identity-refinement/loading-ink.png">
    <img src="docs/assets/identity-refinement/loading-paper.png" alt="A real Quinio loading state: the italic q amid theme-tinted marbled ink, a progress indicator and loading status." width="260">
  </picture>
</p>

The marbled ink appears only while the app is actually loading something; it
adds no waiting time.

</details>

## Bring your books

On Android, the menu at the top of **Catalog** switches between your reading
queue, books on your server and saved catalogs. Quinio remembers your choice
for that account. The queue also works offline. Add a book from its library
menu, a catalog or **Profile → Recommendations**. Use **Settings → Downloads
and storage** to restrict automatic searches and downloads to Wi-Fi.

- **From this device.** Tap **Import book** in the library, or open an EPUB shared from
  another app. No server is needed.
- **From an OPDS catalog.** Browse and download plain EPUBs from OPDS 1.x
  (Atom) and OPDS 2 (JSON) feeds. Search and filtering depend on the catalog.
  Save several catalogs under **Settings → Catalogs** and switch between them
  while browsing. When you sign in, your list follows you to other devices. A catalog
  connected on its own, without Quinio Server, keeps your reading place on
  the device only, with no sync or AI.
- **From a free catalog.** **Open catalogs** adds a free, legal catalog of
  public-domain books in one tap, with those in your language first. The list
  holds Project Gutenberg, which covers every language, plus a Spanish and a
  French catalog. Your device, or on the web your Quinio server, then
  contacts that catalog's site.
- **From a bookstore on Android.** In the reading queue, choose **Search bookstores**.
  Pick a book language and purchase region. Check eBooks.com editions in Quinio
  with prices when available, or open a store in your browser. For Unilibro,
  copy and paste the search. Check that the edition offers a downloadable,
  unencrypted EPUB before buying. Watermarked EPUBs are supported.
  Opening a store pauses catalog retries for that title and marks it
  **Awaiting import**. Open or share the downloaded EPUB with Quinio.
  A unique match by edition ISBN or title and author completes the request.
  For uncertain matches, use **Import EPUB** on the queue entry to confirm
  the file manually. Choose **Resume catalog search** if you change your mind.
- **From a PDF.** Share a PDF with Quinio, or add one with **+** in the app
  or in Quinio Web. If your Quinio Server has conversion turned on, it turns
  the PDF into an EPUB in your library. On Android, follow active jobs in
  **Catalog → Reading queue**. Retry failed jobs there or open the queue
  menu for the full conversion history. See [PDF to EPUB](#pdf-to-epub).

A book whose details are a mess (a file name for a title, no cover or
description) can be tidied: see [AI, on your terms](#ai-on-your-terms).

## Sync and accounts

With Quinio Server, your reading place, highlights, library, saved catalogs
and chosen covers follow you between the Android app and Quinio Web.

There are two kinds of login, and they are separate:

- **A Quinio account** is your login to Quinio Server, with its own email and
  password. Sync keeps working even when your book catalog is offline.
- **A Calibre-Web login** is your login to a calibre-web library. Using it
  for Quinio sync is deprecated. Catalog access stays supported. If your
  server allows self-service migration, the app
  offers **Create your Quinio account** once, and your library, progress and
  highlights move to the new account. Quinio Web has the same step under
  **Settings → Account**. The [migration guide](docs/independent-login-migration.md)
  has the reader and operator steps.

To add a device without typing a password, open **Settings → Quinio account →
Add another device** on a signed-in phone, then choose **Scan pairing code**
on the new one. If the server's operator moves it to a new address, a
signed-in app follows it on its next launch.

### Keep your books on the server

If your operator [enables hosted books](docs/configuration.md#hosted-books),
sign in on both devices with the same account.

- **Quinio Web** can upload an EPUB from **More actions → Keep on the server**.
  Another browser can then use **Download from your library**. **Settings →
  Storage and offline** shows usage and offers automatic uploads for new books
  from files and PDFs, off by default. **Remove from the server** deletes the
  hosted file and keeps existing device copies.
- **Android** can download hosted books. Choose **Catalog → Books on
  your server → Keep on device**. Quinio checks the file and opens it for
  offline reading. Removing the download leaves the server copy in place.
  Use the web app to upload or remove a server copy.

## Quinio Web

Quinio Server serves Quinio Web at `/quire/`, or at the root of its own
hostname when the operator sets `QUINIO_SERVER_WEB_AT_ROOT` (old `/quire/`
links keep working). Choose **Import EPUB** (**Import EPUB or PDF** when the
server converts PDFs), or open a catalog from **Catalog**: the server fetches
saved catalogs for the browser, which cannot read most catalogs directly. Once
cached, the app and its books work offline, in that browser profile.

Sign in under **Settings → Account** to sync with Android. A book imported on
another device shows **Open your copy**: select the same EPUB, or download it
from its catalog or, with hosted books, from your library. In **Settings**,
appearance and reading defaults stay in the browser, while AI features and
catalogs come from your account and match your other devices. **Storage and
offline** shows what the browser keeps and protects downloads from cleanup.
Setup is in the [server guide](server/README.md#quinio-web).

## AI, on your terms

AI is **off by default** and each user **opts in**. A server administrator
chooses an OpenAI-compatible endpoint: a local model through Ollama, llama.cpp
or vLLM, or a provider such as OpenAI or OpenRouter. Choosing a provider means
requests go to that provider; self-hosting Quinio Server does not make a
remote model local.

With AI enabled and opted into, on Android and in Quinio Web:

- **Book and catalog insights:** author context, series placement, themes,
  discussion prompts and content advisories, with sources from Wikipedia and
  Open Library, written in your language. Preview a catalog book before
  downloading it.
- **A reader profile:** a short narrative about the books you finished, with
  suggestions. When you generate a profile, the model can also see manual
  ratings previously synced for books already in the profile request.
- **Tidier details and covers:** when a title is really a file name, or a book
  lacks a cover or description, **Improve details** looks it up on Open
  Library, lets the model tidy it, and shows each change beside the current
  one so you keep only what you tick. For the cover, keep the book's own, take
  one from Open Library, use one drawn by Quinio, or ask for a painted one if
  the administrator set up an image provider. Android also does this in the
  background on Wi-Fi, up to 25 books a day, and can restore the originals.
- **Think through your highlights:** choose **Select** in Highlights, tick a
  few passages and ask about them. The answer names the passages it used and
  can be shared as a note. Nothing is saved; only the selected passages, your
  notes on them and the books' titles and authors are sent.

<p align="center">
  <a href="docs/assets/readme-ai-opt-in.webp"><img src="docs/assets/readme-ai-opt-in.webp" alt="Quinio's AI settings: provider and source status, and the per-account opt-in that names the host and model before anything is sent." width="260"></a>
  &nbsp;
  <a href="docs/assets/readme-ai-insight.webp"><img src="docs/assets/readme-ai-insight.webp" alt="A generated insight for Pride and Prejudice: about the book, about the author, series placement and themes." width="260"></a>
  &nbsp;
  <a href="docs/assets/readme-ai-profile.webp"><img src="docs/assets/readme-ai-profile.webp" alt="A generated reader profile: reading counts, top authors and themes, and a narrative about the finished books." width="260"></a>
</p>

Scanning a physical book's ISBN on Android looks it up on Open Library. With
Quinio Server it also tells you whether you already own it and how well it
fits your library, without any AI call.

**Bring your own assistant.** Quinio Server has a read-only MCP endpoint at
`/mcp`. MCP (Model Context Protocol) is a standard way for an AI assistant to
call tools; here the tools let an assistant you connect read your highlights,
your shelf with reading progress and your tidied book details. None can
change anything, and the server makes no model call for them. See
[Agent access](docs/agent-access.md).

Administrators can set per-user budgets and run sync-only, AI-only or full
deployments: see [AI configuration](docs/configuration.md#ai-provider).

## PDF to EPUB

[`converter/`](converter/README.md) holds `quire-convert`, a command-line tool
that turns a text PDF into a reflowable EPUB and checks the result against the
PDF, so lost figures, dropped notes or missing text end up in a report
instead of going unnoticed. Scans, multi-column and right-to-left layouts are
reported as unsupported.

The apps use the same converter through Quinio Server: the server queues the
PDF, a separate worker container with no network access converts it, and the
app downloads the EPUB with a list of any pages that need a look. No model is
used and the PDF goes nowhere else, so it works with AI switched off.
Conversion is off by default; [PDF conversion](docs/configuration.md#pdf-conversion)
turns it on.

## Run your own server

Quinio Server is a FastAPI service backed by Postgres, published as
`ghcr.io/vitofico/quinio-server` (and still as `ghcr.io/vitofico/quire-server`,
its name before the rename). The PDF worker is `ghcr.io/vitofico/quire-convert`.
The Web reader ships inside the server image.

- The [server guide](server/README.md) covers Docker Compose setups, either
  behind a reverse proxy you already run or as a full stack with calibre-web,
  Quinio Server and Caddy for TLS.
- [Configuration](docs/configuration.md) explains every setting, with
  examples, including AI, synced catalogs, PDF conversion, hosted books and
  upgrading a server set up as Quire.

## Privacy

**No telemetry, analytics or crash reporting.**

- Catalog and sync requests go to the catalogs you add and your Quinio
  Server. Book downloads and covers can come from hosts an OPDS feed links to.
- **Sync my ratings** is separate from reading activity and off by default.
  It shares book identifiers, stars or clear markers and update times with
  your Quinio account. Local enjoyment estimates stay on your device.
- Bookstore searches send the title and author to the store you select, with
  the purchase region where supported. Checking editions in the app contacts
  `api.ebooks.com` only when requested. Unilibro uses the system clipboard
  if you choose **Copy search**.
- Scanning or entering an ISBN contacts **Open Library** for details and may
  fetch a cover from `covers.openlibrary.org`, with or without AI opt-in.
- With AI enabled and opted into, Quinio Server contacts the configured model
  endpoint and the public Wikipedia and Open Library APIs. The endpoint may
  be local or a third-party provider chosen by your administrator. Improving
  book details sends the book's details to that endpoint; a painted cover
  sends the title, a few subjects and the start of the description to the
  configured image provider.
- PDF conversion happens on your Quinio Server; the PDF goes nowhere else.
  Books you keep on the server stay on your server, readable only by your
  account.
- Reading statistics stay on the device and in its Android backup, unless you
  turn on **Sync reading activity**, which shares them with your Quinio
  account only. They never go to the AI provider.
- Pause bookmarks stay local by default. If you turn on sharing for an edition
  and account, Quinio sends the note, reading location and nearby passage to
  your server. To remove the server copy, delete the shared pause and let it
  sync before switching sharing off. Switching it off alone keeps the server
  copy. Pause notes make no AI calls. See [Pause and return](docs/reader-pause.md).
- Stored credentials are encrypted with keys protected by **Android
  Keystore**, hardware-backed where the device supports it.

## Why Quinio

Several reading apps share the name Quire. We chose Quinio to make this one
easier to find. A *quinio* is a [quire made from five folded sheets](https://www.uu.se/download/18.2ce255dc18a2623ec1f63856/1694168731954/c_592138-l_1-k_munkhammar-editionerna-eng.pdf#page=20),
so the new name keeps the connection to bookbinding. Update as usual to keep
your books, reading progress, highlights, settings and catalogs. A few
technical names keep the old one so that nothing breaks: the Android package
id, the `/quire/` web path, the `quire-convert` tool and image, and the old
server image name.

Quinio started with a simple need: read an OPDS library on Android and sync
reading progress to a server under the reader's control. The app works on its
own; the companion server adds shared reading state and optional insights.

## Build from source

```sh
# Debug APK, built inside the project's Docker image; no host JDK or Android SDK needed.
scripts/dgradle :app:assembleDebug
# APK at app/build/outputs/apk/debug/app-debug.apk
```

[`docs/development.md`](docs/development.md) covers the module layout, tests,
the server and web setups, CI and releases. The top-level folders are `app/`,
`auth/`, `core/`, `data/` and `reader/` for Android, `web/` for Quinio Web,
`server/` for Quinio Server, `converter/` for the PDF converter and
`catalogs/` for the built-in open catalog list.

## Documentation

- Running a server: [server guide](server/README.md),
  [configuration](docs/configuration.md),
  [moving from a Calibre-Web login](docs/independent-login-migration.md).
- Features in depth: [highlights](docs/reader-highlights.md),
  [pause and return](docs/reader-pause.md),
  [reading statistics](docs/reading-statistics.md),
  [notifications](docs/notifications.md), [agent access](docs/agent-access.md),
  [PDF converter](converter/README.md).
- Internals: [architecture](docs/architecture.md), [sync API](docs/sync-api.md),
  [development](docs/development.md), [releases](docs/release.md),
  [translating](docs/translating.md).

## Make Quinio speak your language

English is the default; Spanish, Italian, French and German are included in
the app and in Quinio Web. Adding a language to the Android app needs only XML
files, with automatic language discovery and completeness checks. The
[translation guide](docs/translating.md) covers corrections, the
`scripts/new-translation` helper and the shared glossary. Native speakers are
welcome to contribute and review the wording.

## Contributing

See [`CONTRIBUTING.md`](CONTRIBUTING.md). In short: gitmoji plus conventional
commits, `scripts/dgradle test` and `cd server && uv run pytest` must pass, and
no telemetry or analytics. External contributors also sign the
[Quinio CLA](CLA.md) on the pull request before it can be merged;
CONTRIBUTING.md has the one-line comment.

## Security

If you find a vulnerability, please follow [`SECURITY.md`](SECURITY.md)
rather than opening a public issue.

## License

The Android app and the other client code are licensed under Apache-2.0: see
[`LICENSE`](LICENSE) and [`NOTICE`](NOTICE). Quinio Server, everything under
[`server/`](server/), is licensed under AGPL-3.0-only: see
[`server/LICENSE`](server/LICENSE). Server code published before 2026-10-20
remains available under Apache-2.0, the license it was released with. The PDF
converter in [`converter/`](converter/) is licensed under AGPL-3.0-only: see
[`converter/LICENSE`](converter/LICENSE). Contributions are accepted under the
[contributor agreement](CLA.md).

## Support

If Quinio is useful to you and you'd like to chip in, you can buy me a coffee:

[![Ko-fi](https://img.shields.io/badge/Ko--fi-Support-FF5E5B?logo=ko-fi&logoColor=white)](https://ko-fi.com/vito507767)

[calibre-web]: https://github.com/janeczku/calibre-web
[Releases]: https://github.com/vitofico/quinio/releases
[F-Droid]: https://f-droid.org/packages/io.theficos.quire/
[Obtainium-add]: https://apps.obtainium.imranr.dev/redirect?r=obtainium://add/https://github.com/vitofico/quinio
[Kavita]: https://www.kavitareader.com/
