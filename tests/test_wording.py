"""What people read must not carry words only a developer knows."""

import tempfile
import unittest
from pathlib import Path

from tools import check_wording

ROOT = Path(__file__).resolve().parents[1]


class WordingTests(unittest.TestCase):
    def test_screens_messages_and_guide_are_checked(self):
        kotlin = "android/app/src/main/kotlin/app/luvbox/Sample.kt"
        python = "android/app/src/main/python/luvbox_android/sample.py"
        cases = (
            (kotlin, 'val line = "저장 기록(SQLite)이 손상됐습니다."\n', "Sample.kt"),
            (kotlin, 'Text("변환 도구 FFmpeg 를 찾지 못했습니다")\n', "Sample.kt"),
            (python, 'MESSAGE = "기록 파일 history.sqlite3 을 열지 못했습니다."\n', "sample.py"),
            (python, 'def f():\n    raise ValueError(f"PermissionError: 폴더 {1}")\n', "sample.py"),
            # A quote character on its own must not hide the text after it.
            (kotlin, "val a = value.trim('\"')\nval line = \"저장 기록(SQLite)이 손상됐습니다.\"\n", "Sample.kt"),
            (kotlin, 'val line = """저장 기록(SQLite)이\n손상됐습니다."""\n', "Sample.kt"),
            # Text put together from pieces is read as the whole a person sees.
            (kotlin, 'val line = "새 버전을 받았습니다. " +\n    "FFmpeg failed"\n', "Sample.kt"),
            (python, 'def f(x):\n    return f"폴더 {x} (SQLite)"\n', "sample.py"),
            (python, 'MESSAGE = "기록을 열지 못했습니다. " + "OperationalError"\n', "sample.py"),
            ("README.md", "# LuvBox 안드로이드\nSQLite 기록을 씁니다.\n", "README.md"),
            ("README.md", "# LuvBox 안드로이드\nChaquopy와 Kotlin으로 만들었습니다.\n", "README.md"),
        )
        for rel, bad_content, expected_label in cases:
            with self.subTest(rel=rel, text=bad_content), tempfile.TemporaryDirectory(prefix="luvbox-wording-") as folder:
                root = Path(folder)
                (root / rel).parent.mkdir(parents=True, exist_ok=True)
                (root / rel).write_text(bad_content, encoding="utf-8")
                with self.assertRaisesRegex(ValueError, expected_label):
                    check_wording.require_user_facing_wording(root)

    def test_code_that_no_person_reads_is_left_alone(self):
        with tempfile.TemporaryDirectory(prefix="luvbox-wording-") as folder:
            root = Path(folder)
            kotlin = root / "android/app/src/main/kotlin/app/luvbox/Sample.kt"
            kotlin.parent.mkdir(parents=True)
            kotlin.write_text(
                '// SQLite 기록을 읽는다\n/* FFmpeg 변환 */\nval name = ".luvbox-history.sqlite3"\nval shown = "기록을 읽는 중입니다."\n',
                encoding="utf-8",
            )
            python = root / "android/app/src/main/python/luvbox_android/sample.py"
            python.parent.mkdir(parents=True)
            python.write_text(
                '"""Reads the SQLite records."""\nNAME = "history.sqlite3"  # SQLite 파일\nSHOWN = "기록을 읽는 중입니다."\n',
                encoding="utf-8",
            )
            (root / "README.md").write_text("# LuvBox 안드로이드\nAPK 파일을 받아 설치합니다.\n", encoding="utf-8")
            check_wording.require_user_facing_wording(root)

    def test_this_project_passes(self):
        check_wording.require_user_facing_wording(ROOT)

    def test_the_real_screens_are_read(self):
        main = ROOT / "android" / "app" / "src" / "main"
        shown = check_wording._android_user_strings(main / "kotlin" / "app" / "luvbox" / "LoginActivity.kt")
        self.assertIn("로그인", shown)


if __name__ == "__main__":
    unittest.main()
