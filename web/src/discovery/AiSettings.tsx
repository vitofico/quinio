import { AiAllowance } from "./AiAllowance";
import { english, interpolate, type Translate } from "./translation";
import { useCallback, useEffect, useId, useRef, useState } from "react";
import { fold } from "../locales";
import { Setting, SwitchSetting } from "../settings/Settings";
import {
  type AiConfig, type DiscoveryRequest, type Preferences, type Profile, type Recommendation,
  discoveryJson, isHttpStatus, jsonBody, publicLink, requestMessage, translateRequestMessage,
} from "./api";
import { applyAiPreferences, missingProvider, refreshAiState, useAiState } from "./aiState";
import { useAiOperation } from "./aiOperation";
import { type AiPanelProps, Citations } from "./Insights";

const toneOptions = { neutral: "Neutral", enthusiastic: "Enthusiastic", scholarly: "Scholarly", casual: "Casual" };
/** The languages the Android app offers for insights, each named in itself. */
export const insightLanguages: Record<string, string> = {
  auto: "Auto", en: "English", zh: "中文", hi: "हिन्दी", es: "Español", ar: "العربية", fr: "Français",
  pt: "Português", ru: "Русский", ja: "日本語", de: "Deutsch", ko: "한국어", it: "Italiano", tr: "Türkçe",
  pl: "Polski", nl: "Nederlands", uk: "Українська", sv: "Svenska", vi: "Tiếng Việt", id: "Bahasa Indonesia",
};

/** AI features for the signed-in account: the same account preferences the Android app reads and writes. */
export function AiSettingsPanel({ request, aiAvailable, t = english }: AiPanelProps) {
  const { settings, error } = useAiState(request, aiAvailable);
  if (!request) return <p>{t("Connect an account to manage AI features.")}</p>;
  if (aiAvailable === false || settings?.config.configured === false) return <p>{t("AI is unavailable on this server.")}</p>;
  if (error && !settings) {
    return <p role="alert">{translateRequestMessage(t, error)} <button type="button" onClick={() => void refreshAiState(request)}>{t("Retry")}</button></p>;
  }
  if (!settings) return <p role="status" className="hint">{t("Checking AI settings…")}</p>;
  return <PreferenceForm request={request} t={t} config={settings.config} preferences={settings.preferences} />;
}

