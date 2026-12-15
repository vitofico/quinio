# Quinio Web reading experience

Base 1fec8444 includes the notebook, queue and profile work on top of 31fec9f4. Work locally in an isolated checkout. No deployment, data migration or account changes.

## Implementation plan

1. Preserve existing routes, local libraries, Android interoperability and capability checks. Reuse storage and translated UI components. Keep private reading data within its account. Provide keyboard and narrow screen access.
2. Work in parallel on the numbered proposals. The shell owns 1–10 and 91–100, Shelf and ReadingLists own 11–20 and 71–80, details owns 21–30, reader owns 31–50, notebook owns 51–60, catalog owns 61–70 and profile owns 81–90. Reuse existing features where available. Prioritize working end-to-end flows and avoid fabricated metrics or unavailable provider actions.
3. Integrate navigation, styling and feature entry points in App. Test each area with Vitest, then run TypeScript, production build with offline bundle, browser regressions and responsive checks. Review privacy, accessibility and remaining gaps. Record actual coverage separately from proposals.

## Implementation record

The numbers refer to the original 100 proposals. The rows describe the implemented behavior and its limits. The redesign builds on the four primary navigation links in the Android-aligned web branch. Home is the default unless a reader chooses Library or their last book. Home and Discover are shortcuts, and Notebook stays accessible from Library, Home and global search.

### Workspace

| Proposals | Behavior |
| --- | --- |
| 1–2 | Home prioritizes the most recently active edition, uses chapter titles when present, and includes reading activity, an upcoming shelf and quotations. Remaining minutes require measured forward reading. |
| 3 | Discover has a dedicated ISBN and series route. Profile retains its own recommendations and statistics. |
| 4, 8 | Ctrl or Command + K opens local search for books, authors, series, subjects, ISBNs, notes and quotations. Arrow keys move through results. Commands navigate or import. Catalog handoff prefills a form, and only selected catalogs receive a submitted search. |
| 5–6 | The desktop rail collapses. Saved searches and collections appear while browsing Library. |
| 7 | Per-workspace scroll memory and per-library shelf filters support returning to a book. Catalog pages still depend on source availability and the existing catalog session. |
| 9–10 | Mobile status links to sync or account controls. Appearance offers Library, Home and the last downloaded book opened in the reader as startup destinations. An explicit URL takes precedence. |

### Library and planning

| Proposals | Behavior |
| --- | --- |
| 11–14 | Cover density, per-book menus, combined filters and expandable series stacks work alongside compact and cover layouts. |
| 15 | Selecting an author scopes the shelf and displays finish counts and recent highlights. The panel uses recent passages because annotations have no favorite flag. |
| 16–18 | Sort by rating, year, progress, local import time or measured word count. The table has configurable columns. Availability distinguishes downloaded, hosted and catalog copies. Older imports and server-only entries can lack a local date. Word counts are opt-in from book details. Missing values sort last for these two local fields. |
| 19–20 | Search normalizes accents and token order with one-edit tolerance on longer nonnumeric words. Fallback covers incorporate subject and author when available. |
| 71–74 | Reading queue supports drag and keyboard reordering, grouped wishes and owned editions, and independent ordered collections. Saved filter combinations act as smart collections. Wishes retain their separate ownership and storage rules. |
| 75–77 | Choose a reading window, plan or pause a book with a note, and view a monthly agenda. The picker omits unknown durations for timed windows. Reminders appear inside Quinio. |
| 78–80 | Offline preparation shows missing, known and unknown sizes, browser quota when available, and individual failures. The picker gives a reason and offers another choice. Seasonal stacks use dated collections. |

### Details and reader

| Proposals | Behavior |
| --- | --- |
| 21–24 | Cover-led book header, measured time estimates, series links and expandable descriptions with a remembered hide option. Local full-text counting is explicit and uses an approximate word or character count. |
| 25–27 | Recorded sessions and available completion or abandonment dates, recent passages, exact-edition jumps, a notebook link and probable edition comparisons. No synthetic reread events or translator names are inferred. |
| 28–30 | Browser-local title and author overrides, related books and accent colors sampled from already loaded cover images. Display changes leave source files and synced metadata alone. |
| 31–34 | Optional idle hiding, a More panel, direct toolbar shortcuts, a live reading sample and sliders for typography, margins and paragraphs. Common tools stay directly accessible. |
| 35–40 | Chapter and book time use an adjustable pace. The footer, named presets, handedness, adaptive spread threshold and keyboard help are configurable. Press ? in the reader. |
| 41–46 | Book map shows proportional chapter bars and marks. Seeking previews opening text and distance. Return navigation, searchable nested contents, current-section indication and grouped search hits support exploration. |
| 47–48 | Lookup requires an explicit external link after a disclosure. It shares at most 300 selected characters. The past-only index counts recurring capitalized terms heuristically. It cannot infer full character identities. |
| 49–50 | More links to local stopping-place estimates. Finishing offers a reflection, passage review and queue, with the existing rating prompt on exit. |

