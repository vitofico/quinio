import importlib.util
import tempfile
import unittest
from pathlib import Path


class HandoffPreparationTest(unittest.TestCase):
    def test_adapter_is_test_only_and_idempotent_for_a_prior_client(self):
        script = Path(__file__).resolve().parents[1] / "prepare-handoff-client.py"
        spec = importlib.util.spec_from_file_location("handoff_preparation", script)
        module = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(module)
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            source, client = root / "source", root / "client"
            for relative in (
                "app/src/androidTest/java/io/theficos/ereader/HandoffInstrumentedTest.kt",
                "app/src/debug/res/xml/network_security_config.xml",
            ):
                path = source / relative
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_text("test-only fixture")
            gradle = client / "app/build.gradle.kts"
            gradle.parent.mkdir(parents=True)
            gradle.write_text('android {\n    sourceSets["main"].assets.srcDir(rootProject.file("catalogs"))\n}\ndependencies {\n    testImplementation(libs.junit)\n}')
            production = client / "app/src/main/Production.kt"
            production.parent.mkdir(parents=True)
            production.write_text("pinned production source")
            module.prepare(source, client)
            first = gradle.read_text()
            module.prepare(source, client)
            self.assertEqual(gradle.read_text(), first)
            self.assertIn('sourceSets["androidTest"]', first)
            self.assertIn("androidTestImplementation(libs.androidx.test.runner)", first)
            self.assertIn("androidTestImplementation(libs.androidx.test.junit)", first)
            self.assertEqual(production.read_text(), "pinned production source")


if __name__ == "__main__":
    unittest.main()
