import hashlib
import sqlite3

from scripts.calibre_progress import content_hash, preview


def test_read_only_matching_uses_bytes_and_reports_ambiguous_editions(tmp_path):
    library = tmp_path / "Calibre"
    library.mkdir()
    database = library / "metadata.db"
    with sqlite3.connect(database) as db:
        db.execute("CREATE TABLE books(id INTEGER, path TEXT, title TEXT)")
        db.execute("CREATE TABLE data(book INTEGER, name TEXT, format TEXT)")
        for key, body in [
            (1, b"edition one"),
            (2, b"edition two"),
            (3, b"duplicate"),
            (4, b"duplicate"),
        ]:
            (library / str(key)).mkdir()
            (library / str(key) / "book.epub").write_bytes(body)
            db.execute("INSERT INTO books VALUES (?, ?, 'Same title')", (key, str(key)))
            db.execute("INSERT INTO data VALUES (?, 'book', 'EPUB')", (key,))
    original = hashlib.sha256(database.read_bytes()).hexdigest()

    def identity(key):
        return content_hash(library / str(key) / "book.epub")

    progress = {
        "items": [
            {
                "document": {"content_hash": identity(1)},
                "percent": 0.625,
                "client_updated_at": "2026-12-11T00:00:00Z",
            },
            {
                "document": {"content_hash": identity(3)},
                "percent": 1,
                "client_updated_at": "2026-12-11T00:00:00Z",
            },
            {
                "document": {"content_hash": "not-present"},
                "percent": 0.3,
                "client_updated_at": "2026-12-11T00:00:00Z",
            },
        ]
    }
    result = preview(library, progress)
    assert result["rows"] == [
        {
            "calibre_id": 1,
            "quinio_percent": 62.5,
            "quinio_status": "reading",
            "quinio_updated_at": "2026-12-11T00:00:00Z",
        }
    ]
    assert [row["reason"] for row in result["unresolved"]] == [
        "ambiguous_identity",
        "edition_not_present",
    ]
    assert preview(library, progress) == result
    assert hashlib.sha256(database.read_bytes()).hexdigest() == original
