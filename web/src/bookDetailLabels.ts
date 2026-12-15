const labels = {
  count: ['Count words', 'Contar palabras', 'Conta parole', 'Compter les mots', 'Wörter zählen'],
  words: ['About {n} words', 'Unas {n} palabras', 'Circa {n} parole', 'Environ {n} mots', 'Etwa {n} Wörter'],
  hide: ['Hide descriptions in this browser', 'Ocultar descripciones en este navegador', 'Nascondi le descrizioni in questo browser', 'Masquer les descriptions dans ce navigateur', 'Beschreibungen in diesem Browser ausblenden'],
  total: ['Full book at your pace · about {time}', 'Libro completo a tu ritmo · unos {time}', 'Libro intero al tuo ritmo · circa {time}', 'Livre entier à votre rythme · environ {time}', 'Ganzes Buch bei deinem Lesetempo · ca. {time}'],
  estimate: ['Estimate full reading time', 'Estimar el tiempo de lectura total', 'Stima il tempo di lettura totale', 'Estimer le temps de lecture total', 'Gesamte Lesezeit schätzen'],
  estimating: ['Counting words…', 'Contando palabras…', 'Conteggio parole…', 'Comptage des mots…', 'Wörter werden gezählt…'],
  noEstimate: ['Not enough readable text to estimate the time.', 'No hay suficiente texto legible para estimar el tiempo.', 'Testo leggibile insufficiente per la stima.', 'Pas assez de texte lisible pour estimer le temps.', 'Zu wenig lesbarer Text für eine Schätzung.'],
  more: ['Read full description (may contain spoilers)', 'Leer la descripción completa (puede revelar la trama)', 'Leggi la descrizione completa (possibili spoiler)', 'Lire la description complète (risque de révélations)', 'Ganze Beschreibung lesen (mögliche Spoiler)'],
  less: ['Show less', 'Ver menos', 'Mostra meno', 'Réduire', 'Weniger anzeigen'],
  history: ['Your reading history', 'Tu historial de lectura', 'La tua cronologia di lettura', 'Votre historique de lecture', 'Dein Leseverlauf'],
  sessions: ['Reading sessions', 'Sesiones de lectura', 'Sessioni di lettura', 'Sessions de lecture', 'Lesesitzungen'],
  remaining: ['About {time} left at your pace', 'Te quedan unos {time} a tu ritmo', 'Al tuo ritmo mancano circa {time}', 'Encore environ {time} à votre rythme', 'Noch ca. {time} bei deinem Lesetempo'],
  highlights: ['Recent highlights', 'Subrayados recientes', 'Evidenziazioni recenti', 'Surlignages récents', 'Letzte Markierungen'],
  notebook: ['Open book notebook', 'Abrir cuaderno del libro', 'Apri il taccuino del libro', 'Ouvrir le carnet du livre', 'Notizbuch zum Buch öffnen'],
  series: ['In this series', 'En esta serie', 'In questa serie', 'Dans cette série', 'In dieser Reihe'],
  editions: ['Compare copies in your library', 'Comparar ejemplares de tu biblioteca', 'Confronta le copie in biblioteca', 'Comparer les exemplaires de votre bibliothèque', 'Exemplare in deiner Bibliothek vergleichen'],
  related: ['Related books in your library', 'Libros relacionados en tu biblioteca', 'Libri simili nella tua biblioteca', 'Livres similaires dans votre bibliothèque', 'Ähnliche Bücher in deiner Bibliothek'],
  offline: ['Available offline', 'Disponible sin conexión', 'Disponibile offline', 'Disponible hors ligne', 'Offline verfügbar'],
  server: ['On the server', 'En el servidor', 'Sul server', 'Sur le serveur', 'Auf dem Server'],
  missing: ['File needed', 'Se necesita el archivo', 'Serve il file', 'Fichier requis', 'Datei erforderlich'],
  edit: ['Edit title and authors', 'Editar título y autores', 'Modifica titolo e autori', 'Modifier le titre et les auteurs', 'Titel und Autoren bearbeiten'],
  scope: ['These labels take precedence in this browser until reset. The original book stays unchanged.', 'Estas etiquetas tienen prioridad en este navegador hasta que las restablezcas. El libro original no cambia.', 'Queste etichette hanno la precedenza in questo browser fino al ripristino. Il libro originale resta invariato.', 'Ces libellés sont prioritaires dans ce navigateur jusqu’à leur réinitialisation. Le livre original reste intact.', 'Diese Angaben haben in diesem Browser bis zum Zurücksetzen Vorrang. Das Original bleibt unverändert.'],
  original: ['Original', 'Original', 'Originale', 'Original', 'Original'],
  authors: ['Authors (one per line)', 'Autores (uno por línea)', 'Autori (uno per riga)', 'Auteurs (un par ligne)', 'Autoren (einer pro Zeile)'],
  reset: ['Reset my edits', 'Restablecer mis cambios', 'Annulla le mie modifiche', 'Annuler mes modifications', 'Meine Änderungen zurücksetzen'],
  edited: ['Edited in this browser', 'Editado en este navegador', 'Modificato in questo browser', 'Modifié dans ce navigateur', 'In diesem Browser bearbeitet'],
  failed: ['Could not save your edits. Try again.', 'No se pudieron guardar los cambios. Inténtalo de nuevo.', 'Impossibile salvare le modifiche. Riprova.', 'Enregistrement impossible. Réessayez.', 'Speichern fehlgeschlagen. Versuche es erneut.'],
} satisfies Record<string, [string, string, string, string, string]>

export function bookDetailLabels(lang: string) {
  const index = ['en','es','it','fr','de'].indexOf(lang.split('-')[0])
  return (key: keyof typeof labels) => labels[key][index] ?? labels[key][0]
}
