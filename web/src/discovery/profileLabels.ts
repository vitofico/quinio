const labels = {
  omit: ['Ignore this book in local taste estimates and picks', 'Ignorar este libro en estimaciones y sugerencias locales', 'Ignora questo libro nelle stime e nei consigli locali', 'Ignorer ce livre dans les estimations et suggestions locales', 'Dieses Buch bei lokalen Schätzungen und Empfehlungen ignorieren'],
  sharedAuthor: ['Same author as', 'Mismo autor que', 'Stesso autore di', 'Même auteur que', 'Gleicher Autor wie bei'],
  sharedTopic: ['Shared subject with', 'Tema en común con', 'Tema in comune con', 'Sujet commun avec', 'Gemeinsames Thema mit'],
  familiar: ['Familiar', 'Familiar', 'Familiari', 'Familiers', 'Vertraut'],
  varied: ['More variety', 'Más variedad', 'Più varietà', 'Plus de variété', 'Mehr Vielfalt'],
  review: ['Year in review', 'Resumen anual', 'Il tuo anno', 'Bilan annuel', 'Jahresrückblick'],
  year: ['Year', 'Año', 'Anno', 'Année', 'Jahr'],
  genre: ['Genres of finished books by month', 'Géneros de libros terminados por mes', 'Generi dei libri finiti per mese', 'Genres des livres terminés par mois', 'Gelesene Bücher nach Monat und Genre'],
  calendar: ['Reading calendar', 'Calendario de lectura', 'Calendario di lettura', 'Calendrier de lecture', 'Lesekalender'],
  time: ['Time', 'Tiempo', 'Tempo', 'Temps', 'Zeit'],
  sessions: ['Sessions', 'Sesiones', 'Sessioni', 'Sessions', 'Sitzungen'],
  journal: ['Reading journal', 'Diario de lectura', 'Diario di lettura', 'Journal de lecture', 'Lesetagebuch'],
  local: ['Reflections stay in this browser for this library.', 'Las reflexiones se guardan en este navegador para esta biblioteca.', 'Le riflessioni restano in questo browser per questa biblioteca.', 'Les réflexions restent dans ce navigateur pour cette bibliothèque.', 'Gedanken bleiben für diese Bibliothek in diesem Browser.'],
  keep: ['Clearing reading history keeps your journal. Save a blank entry to erase it.', 'Borrar el historial no elimina tu diario. Guarda una entrada en blanco para borrarla.', 'Il diario resta se cancelli la cronologia. Salva una voce vuota per eliminarla.', 'Effacer l’historique conserve le journal. Enregistrez une entrée vide pour la supprimer.', 'Das Tagebuch bleibt beim Löschen des Verlaufs erhalten. Speichere einen leeren Eintrag, um ihn zu löschen.'],
  all: ['All reflections', 'Todas las reflexiones', 'Tutte le riflessioni', 'Toutes les réflexions', 'Alle Gedanken'],
  save: ['Save', 'Guardar', 'Salva', 'Enregistrer', 'Speichern'],
  saved: ['Saved', 'Guardado', 'Salvato', 'Enregistré', 'Gespeichert'],
  conflict: ['Edited in another tab, where the entry now reads as below. Choose which version to keep.', 'Editado en otra pestaña, donde la entrada dice ahora lo siguiente. Elige qué versión conservar.', 'Modificato in un’altra scheda, dove la voce ora è quella qui sotto. Scegli quale versione tenere.', 'Modifié dans un autre onglet, où l’entrée est maintenant celle ci-dessous. Choisissez la version à garder.', 'In einem anderen Tab bearbeitet, dort lautet der Eintrag jetzt wie unten. Wähle, welche Version bleiben soll.'],
  erased: ['(The entry was erased.)', '(La entrada se borró.)', '(La voce è stata eliminata.)', '(L’entrée a été effacée.)', '(Der Eintrag wurde gelöscht.)'],
  mine: ['Keep mine', 'Conservar la mía', 'Tieni la mia', 'Garder la mienne', 'Meine behalten'],
  theirs: ['Use the other one', 'Usar la otra', 'Usa l’altra', 'Utiliser l’autre', 'Die andere verwenden'],
  missingSession: ['Session not found', 'Sesión no encontrada', 'Sessione non trovata', 'Session introuvable', 'Sitzung nicht gefunden'],
  previous: ['Previous month','Mes anterior','Mese precedente','Mois précédent','Vorheriger Monat'],
  next: ['Next month','Mes siguiente','Mese successivo','Mois suivant','Nächster Monat'],
  highlights: ['Passages from this year','Pasajes de este año','Passaggi di questo anno','Passages de cette année','Passagen aus diesem Jahr'],
  empty: ['Finish a book to start your journal.', 'Termina un libro para empezar tu diario.', 'Finisci un libro per iniziare il diario.', 'Terminez un livre pour commencer votre journal.', 'Lies ein Buch zu Ende, um dein Tagebuch zu beginnen.'],
} satisfies Record<string, [string,string,string,string,string]>

export function profileLabels(lang: string) {
  const index = Math.max(0, ['en','es','it','fr','de'].indexOf(lang.split('-')[0]))
  return (key: keyof typeof labels) => labels[key][index]
}