### Notebook

| Proposals | Behavior |
| --- | --- |
| 51–55 | The floating selection bar stays clear of the selection. Color meanings, tags and compound filters organize saved passages. Desktop readers keep the side panel beside the page. |
| 56–57 | Comments support emphasis, lists and HTTPS links while retaining plain-text compatibility. Local links connect passages across books. |
| 58–60 | Resurface a random passage, preview the exact export, and download an attributed PNG quotation in one of three themes. Oversized quotations are declined to avoid clipped exports. |

### Catalog

| Proposals | Behavior |
| --- | --- |
| 61–64 | Find a book combines the local shelf, server copies, selected OPDS sources and outbound store searches. Title and author grouping retains edition-specific actions. A possible ISBN match never substitutes a file for an exact edition. |
| 65–68 | Directory entries show languages, offers and saved status. Persistent filters cover language, subject, period and availability. Source permission is temporary. ISBN scanning is available on supported devices. Compatibility text reflects supported EPUB acquisitions and known limitations. No store purchase, account integration or DRM handling was added. |
| 69–70 | Download activity is shared by the current library with a bounded in-memory history. PDF conversion and batch imports keep their existing lifecycle. Curated shelves include series, older classics and unread books. |

### Profile and reliability

| Proposals | Behavior |
| --- | --- |
| 81–85 | Profile has statistics, taste, recommendations and annual review pages. Interactive daily activity and book drill-down use recorded time or sessions. Genre history uses available completion dates. |
| 86–90 | Explicit ratings and estimates are separate. Readers can exclude a book from local inference and tune recommendation diversity. These controls affect local suggestions. Private book and session reflections live in the browser independently of history deletion, with their own editing and erasure controls. |
| 91–95 | The shell and feature panels share existing theme tokens. Narrow layouts, mobile connection state, current-session sync time, pending work, conflicts, visible focus and keyboard navigation received dedicated changes. |
| 96–97 | Lazy screens have a reduced-motion-aware loading placeholder. Source failures, missing copies and interrupted sync offer context-specific recovery. This does not replace every error emitted by the server. |
| 98 | Collection removal and the last passage deletion can be undone. Passage Undo lasts 12 seconds and restores the current comment but cannot recover older comment revisions erased by deletion. Existing completion and abandonment controls remain reversible. |
| 99–100 | Settings search covers topic names and descriptions. The existing palettes, cover styling and serif display typography carry through Home, Library, details and empty states. |

## Local verification on 15 December 2026

- TypeScript, production build and offline asset checks passed. Startup JavaScript compressed to 171,466 bytes and the offline bundle measured 2,564,554 bytes. Vite still warns about the main minified chunk exceeding 500 kB.
- With the reader benchmark enabled, all 499 Vitest tests passed across 66 files.
- Chromium and WebKit passed 209 functional tests with three conditional skips. The live Android handoff requires its own emulator setup. An interoperability case targets WebKit and Firefox only. No live service or physical camera was used.
- Three Chromium performance checks passed separately with one worker. These covered paging and focus in a 10,000-book library, searching 1,500 books and 5,000 passages, and a 32 MiB illustrated EPUB.
- Independent reviews covered the shell, account isolation, queue, catalog and shelf. Follow-up fixes covered keyboard focus, deleted acquisitions, calendar boundaries, unavailable sources, inferred metadata and offline status.
- Screenshots use a disposable library with fictional books. The lowest measured contrast for fallback cover labels in those examples was 6.10 to 1 after the final CSS adjustment.
- Firefox did not reach the application. Playwright's installed Firefox exited with “Could not find profile folder” using the default, short temporary and explicit project-local profile paths.
- After the cover contrast change, all 36 affected accessibility, Home, Library and book details tests passed again in Chromium and WebKit.
