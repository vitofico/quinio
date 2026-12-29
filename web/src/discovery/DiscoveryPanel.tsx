import { WantToRead } from "./WantToRead";
import { affinityReason } from "./affinityText";
import { english, type Translate } from "./translation";
import { useCallback, useEffect, useRef, useState, type ReactNode } from "react";
import { discoveryJson, insightBundle, jsonBody, type InsightMetadata } from "./api";
import { ReaderProfilePanel } from "./AiSettings";
import { ReadingStatisticsPanel } from "./ReadingStatisticsPanel";
import type { ReadingActivitySync } from "./useReadingActivitySync";
import type { Highlight, Replica } from "../data";
import type { TasteEstimate } from "./taste";
import { profileLabels } from "./profileLabels";
import { YearReview } from "./YearReview";
import { CameraScan, supportsCameraScanning } from "./CameraScan";
import { Icon } from "../icons";
import { InsightPanel, type AiPanelProps } from "./Insights";
import { localLibraryStats, lookupIsbn, normalizeIsbn, readingStatus, seriesContinuation, type DiscoveryBook } from "./books";
import { themeLabel } from "./themes";

type DiscoveryPanelProps = AiPanelProps & {
  page?: string;
  lang?: string;
  highlights?: readonly Highlight[];
  estimates?: ReadonlyMap<string, TasteEstimate>;
  books: readonly DiscoveryBook[];
  syncAvailable?: boolean;
  readingStorage?: Replica;
  readingSync?: ReadingActivitySync;
  tasteProfile?: ReactNode;
  onOpenBook?: (bookId: string) => void;
};

type ServerStats = {
  total_books: number;
  finished_count: number;
  in_progress_count: number;
  abandoned_count: number;
  top_authors: { name: string; count: number }[];
  top_themes: { theme: string; count: number }[];
  themes_caveat: string;
};

function statusText(status: string, t: Translate): string {
  return t(status === "in_progress" ? "In progress" : status);
}

type Affinity = {
  owned?: { in_library: boolean; reading_status: string } | null;
  score?: number | null;
  band: string;
  reasons: { message: string }[];
};

const profilePages = [
  ["statistics", "Statistics"],
  ["tastes", "My tastes"],
  ["recommendations", "Recommendations"],
  ["review", "review"],
] as const;

export function DiscoveryPanel({ page, books, lang = "en", highlights, estimates, onOpenBook, request, aiAvailable, syncAvailable = true, readingStorage, readingSync, tasteProfile, t = english }: DiscoveryPanelProps) {
  if (page === "discover") return <section className="discovery-panel profile-pages">
    <IsbnLookup readingStorage={readingStorage} books={books} onOpenBook={onOpenBook} request={request} aiAvailable={aiAvailable} syncAvailable={syncAvailable} t={t} />
    <ContinueSeries books={books} onOpenBook={onOpenBook} t={t} />
    <a href="#/profile/recommendations">{t("Recommendations")}</a>
  </section>;
  const active = profilePages.find(([key]) => key === page)?.[0] ?? "statistics";
  return (
    <section className="discovery-panel profile-pages">
      <nav className="profile-tabs" aria-label={t("Profile")}>
        {profilePages.map(([key, title]) => (
          <a key={key} href={`#/profile/${key}`} aria-current={active === key ? "page" : undefined}>{key === "review" ? profileLabels(lang)("review") : t(title)}</a>
        ))}
      </nav>
      {active === "review" ? <YearReview storage={readingStorage} sessions={readingSync?.snapshot?.sessions} lang={lang} t={t} books={books}
        estimates={estimates} highlights={highlights} open={onOpenBook} /> : active === "statistics" ? <>
        {readingStorage && <ReadingStatisticsPanel ids={new Set(books.map(b => b.id))} open={onOpenBook} storage={readingStorage} sync={readingSync} t={t} />}
        <LibraryStats books={books} request={syncAvailable ? request : undefined} t={t} />
      </> : active === "tastes" ? tasteProfile : <>
        {tasteProfile}
        <ContinueSeries books={books} onOpenBook={onOpenBook} t={t} />
        {syncAvailable && <ReaderProfilePanel library={{books, onOpenBook}} request={request} aiAvailable={aiAvailable} t={t} />}
        <IsbnLookup readingStorage={readingStorage} books={books} onOpenBook={onOpenBook} request={request} aiAvailable={aiAvailable} syncAvailable={syncAvailable} t={t} />
      </>}
    </section>
  );
}

