"""Choosing another save folder on the phone: the records follow, the files stay."""

from tests import app_data_isolation  # noqa: F401  (must precede luvbox imports)

import json
import sys
import tempfile
import unittest
import uuid
from contextlib import closing
from pathlib import Path
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "android" / "app" / "src" / "main" / "python"))

from luvbox import host  # noqa: E402
from luvbox.history import HistoryStore  # noqa: E402
from luvbox.storage import resolve_storage  # noqa: E402
from luvbox_android import bridge, folders, records  # noqa: E402


class Listener:
    def __init__(self):
        self.events = []

    def onEvent(self, text):
        self.events.append(json.loads(text))


class FolderCase(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory(prefix="luvbox-phone-folders-")
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name).resolve()
        # The records of every test live in one isolated place; a name of its own keeps them apart.
        self.account = "f" + uuid.uuid4().hex[:12]
        self.old, self.new = self.root / "old", self.root / "new"
        self.old.mkdir()
        self.new.mkdir()
        self.addCleanup(host.reset)
        for target in (patch("luvbox.activity.activity_path", return_value=self.root / "activity.sqlite3"),
                       patch("luvbox.activity._legacy_row", return_value=None),
                       patch("luvbox_android.folders.note_path", return_value=self.root / "folders.json"),
                       patch("luvbox_android.bridge.prepare")):
            target.start()
            self.addCleanup(target.stop)

    def saved_file(self, folder: Path, tweet: str = "1") -> Path:
        """One picture saved to ``folder`` and written into its records."""
        picture = folder / f"{self.account}_{tweet}_1.jpg"
        picture.write_bytes(b"picture")
        with closing(HistoryStore.for_storage(resolve_storage(folder, self.account))) as store:
            store.record_media("flat", {"tweet_id": tweet, "num": 1, "type": "photo",
                                        "author": {"name": self.account, "id": 1}}, picture)
        return picture

    def settings(self, folder: Path, **more) -> str:
        return json.dumps({"account": self.account, "output_dir": str(folder), **more})

    def recent(self, folder: Path) -> list:
        return [row["path"] for row in json.loads(records.recent(self.settings(folder)))["rows"]]

    def change(self, folder: Path, **more) -> dict:
        return json.loads(folders.change(self.settings(folder, **more)))


class ChangeTest(FolderCase):
    def test_the_records_follow_to_the_new_folder_and_the_files_stay(self):
        picture = self.saved_file(self.old)
        folders.remember(self.account, str(self.old))

        result = self.change(self.new)

        self.assertEqual(result, {"ok": True, "output_dir": str(self.new)})
        self.assertEqual(self.recent(self.new), [str(picture)])
        self.assertEqual(picture.read_bytes(), b"picture")
        self.assertEqual(folders.known(self.account), str(self.new))

    def test_the_folder_in_use_is_taken_from_the_screen_when_nothing_was_noted_yet(self):
        picture = self.saved_file(self.old)

        result = self.change(self.new, previous_dir=str(self.old))

        self.assertTrue(result["ok"])
        self.assertEqual(self.recent(self.new), [str(picture)])

    def test_a_folder_that_was_moved_is_found_again_at_its_new_place(self):
        picture = self.saved_file(self.old)
        folders.remember(self.account, str(self.old))
        self.new.rmdir()
        self.old.rename(self.new)

        result = self.change(self.new)

        self.assertTrue(result["ok"])
        self.assertEqual(self.recent(self.new), [str(self.new / picture.name)])

    def test_a_place_that_cannot_hold_files_is_refused_and_nothing_changes(self):
        self.saved_file(self.old)
        folders.remember(self.account, str(self.old))
        blocked = self.root / "a-file"
        blocked.write_bytes(b"")

        result = self.change(blocked / "inside")

        self.assertFalse(result["ok"])
        self.assertEqual(result["message"], "이 폴더에는 저장할 수 없습니다. 다른 폴더를 골라 주세요.")
        self.assertEqual(folders.known(self.account), str(self.old))

    def test_a_folder_inside_the_apps_own_record_folders_is_refused(self):
        result = self.change(self.new / ".luvbox" / "x")

        self.assertFalse(result["ok"])
        self.assertFalse((self.new / ".luvbox").exists())

    def test_without_a_login_the_folder_is_only_checked(self):
        result = json.loads(folders.change(json.dumps({"account": "", "output_dir": str(self.new)})))

        self.assertEqual(result, {"ok": True, "output_dir": str(self.new)})
        self.assertFalse((self.root / "folders.json").exists())

    def test_records_that_cannot_be_moved_leave_the_old_folder_in_use(self):
        self.saved_file(self.old)
        folders.remember(self.account, str(self.old))
        from luvbox.storage import MigrationError

        with patch("luvbox.storage.migrate_records", side_effect=MigrationError("기록을 옮기지 못했습니다.")):
            result = self.change(self.new)

        self.assertEqual(result, {"ok": False, "message": "기록을 옮기지 못했습니다."})
        self.assertEqual(folders.known(self.account), str(self.old))

    def test_an_unexpected_failure_shows_no_internal_detail(self):
        folders.remember(self.account, str(self.old))

        with patch("luvbox.storage.migrate_records", side_effect=RuntimeError("C:\\secret exploded")):
            result = self.change(self.new)

        self.assertFalse(result["ok"])
        self.assertNotIn("secret", result["message"])

    def test_choosing_the_folder_already_in_use_changes_nothing(self):
        picture = self.saved_file(self.old)
        folders.remember(self.account, str(self.old))

        with patch("luvbox.storage.migrate_records") as moved:
            result = self.change(self.old)

        self.assertTrue(result["ok"])
        moved.assert_not_called()
        self.assertEqual(self.recent(self.old), [str(picture)])

    def test_a_note_that_cannot_be_read_counts_as_no_note(self):
        (self.root / "folders.json").write_text("{broken", encoding="utf-8")

        self.assertEqual(folders.known(self.account), "")


