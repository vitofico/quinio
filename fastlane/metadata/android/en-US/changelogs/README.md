# Changelogs

One file per release with reader-facing changes. **Filename must be the integer `versionCode`** —
not the human-readable `versionName`. F-Droid maps the changelog to the
build by versionCode.

CI sets each release's versionCode to:

    versionCode = max(previous versionCode + 1, yyMMdd * 1000)

So a first release on 2026-09-24 has versionCode `260924000` and its
changelog file is `260924000.txt`; a second release that day gets
`260924001`. Older releases used `yyMMdd * 100 + (CI_run_number % 100)`,
eight digits, such as `26050830.txt`.

Add a reviewed plain-text note to `fastlane/metadata/android/en-US/pending.txt`
with the change. The next Android release on main moves it to the computed
version code in the version commit. All parallel jobs start from the same
source, timestamp and run number. Empty notes and existing destinations stop
the build. An internal-only update can omit the pending note. No earlier
release note is copied forward. Editing only store metadata does not start
an Android release.

Keep entries terse — F-Droid truncates long changelogs in the listing.
