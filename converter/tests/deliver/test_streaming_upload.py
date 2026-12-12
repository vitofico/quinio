import hashlib
import threading
from http.server import BaseHTTPRequestHandler, HTTPServer
from pathlib import Path

from quire_convert.deliver.calibre_web import CalibreWeb, Http


def test_large_upload_preserves_fields_and_streams_then_follows_redirect(tmp_path, monkeypatch):
    book = tmp_path / "large.epub"
    size = 100 << 20
    expected = hashlib.sha256()
    block = bytes(range(256)) * 4096
    with book.open("wb") as stream:
        for _ in range(100):
            stream.write(block)
            expected.update(block)
    reads = []
    original = Path.open

    class Measured:
        def __enter__(self):
            self.file = original(book, "rb")
            return self

        def __exit__(self, *_):
            self.file.close()

        def fileno(self):
            return self.file.fileno()

        def read(self, count=-1):
            reads.append(count)
            assert 0 < count <= 1 << 20
            return self.file.read(count)

    received = {}

    class Receiver(BaseHTTPRequestHandler):
        def do_POST(self):
            self.connection.settimeout(10)
            boundary = self.headers["Content-Type"].split("boundary=")[1].encode()
            first = b"--" + boundary
            header = (
                first
                + b'\r\nContent-Disposition: form-data; name="book_id"\r\n\r\n123\r\n'
                + first
                + b'\r\nContent-Disposition: form-data; name="btn-upload-format"; '
                b'filename="book.epub"\r\nContent-Type: application/epub+zip\r\n\r\n'
            )
            footer = b"\r\n" + first + b"--\r\n"
            received["length"] = int(self.headers["Content-Length"]) == len(header) + size + len(
                footer
            )
            received["header"] = self.rfile.read(len(header)) == header
            digest = hashlib.sha256()
            for _ in range(100):
                digest.update(self.rfile.read(1 << 20))
            received["digest"] = digest.digest()
            received["footer"] = self.rfile.read(len(footer)) == footer
            self.send_response(303)
            self.send_header("Location", "/finished")
            self.end_headers()

        def do_GET(self):
            received["redirect"] = self.path
            self.send_response(200)
            self.end_headers()

    monkeypatch.setattr(
        Path, "open", lambda p, *a, **kw: Measured() if p == book else original(p, *a, **kw)
    )
    with HTTPServer(("127.0.0.1", 0), Receiver) as server:
        driver = threading.Thread(target=server.serve_forever)
        driver.start()
        try:
            client = CalibreWeb(Http(f"http://127.0.0.1:{server.server_port}"), "reader", "")
            client._upload({"book_id": "123"}, "btn-upload-format", book, "book.epub")
        finally:
            server.shutdown()
            driver.join(10)
    assert len(reads) >= 100
    assert received == {
        "length": True,
        "header": True,
        "footer": True,
        "redirect": "/finished",
        "digest": expected.digest(),
    }
