"""What the phone app's releases promise to copies already installed, and its guide."""

from pathlib import Path
import re
import unittest

from tests import app_data_isolation  # noqa: F401  (never this PC's real app data)

ROOT = Path(__file__).resolve().parents[1]
ANDROID = ROOT / "android"
KOTLIN = ANDROID / "app" / "src" / "main" / "kotlin" / "app" / "luvbox"


class ReleaseContractTests(unittest.TestCase):
    def test_installed_copies_find_the_next_version_by_these_names(self):
        rules = (KOTLIN / "UpdateRules.kt").read_text(encoding="utf-8")
        # Changing any of these strands every copy that is already installed.
        self.assertIn('const val REPOSITORY = "white-critter/LuvBox-Android"', rules)
        self.assertIn('const val ASSET = "LuvBox.apk"', rules)
        self.assertIn('const val LATEST = "https://api.github.com/repos/$REPOSITORY/releases/latest"', rules)
        self.assertIn('Regex("v?(\\\\d{1,4})\\\\.(\\\\d{1,2})\\\\.(\\\\d{1,2})")', rules)
        manifest = (ANDROID / "app" / "build.gradle.kts").read_text(encoding="utf-8")
        self.assertIn('applicationId = "app.luvbox"', manifest)

    def test_the_release_script_writes_the_file_the_app_looks_for(self):
        script = (ANDROID / "release.ps1").read_text(encoding="utf-8")
        self.assertIn("'LuvBox.apk'", script)
        self.assertIn("'LuvBoxAndroidSigning'", script)

    def test_the_version_is_three_numbers_the_app_can_compare(self):
        version = (ANDROID / "version.txt").read_text(encoding="utf-8").strip()
        match = re.fullmatch(r"(\d{1,4})\.(\d{1,2})\.(\d{1,2})", version)
        self.assertIsNotNone(match, version)

    def test_the_trusted_key_is_recorded_as_one_mark(self):
        mark = (ANDROID / "release-key.sha256").read_text(encoding="ascii")
        self.assertRegex(mark, r"\A[0-9a-f]{64}\n\Z")

    def test_the_key_tool_never_writes_the_key_without_a_typed_passphrase(self):
        tool = (ANDROID / "release_key.ps1").read_text(encoding="utf-8")
        self.assertEqual(tool.count("Export-PfxCertificate"), 1)
        self.assertIn("Export-PfxCertificate -Cert $key -FilePath $target -Password $first", tool)
        self.assertIn("[Console]::IsInputRedirected", tool)
        for word in ("ExportPkcs8PrivateKey", "ExportRSAPrivateKey", "ExportParameters($true)", "ConvertTo-SecureString"):
            self.assertNotIn(word, tool)


class NoticeTests(unittest.TestCase):
    def test_every_bundled_component_comes_with_its_own_text(self):
        build = (ANDROID / "app" / "build.gradle.kts").read_text(encoding="utf-8")
        for name in ("Python-LICENSE.txt", "libffi-LICENSE.txt", "bzip2-LICENSE.txt", "expat-COPYING.txt",
                     "xz-COPYING.0BSD.txt", "libmpdec-LICENSE.txt", "Chaquopy-LICENSE.txt"):
            with self.subTest(name=name):
                self.assertTrue((ANDROID / "licenses" / name).is_file())
                self.assertIn(f'"licenses/{name}"', build)

    def test_library_texts_come_from_this_project_not_from_what_is_installed(self):
        build = (ANDROID / "app" / "build.gradle.kts").read_text(encoding="utf-8")
        self.assertNotIn("site-packages", build)
        for name in ("requests-LICENSE.txt", "requests-NOTICE.txt", "urllib3-LICENSE.txt", "idna-LICENSE.md",
                     "charset-normalizer-LICENSE.txt", "certifi-LICENSE.txt"):
            with self.subTest(name=name):
                self.assertTrue((ANDROID / "licenses" / name).is_file())
                self.assertIn(f'"licenses/{name}"', build)

    def test_a_release_checks_the_wording_and_the_engine_copy_first(self):
        script = (ANDROID / "release.ps1").read_text(encoding="utf-8")
        self.assertIn("tools\\check_wording.py", script)
        self.assertIn("tools\\sync_engine.py') --check", script)
        self.assertNotIn("package_release", script)

    def test_the_notice_builds_from_a_fresh_checkout(self):
        # A folder that is not in the repository must not be needed for the notice.
        build = (ANDROID / "app" / "build.gradle.kts").read_text(encoding="utf-8")
        self.assertNotIn('".python"', build)

    def test_the_typeface_is_the_desktop_programs_and_comes_with_its_license(self):
        import hashlib
        fonts = ANDROID / "app" / "src" / "main" / "res" / "font"
        # Pretendard 1.3.9, the files the desktop program ships.
        for name, digest in (("pretendard_regular.ttf", "6d0af5258997aec7354a6e340fc2325ba321c410ca48b3af858c8c3d6e92a324"),
                             ("pretendard_bold.ttf", "c16b88c670d23e83fa1170c954cbc4822d3b8dad3c3cde15d798a94b43d97985")):
            with self.subTest(name=name):
                self.assertEqual(hashlib.sha256((fonts / name).read_bytes()).hexdigest(), digest)
        build = (ANDROID / "app" / "build.gradle.kts").read_text(encoding="utf-8")
        text = ANDROID / "licenses" / "Pretendard-OFL.txt"
        # The license text that comes with those files, whatever line ends a checkout gives it.
        self.assertEqual(hashlib.sha256(text.read_bytes().replace(b"\r\n", b"\n")).hexdigest(),
                         "d31ddd9f2bed32fd7e302a205cf2380ba0de6529152d239ef99cfb6f261bfc04")
        self.assertIn('"licenses/Pretendard-OFL.txt"', build)
        self.assertIn("Pretendard", (ANDROID / "licenses" / "NOTICE.txt").read_text(encoding="utf-8"))

    def test_the_list_names_what_the_texts_cover(self):
        notice = (ANDROID / "licenses" / "NOTICE.txt").read_text(encoding="utf-8")
        for name in ("gallery-dl", "FFmpeg", "Python", "Chaquopy", "OpenSSL", "SQLite", "bzip2", "XZ Utils",
                     "libffi", "Expat", "libmpdec", "Requests", "urllib3", "idna", "charset-normalizer", "certifi"):
            with self.subTest(name=name):
                self.assertIn(name, notice)


class GuideTests(unittest.TestCase):
    def test_every_control_the_guide_names_is_on_the_screen(self):
        guide = (ROOT / "README.md").read_text(encoding="utf-8")
        shown = "\n".join(path.read_text(encoding="utf-8") for path in sorted(KOTLIN.glob("*.kt")))
        literals = set(re.findall(r'"((?:[^"\\]|\\.)*)"', shown))
        named = re.findall(r"‘([^’]+)’", guide)
        self.assertGreater(len(named), 10)
        for name in named:
            with self.subTest(name=name):
                self.assertIn(name, literals)

    def test_the_guide_sends_people_to_the_place_the_app_updates_from(self):
        guide = (ROOT / "README.md").read_text(encoding="utf-8")
        self.assertIn("https://github.com/white-critter/LuvBox-Android/releases/latest", guide)
        self.assertIn("`LuvBox.apk`", guide)


if __name__ == "__main__":
    unittest.main()
