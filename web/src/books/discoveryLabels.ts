const labels = {
  title: ['Find a book', 'Trova un libro', 'Buscar un libro', 'Trouver un livre', 'Buch finden'],
  query: ['Title, author or ISBN', 'Titolo, autore o ISBN', 'Título, autor o ISBN', 'Titre, auteur ou ISBN', 'Titel, Autor oder ISBN'],
  updated: ['Catalog settings updated', 'Impostazioni del catalogo aggiornate', 'Configuración del catálogo actualizada', 'Paramètres du catalogue mis à jour', 'Katalogeinstellungen aktualisiert'],
  editions: ['Editions', 'Edizioni', 'Ediciones', 'Éditions', 'Ausgaben'],
  all: ['Any', 'Tutti', 'Todos', 'Tous', 'Alle'],
  subject: ['Subject', 'Argomento', 'Tema', 'Sujet', 'Thema'],
  period: ['Publication year', 'Anno di pubblicazione', 'Año de publicación', 'Année de publication', 'Erscheinungsjahr'],
  source: ['Availability', 'Disponibilità', 'Disponibilidad', 'Disponibilité', 'Verfügbarkeit'],
  new: ['Outside my library', 'Fuori dalla mia libreria', 'Fuera de mi biblioteca', 'Hors de ma bibliothèque', 'Außerhalb meiner Bibliothek'],
  reset: ['Clear filters', 'Azzera filtri', 'Borrar filtros', 'Effacer les filtres', 'Filter löschen'],
  note: ['These filters apply to results with matching metadata. Saved on this browser.', 'Filtri applicati ai risultati con metadati corrispondenti. Salvati in questo browser.', 'Filtros para resultados con metadatos coincidentes. Se guardan en este navegador.', 'Filtres appliqués aux résultats avec métadonnées correspondantes. Enregistrés dans ce navigateur.', 'Filter für Ergebnisse mit passenden Metadaten. In diesem Browser gespeichert.'],
  epub: ['EPUB · DRM-free files only', 'EPUB · Solo file senza DRM', 'EPUB · Solo archivos sin DRM', 'EPUB · Fichiers sans DRM uniquement', 'EPUB · Nur DRM-freie Dateien'],
  transfers: ['Downloads', 'Download', 'Descargas', 'Téléchargements', 'Downloads'],
  forgotten: ['Unread on your shelf', 'Da leggere in libreria', 'Sin leer en tu biblioteca', 'À lire dans votre bibliothèque', 'Ungelesen im Regal'],
  classic: ['Published before 1900', 'Pubblicati prima del 1900', 'Publicados antes de 1900', 'Publiés avant 1900', 'Vor 1900 veröffentlicht'],
  local: ['Search your library here. Select catalogs to include their results.', 'Cerca nella tua libreria. Seleziona i cataloghi da includere.', 'Busca en tu biblioteca. Selecciona los catálogos que quieres incluir.', 'Recherchez dans votre bibliothèque. Sélectionnez les catalogues à inclure.', 'Durchsuche deine Bibliothek. Wähle weitere Kataloge aus.'],
  saveError: ['Filters could not be saved.', 'Impossibile salvare i filtri.', 'No se pudieron guardar los filtros.', 'Impossible d’enregistrer les filtres.', 'Filter konnten nicht gespeichert werden.'],
} as const
export function discoveryLabels(locale: string) {
  const i = ['en','it','es','fr','de'].indexOf(locale.split('-')[0])
  return (key: keyof typeof labels) => labels[key][Math.max(0, i)]
}