/** One save at a time; edits made while saving are coalesced into the latest choice. */
function PreferenceForm({ request, config, preferences, t }: {
  request: DiscoveryRequest;
  config: AiConfig;
  preferences: Preferences;
  t: Translate;
}) {
  const [shown, setShown] = useState(preferences);
  const [failed, setFailed] = useState("");
  // What the server holds: what a refused change goes back to.
  const saved = useRef(preferences);
  const queued = useRef<Preferences | undefined>(undefined);
  const pending = useRef(false);
  const [saving, setSaving] = useState(false);
  // A change made elsewhere, such as the account answering again, shows here too.
  useEffect(() => {
    if (pending.current) return;
    saved.current = preferences;
    setShown(preferences);
  }, [preferences]);
  const retired = missingProvider(config, shown);
  const profilesAvailable = config.progress_supported !== false;
  const defaultModel = config.providers?.find((provider) => provider.id === "default")?.upstream_model;
  const providers = (config.providers ?? []).filter((provider) => provider.id !== "default");
  const language = Object.hasOwn(insightLanguages, shown.style.language) ? shown.style.language : "auto";

  async function save(next: Preferences) {
    queued.current = next;
    setShown(next);
    setFailed("");
    if (pending.current) return;
    pending.current = true;
    setSaving(true);
    try {
      while (queued.current) {
        const desired = queued.current;
        queued.current = undefined;
        try {
          const updated = await discoveryJson<Preferences>(request, "/ai/v1/preferences", jsonBody("PUT", {
            ai_enabled: desired.ai_enabled, style: desired.style, permissions: desired.permissions,
            // An unchanged retired provider must not prevent opting out.
            provider_id: desired.provider_id !== saved.current.provider_id ? desired.provider_id : undefined,
          }));
          saved.current = updated;
          applyAiPreferences(request, updated);
          if (!queued.current) setShown(updated);
        } catch (cause) {
          // A lost response can still have committed. Reconcile before sending the queued edit.
          try {
            saved.current = await discoveryJson<Preferences>(request, "/ai/v1/preferences");
            applyAiPreferences(request, saved.current);
          } catch { /* Keep the last confirmed settings if the server is still unreachable. */ }
          if (!queued.current) {
            setShown(saved.current);
            setFailed(`${t("Quinio could not save this change, so the previous setting is kept.")} ${translateRequestMessage(t, requestMessage(cause))}`);
          }
        }
      }
    } finally {
      pending.current = false;
      setSaving(false);
    }
  }

  return (
    <>
      <SwitchSetting
        label={t(profilesAvailable ? "Enable AI insights and reader profiles" : "Enable AI insights")}
        description={t(profilesAvailable
          ? "Book insights use edition metadata and feedback you submit. Reader profiles use eligible reading statistics from your connected library. Quinio sends these inputs to the configured AI provider."
          : "Book insights use edition metadata and feedback you submit. Quinio sends these inputs to the configured AI provider.")}
        checked={shown.ai_enabled}
        // AI cannot be turned on for a provider the server no longer offers.
        disabled={!shown.ai_enabled && retired}
        onChange={(on) => void save({ ...shown, ai_enabled: on })}
      />
      {profilesAvailable && <ProfileDisclosure config={config} preferences={shown} t={t} />}
      {shown.permissions && <fieldset>
        <legend>{t("AI task permissions")}</legend>
        {([['metadata', 'Book insights and metadata'], ['profile', 'Reader profiles'], ['discussion', 'Discuss selected passages']] as const).map(([task, label]) =>
          <SwitchSetting key={task} label={t(label)} checked={shown.permissions![task]}
            description={t(task === 'metadata' ? 'Allow edition metadata and feedback to be sent for insights and book details.' :
              task === 'profile' ? 'Allow eligible connected reading statistics to be sent for reader profiles.' :
              'Allow only passages and notes you explicitly select to be sent when discussing them.')}
            onChange={on => void save({...shown, permissions: {...shown.permissions!, [task]: on}})} />)}
      </fieldset>}
      {providers.length > 0 && (
        <Setting stacked label={t("Provider")} description={t("The AI service that writes for this account.")}>
          {({ id, describedBy }) => (
            <select id={id} aria-describedby={describedBy} value={shown.provider_id}
              onChange={(event) => void save({ ...shown, provider_id: event.target.value })}>
              <option value="default">{t("Server default")}{defaultModel ? ` · ${defaultModel}` : ""}</option>
              {retired && <option disabled value={shown.provider_id}>{t("Unavailable provider")}</option>}
              {providers.map((provider) => <option key={provider.id} value={provider.id}>{provider.label} ({provider.model_id})</option>)}
            </select>
          )}
        </Setting>
      )}
      {retired && <p role="status">{t("The previously selected provider is no longer available. Select another provider to generate insights.")}</p>}
      <Setting label={t("Tone")} description={t("How book insights are written.")}>
        {({ id, describedBy }) => (
          <select id={id} aria-describedby={describedBy} value={shown.style.tone}
            onChange={(event) => void save({ ...shown, style: { ...shown.style, tone: event.target.value } })}>
            {Object.entries(toneOptions).map(([value, label]) => <option key={value} value={value}>{t(label)}</option>)}
          </select>
        )}
      </Setting>
      <Setting label={t("Insight language")} description={t("The language insights are written in. Auto follows the app’s language.")}>
        {({ id, describedBy }) => (
          <select id={id} aria-describedby={describedBy} value={language}
            onChange={(event) => void save({ ...shown, style: { ...shown.style, language: event.target.value } })}>
            {Object.entries(insightLanguages).map(([code, name]) => <option key={code} value={code}>{code === "auto" ? t("Auto") : name}</option>)}
          </select>
        )}
      </Setting>
      {saving && <p role="status">{t("Saving AI preferences…")}</p>}
      {failed && <p role="alert">{failed}</p>}
      {profilesAvailable && <p className="hint">{t("View or delete your reader profile under Recommendations.")} <a href="#/profile/recommendations">{t("Recommendations")}</a></p>}
    </>
  );
}

type Library = {books: readonly import('./books').DiscoveryBook[]; onOpenBook?: (key: string) => void}

