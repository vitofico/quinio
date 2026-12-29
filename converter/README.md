# quire-convert

`quire-convert` turns a text PDF into a reflowable EPUB and tells you how much
to trust the result. It compares the EPUB with the PDF word by word and region
by region, so lost figures, dropped notes, missing or reordered text and
doubtful metadata end up in a report instead of going unnoticed. No language
model is used.

The tool kept its name from before the project was renamed to Quinio. The same
code runs as the PDF conversion worker behind Quinio Server: see
[PDF conversion](../docs/configuration.md#pdf-conversion) to turn it on there.

## Requirements

- Python 3.12 or newer, with [uv](https://docs.astral.sh/uv/)
- Calibre's `ebook-convert`
- The Poppler utilities (`pdftotext`, `pdftoppm`, `pdfimages`, `pdfinfo`)
- Java 17 or newer, for EPUBCheck (`scripts/fetch-epubcheck.sh` downloads it)

The worker image and CI use uv 0.13.13 with the checked-in lock. To test a
dependency update run `uv lock`, review the diff, then run
`uv sync --locked --extra dev --python 3.12` and `uv run --no-sync pytest -m "not docker"`.
For a packaged conversion, build the image from this directory and run
`QUINIO_WORKER_IMAGE=quire-convert:local uv run --no-sync pytest tests/test_worker.py::test_packaged_worker_converts_a_fixture`.
CI promotes the tested image digest. Its `/licenses/INDEX` lists the worker and
both downloaded tools, with the Calibre text from the matching upstream source
tag and EPUBCheck notices from the distribution archive.

## Use it

```bash
cd converter && uv sync --locked
./scripts/fetch-epubcheck.sh
uv run quire-convert inspect book.pdf
uv run quire-convert convert book.pdf --out book.epub --report report.json --html-report review/
```

`inspect` describes a PDF without converting it. `convert` writes the report
and, when the book is ready, the EPUB; add `--allow-review` to also write the
EPUB when the verdict is "needs review". `--html-report` takes a folder and
writes a local page there, `index.html`, for reviewing the flagged pages.

The exit code is the verdict:

| Code | Verdict | Meaning |
| --- | --- | --- |
| `0` | ready | the EPUB matches the PDF |
| `1` | failed | the conversion did not complete |
| `2` | needs review | the EPUB was made, but some pages need a look |
| `3` | unsupported | scans, multi-column or right-to-left layouts, equations |

Other commands:

- `quire-convert deliver` saves a converted book to Calibre-Web.
- `quire-convert worker` converts one job Quinio Server has queued in a shared
  folder, then exits. The server image's Compose files run it as the
  `quire-convert` service, from the `ghcr.io/vitofico/quire-convert` image.
- `quire-convert evaluate` scores a corpus of labelled books, for development.

Run `uv run quire-convert <command> --help` for every option.
