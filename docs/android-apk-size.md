# Android release APK size

The [2026.12.11.445 release](https://github.com/vitofico/quinio/releases/tag/v2026.12.11.445)
at `40b44e3d` shipped a signed APK of 9,988,302 bytes. Its SHA-256 is
`f2e9070e92a5e3aa2c7f86b5aff2a77afd1caf57d4c624698328aee67b8c2551`.
Half is **4,994,151 bytes**.

The following comparison uses two unsigned release APKs built locally with JDK 21
and the Gradle wrapper. Each row counts bytes as stored in the APK. The result
saves 2,146,625 bytes (21.5%). Installed storage and user books are separate.

| Component | Original | Optimized |
| --- | ---: | ---: |
| DEX | 3,877,877 | 3,476,654 |
| Font binaries in `assets/fonts/` | 2,877,985 | 2,233,377 |
| Android resource table | 1,555,336 | 759,340 |
| Compiled resources under `res/` | 733,687 | 733,069 |
| Readium assets | 334,892 | 218,847 |
| Joda-Time data | 121,104 | 0 |
| Native libraries | 173,176 | 173,176 |
| Other files and ZIP overhead | 310,145 | 243,114 |
| **Total** | **9,984,202** | **7,837,577** |

## What would have to change to reach half?

* Keeping the optimized DEX and eleven bundled font binaries at their measured
  sizes requires at least **5,710,031 bytes**, even with everything else free.
* Removing every file under `assets/`, including all book fonts, Readium scripts
  and styles, and counting zero ZIP or signing overhead still leaves **5,212,669
  bytes** of compressed entries. Moving fonts to a download alone cannot meet
  the target and would compromise offline reading.

These bounds apply to the measured payloads. A smaller implementation of the
reader, UI or other dependencies could change them. They do not establish an
absolute minimum for a redesigned app.

## Reproduce the measurement

Run the following from the repository root at the base revision and again with
the optimizations, with release signing unset. See [release builds](release.md)
for the build environment.

```sh
./gradlew :app:clean :app:assembleRelease
python3 - <<'PY'
from pathlib import Path
from zipfile import ZipFile

apk = Path("app/build/outputs/apk/release/app-release-unsigned.apk")
with ZipFile(apk) as archive:
    entries = archive.infolist()
    dex = sum(e.compress_size for e in entries if e.filename.endswith(".dex"))
    fonts = sum(e.compress_size for e in entries
                if e.filename.startswith("assets/fonts/")
                and e.filename.endswith((".ttf", ".otf", ".woff2")))
    remaining = sum(e.compress_size for e in entries if not e.filename.startswith("assets/"))
    print("APK", apk.stat().st_size, "DEX", dex, "fonts", fonts)
    print("DEX plus fonts", dex + fonts, "entries outside assets", remaining)
PY
```

## Maintenance

* Keep the resource language filter in sync with the app locales. The default
  resources supply English. The filter affects dependency strings, not book languages.
* Readium 3.0.0 ships a separate Divina player unused by Quinio's EPUB navigator.
  The dependency exclusions and R8 rule apply only to 3.0.0. Recheck
  `FileResource.close` and `LazyKt.isLazyInitialized` before extending them to
  another version. Regenerate the AboutLibraries file after any dependency change.
* The seven WOFF2 files use `fontTools.ttLib.woff2.compress(source, destination)`
  on the original TTFs at the revision above. The source versions and licenses are
  in [NOTICE](../NOTICE). Preserve the full glyph sets, layout tables, variation
  axes and metadata. Keep upright Lora in TTF for native Compose.