function FindRecommendation({item, library, t}: {item: Recommendation; library: Library; t: Translate}) {
  const [query, setQuery] = useState(item.title)
  const [open, setOpen] = useState(false)
  const {content_hash: hash, metadata_id: metadata} = item.identity ?? {}
  const exact = library.books.filter(b => hash ? b.id === hash : metadata && metadata === b.metadataId)
  if (exact.length === 1) return <button onClick={() => library.onOpenBook?.(exact[0].id)}>{t('Open book')}</button>
  const wanted = open ? fold(query.trim()) : ''
  const found = exact.length ? exact : wanted ? library.books.filter(b => fold(b.title + ' ' + (b.author ?? '')).includes(wanted)) : []
  const results = found.slice(0, 20)
  return <details onToggle={event => setOpen(event.currentTarget.open)}>
    <summary>{t('Search library')}</summary>
    {!exact.length && <input type="search" aria-label={t('Search library')} value={query} onChange={e => setQuery(e.target.value)} />}
    {wanted && !found.length && <p>{t('No matching books')}</p>}
    {results.map(b => <button key={b.id} onClick={() => library.onOpenBook?.(b.id)}>
      {b.title} · {b.author} · {b.id.slice(0,8)}
    </button>)}
    {found.length > results.length && <p className="hint">{interpolate(t, 'shelf.shown', {shown: results.length, count: found.length})}</p>}
  </details>
}

function ProfileDisclosure({config, preferences, t}: {config: AiConfig; preferences: Preferences; t: Translate}) {
  const provider = config.providers?.find(p => p.id === preferences.provider_id)
  return <p className="hint">
    <strong>{provider?.label ?? preferences.provider_id} {provider?.model_id}</strong>{' · '}
    {t('Profiles share titles, authors, themes and counts for finished, in-progress and abandoned books. Timed sessions stay separate.')}
    {' '}{t('profile.ratings')}
    {' '}{t('Example: The Odyssey, Homer, finished.')}
    {' '}{t('The model may also receive suggested titles, authors and links.')}
    {config.sources_enabled?.includes('openlibrary') && <> {t('Open Library can receive up to five frequently read author names.')}</>}
  </p>
}

function Recommendations({ title, items, t, library }: { library?: Library; title: string; items?: Recommendation[]; t: Translate }) {
  if (!items?.length) return null;
  return (
    <section>
      <h4>{title}</h4>
      <ul>
        {items.map((item, index) => {
          const url = publicLink(item.source_url);
          return (
            <li key={index}>
              <strong>{url ? <a href={url} target="_blank" rel="noreferrer">{item.title}</a> : item.title}</strong>
              {item.author && ` ${interpolate(t, "by {author}", { author: item.author })}`}
              <p>{item.rationale}</p>
              {library?.onOpenBook && <FindRecommendation item={item} t={t} library={library} />}
              <Citations sources={item.sources ?? []} t={t} />
            </li>
          );
        })}
      </ul>
    </section>
  );
}

/** Says so when the profile is in another language than the reader's insights are now written in. */
function LanguageNote({ written, preferences, t }: { written: string; preferences: Preferences; t: Translate }) {
  const app = document.documentElement.lang || "en";
  const wanted = preferences.style.language === "auto" ? app.split("-")[0] : preferences.style.language;
  if (written === wanted) return null;
  const names = new Intl.DisplayNames([app], { type: "language" });
  return <p>{interpolate(t, "Written in {written}. Refresh to write it in {wanted}.", {
    written: names.of(written) ?? written, wanted: names.of(wanted) ?? wanted,
  })}</p>;
}

export function ReaderProfilePanel({ request, aiAvailable, t = english, library }: AiPanelProps & {library?: Library}) {
  const { settings } = useAiState(request, aiAvailable);
  if (!request || !settings?.config.configured || settings.config.progress_supported === false) return null;
  return <ProfileControls library={library} key={String(settings.preferences.ai_enabled) + String(settings.preferences.permissions?.profile)} request={request} settings={settings} t={t} />;
}