class SaveTest(FolderCase):
    def save(self, folder: Path, **more):
        seen, listener = [], Listener()

        def worker(options, emit, stop_file):
            seen.append(options.output_dir)
            emit({"type": "finished", "status": "finished", "saved": 0, "skipped": 0})
            return 0

        with patch("luvbox.core.run_worker", side_effect=worker):
            code = bridge.run(self.settings(folder, **more), str(self.root / "stop"), listener)
        return code, seen, listener.events

    def test_the_first_save_notes_its_folder(self):
        self.save(self.old)

        self.assertEqual(folders.known(self.account), str(self.old))

    def test_a_save_into_another_folder_takes_the_records_along_first(self):
        """The folder was changed while logged out, or the move at that moment did not happen."""
        picture = self.saved_file(self.old)
        folders.remember(self.account, str(self.old))

        code, seen, _events = self.save(self.new)

        self.assertEqual((code, seen), (0, [str(self.new)]))
        self.assertEqual(self.recent(self.new), [str(picture)])
        self.assertEqual(folders.known(self.account), str(self.new))

    def test_a_first_save_into_a_folder_that_is_not_there_is_left_to_the_engine(self):
        gone = self.root / "gone"

        _code, seen, _events = self.save(gone)

        self.assertEqual(seen, [str(gone)])   # the engine knows a missing folder from a new one
        self.assertFalse(gone.exists())
        self.assertEqual(folders.known(self.account), "")

    def test_a_missing_folder_is_not_started_empty_while_the_records_are_kept_for_another(self):
        """Chosen while logged out and gone before the first save: saving there would save everything again."""
        self.saved_file(self.old)
        folders.remember(self.account, str(self.old))
        gone = self.root / "gone"

        code, seen, events = self.save(gone)

        self.assertNotEqual(code, 0)
        self.assertEqual(seen, [])
        self.assertIn("저장 폴더를 찾을 수 없습니다", events[-1]["message"])
        self.assertFalse(gone.exists())
        self.assertEqual(folders.known(self.account), str(self.old))

    def test_records_made_before_folders_were_noted_follow_from_the_usual_folder(self):
        """The folder was changed while logged out, on an app updated from before this note existed."""
        picture = self.saved_file(self.old)

        code, _seen, _events = self.save(self.new, default_dir=str(self.old))

        self.assertEqual(code, 0)
        self.assertEqual(self.recent(self.new), [str(picture)])
        self.assertEqual(folders.known(self.account), str(self.new))

    def test_a_usual_folder_without_records_is_not_taken_for_the_old_one(self):
        with patch("luvbox.storage.migrate_records") as moved, patch("luvbox.storage.adopt_moved_folder") as adopted:
            code, _seen, _events = self.save(self.new, default_dir=str(self.old))

        self.assertEqual(code, 0)
        moved.assert_not_called()
        adopted.assert_not_called()
        self.assertEqual(folders.known(self.account), str(self.new))

    def test_records_that_cannot_be_moved_stop_the_save_with_the_reason(self):
        self.saved_file(self.old)
        folders.remember(self.account, str(self.old))
        from luvbox.storage import MigrationError

        with patch("luvbox.storage.migrate_records", side_effect=MigrationError("기록을 옮기지 못했습니다.")):
            code, seen, events = self.save(self.new)

        self.assertNotEqual(code, 0)
        self.assertEqual(seen, [])
        self.assertEqual((events[-1]["status"], events[-1]["message"]), ("error", "기록을 옮기지 못했습니다."))


