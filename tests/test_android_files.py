"""The Android app's non-overwriting move, which replaces the engine's hard-link move there."""

import errno
import os
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch

from tests import app_data_isolation  # noqa: F401  (never this PC's real app data)

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "android" / "app" / "src" / "main" / "python"))
from luvbox_android import files  # noqa: E402


class MoveWithoutOverwriteTest(unittest.TestCase):
    def setUp(self):
        self.folder = tempfile.TemporaryDirectory()
        self.addCleanup(self.folder.cleanup)
        root = Path(self.folder.name)
        self.source, self.destination = root / "a.jpg.part", root / "a.jpg"
        self.source.write_bytes(b"new")

    def unsupported(self, source, destination):
        raise OSError(errno.EINVAL, "not supported here")

    def test_claimed_move_puts_the_file_at_a_free_name(self):
        files.move_without_overwrite(self.source, self.destination, exclusive_rename=self.unsupported)

        self.assertFalse(self.source.exists())
        self.assertEqual(self.destination.read_bytes(), b"new")

    def test_claimed_move_refuses_an_existing_file_and_changes_nothing(self):
        self.destination.write_bytes(b"old")

        with self.assertRaises(FileExistsError):
            files.move_without_overwrite(self.source, self.destination, exclusive_rename=self.unsupported)

        self.assertEqual(self.destination.read_bytes(), b"old")
        self.assertEqual(self.source.read_bytes(), b"new")

    def test_claimed_move_that_fails_leaves_no_empty_file_behind(self):
        with patch("luvbox_android.files.os.replace", side_effect=PermissionError(errno.EACCES, "denied")):
            with self.assertRaises(PermissionError):
                files.move_without_overwrite(self.source, self.destination, exclusive_rename=self.unsupported)

        self.assertFalse(self.destination.exists())
        self.assertEqual(self.source.read_bytes(), b"new")

    def interrupted_move(self):
        """The process dies between claiming the name and moving the file."""
        with patch("luvbox_android.files.os.replace", side_effect=KeyboardInterrupt), \
                patch("luvbox_android.files.os.unlink", side_effect=PermissionError(errno.EACCES, "denied")):
            with self.assertRaises(KeyboardInterrupt):
                files.move_without_overwrite(self.source, self.destination, exclusive_rename=self.unsupported)

    def test_recovery_removes_the_empty_file_an_interrupted_move_left(self):
        self.interrupted_move()
        self.assertEqual(self.destination.stat().st_size, 0)

        removed = files.recover_claims(self.destination.parent)

        self.assertEqual(removed, 1)
        self.assertFalse(self.destination.exists())
        self.assertEqual(self.source.read_bytes(), b"new")
        self.assertEqual(sorted(path.name for path in self.destination.parent.iterdir()), ["a.jpg.part"])

    def test_recovery_keeps_a_file_that_holds_data(self):
        self.interrupted_move()
        self.destination.write_bytes(b"someone's data")

        removed = files.recover_claims(self.destination.parent)

        self.assertEqual(removed, 0)
        self.assertEqual(self.destination.read_bytes(), b"someone's data")
        self.assertEqual(sorted(path.name for path in self.destination.parent.iterdir()), ["a.jpg", "a.jpg.part"])

    def test_recovery_leaves_an_empty_file_it_did_not_claim(self):
        self.destination.write_bytes(b"")

        self.assertEqual(files.recover_claims(self.destination.parent), 0)

        self.assertTrue(self.destination.exists())

    def test_a_finished_claimed_move_leaves_no_claim_record(self):
        files.move_without_overwrite(self.source, self.destination, exclusive_rename=self.unsupported)

        self.assertEqual([path.name for path in self.destination.parent.iterdir()], ["a.jpg"])

    def test_exclusive_rename_is_used_alone_when_the_system_has_it(self):
        calls = []

        def exclusive(source, destination):
            calls.append((source, destination))
            os.rename(source, destination)

        with patch("luvbox_android.files.os.replace", side_effect=AssertionError("fallback used")):
            files.move_without_overwrite(self.source, self.destination, exclusive_rename=exclusive)

        self.assertEqual(calls, [(self.source, self.destination)])
        self.assertEqual(self.destination.read_bytes(), b"new")

    def test_exclusive_rename_reporting_an_existing_file_is_final(self):
        self.destination.write_bytes(b"old")

        def exclusive(source, destination):
            raise FileExistsError(errno.EEXIST, "exists")

        with self.assertRaises(FileExistsError):
            files.move_without_overwrite(self.source, self.destination, exclusive_rename=exclusive)

        self.assertEqual(self.destination.read_bytes(), b"old")
        self.assertEqual(self.source.read_bytes(), b"new")

    def test_other_errors_from_exclusive_rename_are_not_retried_another_way(self):
        def exclusive(source, destination):
            raise OSError(errno.ENOSPC, "full")

        with patch("luvbox_android.files.os.replace", side_effect=AssertionError("fallback used")):
            with self.assertRaises(OSError) as raised:
                files.move_without_overwrite(self.source, self.destination, exclusive_rename=exclusive)

        self.assertEqual(raised.exception.errno, errno.ENOSPC)
        self.assertFalse(self.destination.exists())