function ProfileControls({ request, settings, t, library }: {
  library?: Library;
  request: DiscoveryRequest;
  settings: { config: AiConfig; preferences: Preferences };
  t: Translate;
}) {
  const { run, busy, error, ambiguous, cancel, paid, recover } = useAiOperation(request, "profile");
  const [profile, setProfile] = useState<Profile>();
  const [message, setMessage] = useState("");
  const [confirmDelete, setConfirmDelete] = useState(false);
  const refreshNote = useId();
  const { preferences, config } = settings;
  const canRefresh = preferences.ai_enabled && preferences.permissions?.profile !== false && !missingProvider(config, preferences);

  const loadSaved = useCallback(() => {
    setMessage("");
    void run(async (signal) => {
      try {
        return await discoveryJson<Profile>(request, "/ai/v1/profile", { signal });
      } catch (cause) {
        if (isHttpStatus(cause, 404)) return undefined;
        throw cause;
      }
    }, (value) => {
      recover(value?.generated_at);
      setProfile(value);
      if (!value) setMessage("No reader profile has been saved.");
    });
  }, [request, run, recover]);

  useEffect(loadSaved, [loadSaved]);

  function refresh() {
    setMessage("");
    void run((signal) => discoveryJson<Profile>(request, "/ai/v1/profile/refresh", {
      method: "POST", signal,
    }), setProfile, { previous: profile?.generated_at });
  }

  function remove() {
    void run((signal) => discoveryJson<void>(request, "/ai/v1/profile", { method: "DELETE", signal }), () => {
      setProfile(undefined);
      setConfirmDelete(false);
      setMessage("Reader profile deleted.");
    });
  }

  return (
    <section className="discovery-panel panel reader-profile">
      <h3>{t("Reader profile")}</h3>
      <div className="discovery-actions profile-actions">
        <button className="primary" aria-describedby={refreshNote} disabled={busy || ambiguous || !canRefresh}
          onClick={refresh}>{t("Refresh profile")}</button>
        {(error || ambiguous) && <button className="ghost" disabled={busy} onClick={loadSaved}>{t("Check saved profile")}</button>}
        {busy && paid && <button onClick={cancel}>{t("Stop waiting")}</button>}
        {profile && <button className="link profile-delete" disabled={busy} onClick={() => setConfirmDelete(true)}>{t("Delete profile")}</button>}
      </div>
      <ProfileDisclosure config={config} preferences={preferences} t={t} />
      <p className="hint profile-note" id={refreshNote}>
        {t("Refreshing sends connected library statistics to your AI provider and can use your daily quota.")}
      </p>
      <AiAllowance config={config} t={t} showLimits={false} />
      {!preferences.ai_enabled && <p className="hint">{t("Enable AI in Settings to refresh your profile.")}</p>}
      {preferences.ai_enabled && preferences.permissions?.profile === false && <p>{t("Enable permission for this AI task in Settings.")}</p>}
      {preferences.ai_enabled && missingProvider(config, preferences) && <p className="hint">{t("Select an available AI provider in Settings.")}</p>}
      {confirmDelete && <div className="profile-confirmation" role="group" aria-label={t("Delete reader profile")}>
        <p>{t("Delete your saved reader profile and its recommendations?")}</p>
        <div className="discovery-actions">
          <button className="danger" disabled={busy} onClick={remove}>{t("Delete saved profile")}</button>
          <button className="ghost" disabled={busy} onClick={() => setConfirmDelete(false)}>{t("Keep profile")}</button>
        </div>
      </div>}
      {busy && <p role="status">{t("Working on reader profile…")}</p>}
      {error && <p role="alert">{translateRequestMessage(t, error)}</p>}
      {message && <p role="status">{t(message)}</p>}
      {profile && (
        <>
          {profile.payload.narrative && <p>{profile.payload.narrative}</p>}
          {profile.payload.narrative && canRefresh && <LanguageNote written={profile.payload.language ?? "en"} preferences={preferences} t={t} />}
          <Recommendations library={library} t={t} title={t("From your library")} items={profile.payload.in_library_recommendations} />
          <Recommendations library={library} t={t} title={t("Discovery")} items={profile.payload.discovery_recommendations} />
          <Recommendations library={library} t={t} title={t("AI suggestions")} items={profile.payload.ai_suggested_recommendations} />
          <p>{interpolate(t, "Generated by {model} on {date}.", { model: profile.model_id, date: new Date(profile.generated_at).toLocaleDateString(document.documentElement.lang || undefined) })}</p>
        </>
      )}
    </section>
  );
}
