"""The engine here stays the desktop program's engine."""

import tempfile
import unittest
from pathlib import Path

from tools import sync_engine


class EngineCopyTests(unittest.TestCase):
    def test_differences_are_named_and_a_copy_removes_them(self):
        with tempfile.TemporaryDirectory(prefix="luvbox-engine-") as folder:
            desktop, here = Path(folder) / "desktop", Path(folder) / "here"
            desktop.mkdir()
            here.mkdir()
            (desktop / "core.py").write_text("A = 1\n", encoding="utf-8")
            (desktop / "new.py").write_text("B = 1\n", encoding="utf-8")
            (desktop / "qt_app.py").write_text("SCREEN = 1\n", encoding="utf-8")
            (here / "core.py").write_text("A = 2\n", encoding="utf-8")
            (here / "gone.py").write_text("C = 1\n", encoding="utf-8")

            self.assertEqual(sync_engine.differences(desktop, here),
                             ["new.py: only in the desktop project", "gone.py: only here", "core.py: differs"])
            sync_engine.copy(desktop, here)

            self.assertEqual(sync_engine.differences(desktop, here), [])
            self.assertEqual(sorted(path.name for path in here.iterdir()), ["core.py", "new.py"])
            self.assertEqual((here / "core.py").read_text(encoding="utf-8"), "A = 1\n")

    def test_line_endings_alone_are_no_difference(self):
        # Git on Windows may check one project out with other line endings.
        with tempfile.TemporaryDirectory(prefix="luvbox-engine-") as folder:
            desktop, here = Path(folder) / "desktop", Path(folder) / "here"
            desktop.mkdir()
            here.mkdir()
            (desktop / "core.py").write_bytes(b"A = 1\r\nB = 2\r\n")
            (here / "core.py").write_bytes(b"A = 1\nB = 2\n")

            self.assertEqual(sync_engine.differences(desktop, here), [])
            self.assertEqual(sync_engine.copy(desktop, here), [])
            self.assertEqual((here / "core.py").read_bytes(), b"A = 1\nB = 2\n")

    @unittest.skipUnless(sync_engine.DESKTOP.is_dir(), "the desktop project is not beside this one")
    def test_the_engine_here_is_the_desktop_programs(self):
        self.assertEqual(sync_engine.differences(), [])


if __name__ == "__main__":
    unittest.main()
