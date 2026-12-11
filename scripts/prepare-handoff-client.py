"""Install the current test-only handoff bridge into a pinned supported client checkout."""

import argparse
import shutil
from pathlib import Path


def prepare(source: Path, client: Path) -> None:
    for relative in (
        "app/src/androidTest/java/io/theficos/ereader/HandoffInstrumentedTest.kt",
        "app/src/debug/res/xml/network_security_config.xml",
    ):
        target = client / relative
        target.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(source / relative, target)
    gradle = client / "app/build.gradle.kts"
    contents = gradle.read_text()
    asset = '    sourceSets["androidTest"].assets.srcDir(rootProject.file("reader/src/test/resources/highlights"))'
    if asset not in contents:
        contents = contents.replace('    sourceSets["main"].assets.srcDir(rootProject.file("catalogs"))', '    sourceSets["main"].assets.srcDir(rootProject.file("catalogs"))\n' + asset)
    if "androidTestImplementation(libs.compose.ui.test.junit4)" not in contents:
        contents = contents.replace("    testImplementation(libs.junit)", """    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.compose.ui.test.junit4)
    testImplementation(libs.junit)""")
    if asset not in contents or "androidTestImplementation(libs.androidx.test.runner)" not in contents:
        raise SystemExit("Pinned client build layout changed; update the handoff adapter explicitly")
    gradle.write_text(contents)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("source", type=Path)
    parser.add_argument("client", type=Path)
    args = parser.parse_args()
    prepare(args.source.resolve(), args.client.resolve())