class ConversionLeftoversTest(unittest.TestCase):
    def setUp(self):
        self.folder = tempfile.TemporaryDirectory()
        self.addCleanup(self.folder.cleanup)
        self.root = Path(self.folder.name)

    def test_unfinished_conversion_files_are_removed_and_media_is_kept(self):
        author = self.root / "author"
        author.mkdir()
        leftovers = [self.root / ".luvbox-gif-abc123.gif", author / ".luvbox-gif-palette-x9.bmp",
                     author / ".luvbox-gif-zz.gif"]
        kept = [self.root / "post_gif_1.gif", author / "post_gif_1.mp4", author / ".luvbox-gif-notes.txt",
                self.root / "luvbox-gif-photo.gif"]
        for path in (*leftovers, *kept):
            path.write_bytes(b"data")

        removed = files.remove_conversion_leftovers(self.root)

        self.assertEqual(removed, 3)
        self.assertEqual([path.exists() for path in leftovers], [False] * 3)
        self.assertEqual([path.exists() for path in kept], [True] * 4)

    def test_a_folder_named_like_a_leftover_is_left_alone(self):
        (self.root / ".luvbox-gif-folder.gif").mkdir()

        self.assertEqual(files.remove_conversion_leftovers(self.root), 0)
        self.assertTrue((self.root / ".luvbox-gif-folder.gif").is_dir())


class SourceLeftoversTest(unittest.TestCase):
    def setUp(self):
        self.folder = tempfile.TemporaryDirectory()
        self.addCleanup(self.folder.cleanup)
        self.root = Path(self.folder.name)

    def test_unfinished_source_recording_files_are_removed_and_media_is_kept(self):
        author = self.root / "author"
        author.mkdir()
        leftovers = [self.root / ".luvbox-source-abc123.jpg", author / ".luvbox-source-x9.mp4",
                     author / ".luvbox-source-x9.mp4_exiftool_tmp", author / ".luvbox-source-q.txt"]
        kept = [self.root / "post_1.jpg", author / "luvbox-source-photo.jpg", author / ".nomedia"]
        for path in (*leftovers, *kept):
            path.write_bytes(b"data")
        (self.root / ".luvbox-source-folder").mkdir()

        removed = files.remove_source_leftovers(self.root)

        self.assertEqual(removed, 4)
        self.assertEqual([path.exists() for path in leftovers], [False] * 4)
        self.assertEqual([path.exists() for path in kept], [True] * 3)
        self.assertTrue((self.root / ".luvbox-source-folder").is_dir())


if __name__ == "__main__":
    unittest.main()