class RemakeTest(FolderCase):
    def test_a_deleted_folder_is_made_again_at_the_same_place_with_its_records(self):
        picture = self.saved_file(self.old)
        folders.remember(self.account, str(self.old))
        picture.unlink()
        self.old.rmdir()

        result = self.change(self.old, previous_dir=str(self.old))

        self.assertEqual(result, {"ok": True, "output_dir": str(self.old)})
        self.assertTrue(self.old.is_dir())
        self.assertEqual(folders.known(self.account), str(self.old))


class WordingTest(FolderCase):
    def test_a_missing_folder_is_explained_with_the_phones_own_controls(self):
        from luvbox.storage import missing_media_help
        line = missing_media_help(resolve_storage(self.root / "gone", self.account))

        text = bridge._reworded(line)

        self.assertIn("‘저장’ 탭 ‘저장 위치’의 ‘폴더 선택’으로 새 위치를 골라 주세요. "
                      "폴더를 지웠다면 ‘폴더 다시 만들기’를 눌러 주세요.", text)
        self.assertNotIn("저장 화면", text)

    def test_a_missing_folder_is_named_the_way_the_screen_shows_it(self):
        lines = {"저장 폴더를 찾을 수 없습니다: /storage/emulated/0/Pictures/LuvBox\n폴더를":
                 "저장 폴더를 찾을 수 없습니다: 내장 저장공간/Pictures/LuvBox\n폴더를",
                 "저장 폴더를 찾을 수 없습니다: /storage/1A2B-3C4D/Likes\n폴더를":
                 "저장 폴더를 찾을 수 없습니다: SD 카드/Likes\n폴더를",
                 "저장 폴더를 찾을 수 없습니다: /mnt/other/Likes\n폴더를":
                 "저장 폴더를 찾을 수 없습니다: /mnt/other/Likes\n폴더를",
                 # Only where a folder is named: other lines keep their text.
                 "주소 /storage/emulated/0/x 를 열지 못했습니다.": "주소 /storage/emulated/0/x 를 열지 못했습니다."}

        for line, expected in lines.items():
            self.assertEqual(bridge._reworded(line), expected)

    def test_a_folder_that_cannot_be_written_points_at_the_folder_button(self):
        text = bridge._reworded("저장 폴더에 쓸 수 없습니다. 문서 또는 사진 폴더 안의 다른 폴더를 선택해 주세요.")

        self.assertEqual(text, "저장 폴더에 쓸 수 없습니다. ‘저장’ 탭 ‘저장 위치’의 ‘폴더 선택’으로 다른 폴더를 골라 주세요.")

    def test_the_controls_named_are_on_the_phones_screen(self):
        screen = (Path(__file__).resolve().parents[1] / "android" / "app" / "src" / "main" / "kotlin" / "app" /
                  "luvbox" / "MainActivity.kt").read_text(encoding="utf-8")

        for label in ('"저장 위치"', 'Text("폴더 선택")', 'Text("폴더 다시 만들기")', 'listOf("저장", '):
            self.assertIn(label, screen)


if __name__ == "__main__":
    unittest.main()