function LibraryStats({ books, request, t = english }: DiscoveryPanelProps) {
  const [syncedStats, setSyncedStats] = useState<{ request: NonNullable<typeof request>; stats: ServerStats }>();
  const local = localLibraryStats(books);
  const synced = syncedStats?.request === request ? syncedStats?.stats : undefined;
  const stats = synced ?? local;
  const authors = synced?.top_authors.map(({ name, count }) => ({ author: name, count })) ?? local.top_authors;

  useEffect(() => {
    if (!request) return;
    const controller = new AbortController();
    void discoveryJson<ServerStats>(request, "/library/v1/stats", { signal: controller.signal })
      .then((stats) => {
        if (!controller.signal.aborted) setSyncedStats({ request, stats });
      })
      .catch(() => undefined);
    return () => controller.abort();
  }, [request]);

  return (
    <section className="discovery-panel panel">
      <h3>{t("Library stats")}</h3>
      <p className="muted">{t(synced ? "Connected library" : "Library on this device")}</p>
      <dl className="discovery-stats">
        <div><dt>{t("Books")}</dt><dd>{stats.total_books}</dd></div>
        <div><dt>{t("Finished")}</dt><dd>{stats.finished_count}</dd></div>
        <div><dt>{t("In progress")}</dt><dd>{stats.in_progress_count}</dd></div>
        <div><dt>{t("Abandoned")}</dt><dd>{stats.abandoned_count}</dd></div>
      </dl>
      {authors.length > 0 && <details><summary>{t("Top authors")}</summary><ul>{authors.map(({ author, count }) => <li key={author}>{author} · {count}</li>)}</ul></details>}
      {!!synced?.top_themes.length && (
        <details>
          <summary>{t("Top themes")}</summary>
          <ul>{synced.top_themes.map(({ theme, count }) => <li key={theme}>{themeLabel(theme, t)} · {count}</li>)}</ul>
          <p>{t(synced.themes_caveat)}</p>
        </details>
      )}
    </section>
  );
}

function ContinueSeries({ books, onOpenBook, t = english }: DiscoveryPanelProps) {
  const continuation = seriesContinuation(books);
  if (!continuation.length) return null;
  return (
    <section className="discovery-panel panel">
      <h3>{t("Continue a series")}</h3>
      <ul>{continuation.map((book) => (
        <li key={book.id}>
          {onOpenBook ? <button className="link" onClick={() => onOpenBook(book.id)}>{book.title}</button> : book.title}
          {" · "}{book.seriesName} #{book.seriesPosition}
        </li>
      ))}</ul>
    </section>
  );
}

