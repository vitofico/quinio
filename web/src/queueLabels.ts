// Keep the queue vocabulary consistent with the Android catalog.
const labels = {
  title: ["Reading queue", "Cola de lectura", "Coda di lettura", "File de lecture", "Leseliste"],
  add: ['Add to reading queue', 'Añadir a la cola', 'Aggiungi alla coda', 'Ajouter à la file de lecture', 'Zur Leseliste hinzufügen'],
  added: ['In reading queue', 'En la cola de lectura', 'In coda di lettura', 'Dans la file de lecture', 'Auf der Leseliste'],
  reopen: ['Open in catalog', 'Abrir en el catálogo', 'Apri nel catalogo', 'Ouvrir dans le catalogue', 'Im Katalog öffnen'],
  find: ['Find this book in the catalog', 'Busca este libro en el catálogo', 'Cerca questo libro nel catalogo', 'Recherchez ce livre dans le catalogue', 'Suche dieses Buch im Katalog'],
  export: ['Only downloaded or imported editions are included when exporting the queue.', 'Solo se exportan las ediciones descargadas o importadas.', 'Nella coda esportata sono incluse solo le edizioni scaricate o importate.', 'Seules les éditions téléchargées ou importées figurent dans la file exportée.', 'Nur heruntergeladene oder importierte Ausgaben werden in die Liste exportiert.'],
  options: ["Queue options", "Opciones de la cola", "Opzioni della coda", "Options de la file", "Listenoptionen"],
  ready: ["Ready to read", "Listo para leer", "Pronto da leggere", "Prêt à lire", "Lesebereit"],
  search: ["Search your library by title or author", "Buscar por título o autor en tu biblioteca", "Cerca in biblioteca per titolo o autore", "Chercher par titre ou auteur dans la bibliothèque", "Bibliothek nach Titel oder Autor durchsuchen"],
  none: ["No matching books to add.", "No hay libros que añadir para esta búsqueda.", "Nessun libro da aggiungere per questa ricerca.", "Aucun livre à ajouter pour cette recherche.", "Keine passenden Bücher zum Hinzufügen."],
  catalog: ["Search catalog", "Buscar en el catálogo", "Cerca nel catalogo", "Chercher dans le catalogue", "Im Katalog suchen"],
  collections: ["Collections", "Colecciones", "Raccolte", "Collections", "Sammlungen"],
  stores: ["Search bookstores", "Buscar en tiendas", "Cerca negli store", "Chercher en librairie", "In Shops suchen"],
  guide: ["Before buying, check that you can download an EPUB without encryption. Watermarks are fine. Adobe DRM and ACSM files require another reader.", "Antes de comprar, comprueba que puedas descargar un EPUB sin cifrar. Las marcas de agua son compatibles. Adobe DRM y los archivos ACSM requieren otro lector.", "Prima di acquistare, verifica che sia possibile scaricare un EPUB non cifrato. La filigrana è compatibile. Adobe DRM e file ACSM richiedono un altro lettore.", "Avant tout achat, vérifiez que vous pouvez télécharger un EPUB non chiffré. Le filigrane est compatible. Adobe DRM et les fichiers ACSM nécessitent un autre lecteur.", "Prüfe vor dem Kauf, ob du ein unverschlüsseltes EPUB herunterladen kannst. Wasserzeichen sind in Ordnung. Adobe DRM und ACSM-Dateien erfordern einen anderen Reader."],
  language: ["Book language", "Idioma del libro", "Lingua del libro", "Langue du livre", "Buchsprache"],
  country: ["Store country", "País de compra", "Paese di acquisto", "Pays d’achat", "Einkaufsland"],
  manual: ["Opens the store home page. Paste the search there.", "Se abre la página de inicio de la tienda. Pega allí la búsqueda.", "Si apre la pagina iniziale dello store. Incolla lì la ricerca.", "La page d’accueil de la librairie s’ouvre. Collez-y la recherche.", "Die Startseite des Shops öffnet sich. Füge dort den Suchtext ein."],
  hint: ['Add a book from your library or open the catalog to find a new one.', 'Añade un libro de tu biblioteca o busca uno nuevo en el catálogo.', 'Aggiungi un libro dalla biblioteca o cercane uno nel catalogo.', 'Ajoutez un livre de votre bibliothèque ou cherchez-en un dans le catalogue.', 'Füge ein Buch aus deiner Bibliothek hinzu oder finde eines im Katalog.'],
  first: ['Move to first', 'Mover al principio', 'Sposta in cima', 'Placer en tête', 'An den Anfang'],
  privacy: ['Opening a store shares this search with it.', 'Al abrir una tienda, compartes esta búsqueda con ella.', 'Aprendo uno store, condividi la ricerca con lo store.', 'En ouvrant une librairie, vous lui transmettez cette recherche.', 'Beim Öffnen eines Shops wird diese Suche mit ihm geteilt.'],
  more: ['Show more books', 'Mostrar más libros', 'Mostra altri libri', 'Voir plus de livres', 'Mehr Bücher anzeigen'],
} satisfies Record<string, [string, string, string, string, string]>

export function queueLabels(lang: string) {
  const index = Math.max(0, ['en', 'es', 'it', 'fr', 'de'].indexOf(lang))
  return (key: keyof typeof labels) => labels[key][index]
}
