import { useEffect, useState, useRef, type ReactNode } from 'react'
import { Icon } from '../icons'
import type { SettingsSectionId, Translate } from './Settings'
import './topics.css'

// Keep topic descriptions in the settings chunk, off the library's startup path.
type Topic = SettingsSectionId | 'goals'
type Localized = [string, string, string, string, string]
const sync: Localized = ['Sync', 'Sincronización', 'Sincronizzazione', 'Synchronisation', 'Synchronisierung']
const hints: Record<Topic, Localized> = {
  appearance: ['Theme, background and language', 'Tema, fondo e idioma', 'Tema, sfondo e lingua', 'Thème, arrière-plan et langue', 'Design, Hintergrund und Sprache'],
  reading: ['Font, size, spacing and page colour', 'Fuente, tamaño, espaciado y color de página', 'Carattere, dimensioni, spaziatura e colore della pagina', 'Police, taille, espacement et couleur de page', 'Schrift, Größe, Abstände und Seitenfarbe'],
  goals: ['Reading time and goals in your profile', 'Tiempo y objetivos de lectura en tu perfil', 'Tempo e obiettivi di lettura nel profilo', 'Temps et objectifs de lecture dans votre profil', 'Lesezeit und Ziele in deinem Profil'],
  account: ['Sign-in and data on this device', 'Acceso y datos de este dispositivo', 'Accesso e dati su questo dispositivo', 'Connexion et données sur cet appareil', 'Anmeldung und Daten auf diesem Gerät'],
  sync: ['Reading progress and pending changes', 'Progreso de lectura y cambios pendientes', 'Progressi di lettura e modifiche in sospeso', 'Progression de lecture et modifications en attente', 'Lesefortschritt und ausstehende Änderungen'],
  catalogs: ['Manage and reorder saved catalogs', 'Gestiona y ordena los catálogos guardados', 'Gestisci e riordina i cataloghi salvati', 'Gérer et réorganiser les catalogues enregistrés', 'Gespeicherte Kataloge verwalten und sortieren'],
  storage: ['Downloads and space on this device', 'Descargas y espacio en este dispositivo', 'Download e spazio su questo dispositivo', 'Téléchargements et espace sur cet appareil', 'Downloads und Speicherplatz auf diesem Gerät'],
  ai: ['Provider, consent and reading insights', 'Proveedor, consentimiento y análisis de lectura', 'Fornitore, consenso e approfondimenti di lettura', 'Fournisseur, consentement et analyses de lecture', 'Anbieter, Einwilligung und Leseanalysen'],
  about: ['About Quinio and open-source licences', 'Acerca de Quinio y licencias de código abierto', 'Informazioni su Quinio e licenze open source', 'À propos de Quinio et licences libres', 'Über Quinio und Open-Source-Lizenzen'],
}
const paths: Record<Topic, string> = {
  appearance: 'M12 3a9 9 0 1 0 0 18c4 0-1-6 3-6h2c6 0 5-12-5-12ZM7 11h.5M10 7h.5M15 8h.5',
  reading: 'M3 19 9 5l6 14M5 14h8M15 19l3-8 3 8M16 16h4',
  goals: 'M12 3a9 9 0 1 0 9 9M12 7a5 5 0 1 0 5 5M12 12l8-8M17 3v4h4',
  account: 'M12 3a4 4 0 1 0 0 8 4 4 0 1 0 0-8ZM4 21v-1a8 6 0 0 1 16 0v1Z',
  sync: 'M4 10a8 8 0 0 1 14-4l2 2M20 3v5h-5M20 14a8 8 0 0 1-14 4l-2-2M4 21v-5h5',
  catalogs: 'M4 4h6v16H4ZM14 4l5-1 3 16-5 1ZM4 8h6M4 16h6',
  storage: 'M12 3v12M7 10l5 5 5-5M4 16v4h16v-4',
  ai: 'M10 5 8 11l-6 2 6 2 2 6 2-6 6-2-6-2ZM18 2v6M15 5h6',
  about: 'M5 4h14v16H5ZM8 8h8M8 12h8M8 16h4',
}
const groups: Topic[][] = [['about'], ['appearance', 'reading', 'goals'], ['account', 'sync', 'catalogs'], ['storage', 'ai']]

export default function SettingsPage({ t, lang, focus, children }: {
  t: Translate
  lang: string
  focus?: SettingsSectionId
  children: Partial<Record<SettingsSectionId, ReactNode>>
}) {
  const language = Math.max(0, ['en', 'es', 'it', 'fr', 'de'].indexOf(lang))
  const titles: Record<Topic, string> = {
    appearance: t('Appearance'), reading: t('Reading'), goals: t('Reading goal'),
    account: t('Account'), sync: sync[language], catalogs: t('Catalogs'),
    storage: t('Storage and offline'), ai: t('AI features'), about: t('About'),
  }
  const [search, setSearch] = useState('')
  const matches = (id:Topic) => (titles[id] + ' ' + hints[id][language] + (id === 'about' ? ' ' + t('What’s new') : id === 'appearance' ? ' ' + t('home.start') : ''))
    .toLocaleLowerCase(lang).includes(search.trim().toLocaleLowerCase(lang))
  const available = (id:Topic) => (id === 'goals' || children[id]) && matches(id)
  const active = focus && children[focus] ? focus : undefined
  const section = useRef<HTMLElement>(null)
  useEffect(() => {
    if (active) section.current?.focus()
  }, [active])
  const title = [active && titles[active], t('Settings')].filter(Boolean).join(' · ')
  useEffect(() => {
    document.title = 'Quinio · ' + title
  }, [title])

  if (active) return <div className="settings">
    <section key={active} id={'settings-' + active} className="settings-section" ref={section}
      aria-labelledby={'settings-' + active + '-title'} tabIndex={-1}>
      <div className="topic-heading">
        <a href="#/settings" aria-label={t('Back')}><Icon name="back" /></a>
        <h1 id={'settings-' + active + '-title'}>{titles[active]}</h1>
      </div>
      <div className="panel">{children[active]}</div>
    </section>
  </div>

  return <div className="settings">
    <h1>{t('Settings')}</h1>
    <label className="search settings-search"><Icon name="search" />
      <input type="search" aria-label={t('home.settings')} placeholder={t('home.settings')} value={search} onChange={e => setSearch(e.target.value)}/>
    </label>
    {!groups.flat().some(available) && <p role="status">{t('home.none')}</p>}
    <nav className="topic-index" aria-label={t('Settings sections')}>
      {groups.map(group => {
        const topics = group.filter(available)
        if (!topics.length) return null
        return <ul key={group[0]}>
          {topics.map(id => <li key={id}>
            <a href={id === 'goals' ? '#/profile/statistics' : '#/settings/' + id}
              aria-labelledby={'topic-' + id} aria-describedby={'hint-' + id}>
              <svg className="icon" viewBox="0 0 24 24" aria-hidden="true"><path d={paths[id]} /></svg>
              <span>
                <strong id={'topic-' + id}>{id === 'about' ? t('What’s new') : titles[id]}</strong>
                <small id={'hint-' + id}>{hints[id][language]}</small>
              </span>
              <Icon name="next" />
            </a>
          </li>)}
        </ul>
      })}
    </nav>
  </div>
}