function IsbnLookup({ readingStorage, books, onOpenBook, request, aiAvailable, syncAvailable = true, t = english }: DiscoveryPanelProps) {
  const [input, setInput] = useState("");
  const [scanning, setScanning] = useState(false);
  const [busy, setBusy] = useState(false);
  const [message, setMessage] = useState("");
  const [error, setError] = useState("");
  const [metadata, setMetadata] = useState<InsightMetadata>();
  const [affinity, setAffinity] = useState<{ request: NonNullable<typeof request>; result?: Affinity }>();
  const operation = useRef<AbortController | undefined>(undefined);

  useEffect(() => () => {
    operation.current?.abort();
  }, [request, syncAvailable]);

  const lookup = useCallback(async (raw: string) => {
    const isbn = normalizeIsbn(raw);
    operation.current?.abort();
    setBusy(false);
    setError("");
    setMessage("");
    setMetadata(undefined);
    setAffinity(undefined);
    if (!isbn) {
      setError("Enter a valid ISBN-10 or ISBN-13.");
      return;
    }
    const controller = new AbortController();
    operation.current = controller;
    setBusy(true);
    try {
      const found = await lookupIsbn(isbn, controller.signal);
      if (controller.signal.aborted) return;
      if (!found) {
        setMessage("Open Library has no record for this ISBN.");
        return;
      }
      setMetadata(found);
      if (request && syncAvailable) {
        try {
          const result = await discoveryJson<Affinity>(request, "/library/v1/affinity", jsonBody("POST", {
            identity: { metadata_id: `isbn:${isbn}`, isbn },
            bundle: insightBundle(found),
          }, controller.signal));
          if (!controller.signal.aborted) setAffinity({ request, result });
        } catch {
          if (!controller.signal.aborted) setAffinity({ request });
        }
      }
    } catch {
      if (!controller.signal.aborted) setError("Open Library could not be reached. Check your connection and retry.");
    } finally {
      if (operation.current === controller) {
        operation.current = undefined;
        setBusy(false);
      }
    }
  }, [request, syncAvailable]);

  const scanned = useCallback((isbn: string) => {
    setInput(isbn);
    setScanning(false);
  }, []);

  const isbn = normalizeIsbn(metadata?.isbn);
  const owns = isbn ? books.find((book) => normalizeIsbn(book.isbn) === isbn) : undefined;
  const affinityResult = syncAvailable && affinity?.request === request ? affinity?.result : undefined;

  return (
    <section className="discovery-panel panel">
      <h3>{t("Look up an ISBN")}</h3>
      <p className="muted">{t("Lookup sends the ISBN to Open Library.")}</p>
      {syncAvailable && request && <p>{t("Your connected library checks ownership and reading affinity.")}</p>}
      {scanning && <CameraScan t={t} onScan={scanned} onClose={() => setScanning(false)} />}
      <form className="isbn-form" onSubmit={(event) => { event.preventDefault(); void lookup(input); }}>
        <label>{t("ISBN")}<input value={input} inputMode="numeric" onChange={(event) => setInput(event.target.value)} autoComplete="off" /></label>
        <div className="discovery-actions">
          <button className="primary" disabled={busy || !input.trim()}>{t("Look up on Open Library")}</button>
          {supportsCameraScanning() && !scanning && (
            <button type="button" onClick={() => setScanning(true)}><Icon name="scan" />{t("Scan barcode")}</button>
          )}
          {busy && <button type="button" onClick={() => operation.current?.abort()}>{t("Cancel lookup")}</button>}
        </div>
      </form>
      {busy && <p role="status">{t("Looking up edition…")}</p>}
      {message && <p role="status">{t(message)}</p>}
      {error && <p role="alert">{t(error)}</p>}
      {readingStorage && <WantToRead storage={readingStorage} metadata={metadata} books={books} onOpenBook={onOpenBook} t={t} />}
      {metadata && isbn && (
        <article>
          <img className="discovery-cover" src={`https://covers.openlibrary.org/b/isbn/${isbn}-M.jpg?default=false`} alt="" referrerPolicy="no-referrer" onError={(event) => { event.currentTarget.hidden = true; }} key={isbn} />
          <h4>{metadata.title}</h4>
          {metadata.author && <p>{metadata.author}</p>}
          {owns && (
            <p>
              {t("In your library")} · {statusText(readingStatus(owns), t)}
              {onOpenBook && <> · <button onClick={() => onOpenBook(owns.id)}>{t("Open book")}</button></>}
            </p>
          )}
          {!owns && affinityResult?.owned?.in_library && <p>{t("In your connected library")} · {statusText(affinityResult.owned.reading_status, t)}</p>}
          {affinityResult && (
            <div>
              <h4>{t("Reading affinity")}</h4>
              <p>{affinityResult.band === "unknown" ? t("More reading history is needed to estimate affinity.") : `${t(affinityResult.band)}${affinityResult.score != null ? ` · ${affinityResult.score}` : ""}`}</p>
              {!!affinityResult.reasons.length && <ul>{affinityResult.reasons.map((reason, index) => <li key={index}>{affinityReason(reason.message, t)}</li>)}</ul>}
            </div>
          )}
          {syncAvailable && affinity?.request === request && affinity && !affinityResult && <p>{t("Reading affinity is unavailable on this connection.")}</p>}
          <InsightPanel t={t} request={request} aiAvailable={aiAvailable} identity={{ metadata_id: `isbn:${isbn}`, isbn }} metadata={metadata} />
        </article>
      )}
    </section>
  );
}
