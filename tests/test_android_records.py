"""What the phone's record screens read: past saves, media not saved, recent files."""

from tests import app_data_isolation  # noqa: F401  (must precede luvbox imports)

import json
import os
import sqlite3
import subprocess
import sys
import tempfile
import unittest
from contextlib import closing
from pathlib import Path
from unittest.mock import patch

PHONE_CODE = Path(__file__).resolve().parents[1] / "android" / "app" / "src" / "main" / "python"
sys.path.insert(0, str(PHONE_CODE))

from luvbox import activity, recovery, unsaved  # noqa: E402
from luvbox.history import HistoryStore  # noqa: E402
from luvbox.storage import resolve_storage  # noqa: E402
from luvbox_android import records  # noqa: E402
from tests.fixtures import damage_media_table  # noqa: E402


def wipe_media_table(path: Path):
    """Blank the first page of the table of saved files; reading it then fails as damaged."""
    with closing(sqlite3.connect(path)) as connection:
        connection.execute("PRAGMA wal_checkpoint(TRUNCATE)")
        size = connection.execute("PRAGMA page_size").fetchone()[0]
        root = connection.execute("SELECT rootpage FROM sqlite_master WHERE name='media'").fetchone()[0]
        connection.execute("PRAGMA journal_mode=DELETE")
    data = bytearray(path.read_bytes())
    data[(root - 1) * size:root * size] = bytes(size)
    path.write_bytes(bytes(data))


class RecordsCase(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory(prefix="luvbox-phone-records-")
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name).resolve()
        self.output = self.root / "Pictures" / "LuvBox"
        self.output.mkdir(parents=True)
        for name, value in (("luvbox.storage.records_root", self.root / "records"),
                            ("luvbox.activity.activity_path", self.root / "activity.sqlite3"),
                            ("luvbox.unsaved.unsaved_path", self.root / "unsaved.sqlite3"),
                            ("luvbox.protection.state_directory", self.root / "app" / "request-protection"),
                            ("luvbox.recovery.backup_directory", self.root / "app" / "backups"),
                            ("luvbox.activity._legacy_row", None)):
            patcher = patch(name, return_value=value)
            patcher.start()
            self.addCleanup(patcher.stop)
        patcher = patch("luvbox_android.bridge.prepare")
        patcher.start()
        self.addCleanup(patcher.stop)
        self.settings = json.dumps({"account": "alice", "output_dir": str(self.output), "max_video_mb": 200})

    def store(self):
        store = HistoryStore.for_storage(resolve_storage(self.output, "alice"))
        self.addCleanup(store.close)
        return store

    def outcome(self, run_id, **fields):
        activity.record_outcome({"run_id": run_id, "status": "finished", **fields}, origin="manual",
                                account="alice", output_dir=str(self.output),
                                started_at=fields.get("started_at", "2026-12-12T10:00:00+09:00"))

    def call(self, function, *arguments, **named):
        return json.loads(function(self.settings, *arguments, **named))


class RunsTest(RecordsCase):
    def test_a_finished_save_is_listed_with_its_counts_and_time(self):
        self.outcome("one", saved=3, skipped=2, message="확인했습니다.")

        found = self.call(records.runs)

        self.assertEqual(found["total"], 1)
        row = found["rows"][0]
        self.assertEqual((row["status"], row["tone"]), ("완료", "ok"))
        self.assertEqual(row["when"], "2026-12-12 10:00")
        self.assertEqual(row["summary"], "저장 3개 · 건너뜀 2개")
        self.assertEqual(row["message"], "확인했습니다.")

    def test_media_that_could_not_be_saved_are_counted_in_the_summary(self):
        self.outcome("one", saved=1, skipped=0, size_skipped=1, failed_media=2)

        self.assertEqual(self.call(records.runs)["rows"][0]["summary"], "저장 1개 · 건너뜀 0개 · 저장 못 함 3개")

    def test_the_sentence_every_finished_save_ends_with_is_left_out(self):
        routine = "X가 보여 주는 좋아요 목록을 모두 확인했습니다."
        self.outcome("one", message=routine + " 사진 2개는 출처를 넣지 못했습니다.")
        self.outcome("two", message=routine, started_at="2026-12-12T11:00:00+09:00")

        rows = self.call(records.runs)["rows"]

        self.assertEqual([row["message"] for row in rows], ["", "사진 2개는 출처를 넣지 못했습니다."])

    def test_every_routine_sentence_still_exists_in_the_engine(self):
        source = (Path(recovery.__file__).parent / "core.py").read_text(encoding="utf-8")
        for sentence in records.ROUTINE:
            self.assertIn(sentence, source)

    def test_a_failed_save_keeps_its_whole_message_and_its_lines(self):
        self.outcome("one", status="error", message="로그인이 만료됐습니다.", log="첫 줄\n둘째 줄")

        row = self.call(records.runs)["rows"][0]

        self.assertEqual((row["status"], row["tone"]), ("실패", "error"))
        self.assertEqual(row["message"], "로그인이 만료됐습니다.")
        self.assertEqual(row["log"], "첫 줄\n둘째 줄")

    def test_lines_kept_from_before_the_settings_tab_point_at_it(self):
        # A save made by the first version kept its lines in that version's words.
        self.outcome("one", status="error", message="저장 폴더를 찾을 수 없습니다.",
                     log="폴더를 옮기거나 이름을 바꿨다면 ‘저장’ 탭 ‘저장 위치’의 ‘폴더 선택’으로 새 위치를 골라 주세요.")

        row = self.call(records.runs)["rows"][0]

        self.assertEqual(row["log"], "폴더를 옮기거나 이름을 바꿨다면 ‘설정’ 탭 ‘저장 위치’의 ‘폴더 선택’으로 새 위치를 골라 주세요.")

    def test_a_save_that_was_cut_off_is_listed_as_needing_a_look(self):
        """Force-stopping the app leaves no last word; only the records know the save began."""
        self.store().start_run("flat")

        row = self.call(records.runs)["rows"][0]

        self.assertEqual((row["status"], row["tone"]), ("결과 확인 필요", "warn"))
        self.assertIn("받은 파일은 그대로", row["message"])

    def test_the_save_running_now_is_listed_as_running(self):
        self.store().start_run("flat")

        row = self.call(records.runs, 0, True)["rows"][0]

        self.assertEqual(row["status"], "실행 중")
        self.assertEqual(row["message"], "")

    def test_a_save_listed_by_its_result_is_not_listed_again_from_the_records(self):
        store = self.store()
        run = store.start_run("flat")
        store.finish_run(run, "finished", saved=1)
        self.outcome("one", saved=1, history_run_id=run)

        self.assertEqual(self.call(records.runs)["total"], 1)

    def test_newest_first_in_pages(self):
        for index in range(records.RUN_PAGE + 1):
            self.outcome(f"run-{index}", saved=index, started_at=f"2026-12-01T10:{index // 60:02d}:{index % 60:02d}+09:00")

        first, second = self.call(records.runs), self.call(records.runs, 1)

        self.assertEqual((first["pages"], len(first["rows"]), len(second["rows"])), (2, records.RUN_PAGE, 1))
        self.assertTrue(first["rows"][0]["summary"].startswith(f"저장 {records.RUN_PAGE}개"))
        self.assertTrue(second["rows"][0]["summary"].startswith("저장 0개"))

    def test_without_a_login_nothing_is_listed_and_nothing_fails(self):
        found = json.loads(records.runs(json.dumps({"account": "", "output_dir": str(self.output)})))

        self.assertEqual((found["rows"], found["total"]), ([], 0))

    def test_a_list_that_cannot_be_read_gives_a_plain_message(self):
        with patch("luvbox.run_history.outcome_page", side_effect=activity.ActivityError("실행 기록을 읽지 못했습니다.")):
            found = self.call(records.runs)

        self.assertEqual(found, {"error": "실행 기록을 읽지 못했습니다."})

    def test_an_unexpected_failure_shows_no_internal_detail(self):
        with patch("luvbox.run_history.outcome_page", side_effect=RuntimeError("C:\\secret\\path sqlite3")):
            found = self.call(records.runs)

        self.assertEqual(set(found), {"error"})
        self.assertNotIn("secret", found["error"])
        self.assertNotIn("sqlite", found["error"])


class UnsavedTest(RecordsCase):
    def note(self, tweet_id, media_type="photo", reason=unsaved.FAILED, **fields):
        unsaved.record([{"tweet_id": tweet_id, "media_type": media_type, "num": 1, "reason": reason,
                         "author": "bob", "detail": "받지 못했습니다.", **fields}],
                       account="alice", output_dir=str(self.output))

    def test_a_failed_photo_is_listed_and_can_be_tried_again(self):
        self.note("111")

        found = self.call(records.unsaved)

        self.assertEqual((found["total"], found["retryable"]), (1, 1))
        row = found["rows"][0]
        self.assertEqual(row["key"], "111_1")
        self.assertEqual((row["kind"], row["author"], row["reason"]), ("사진", "@bob", "저장 실패"))
        self.assertEqual(row["detail"], "받지 못했습니다.")
        self.assertTrue(row["retryable"])
        self.assertRegex(row["when"], r"^\d{4}-\d\d-\d\d \d\d:\d\d$")

    def test_a_video_over_the_limit_can_be_tried_only_after_the_limit_is_raised(self):
        self.note("222", "video", unsaved.SIZE, size_bytes=300 * 1024 * 1024, limit_mb=200)

        same = self.call(records.unsaved)
        self.settings = json.dumps({"account": "alice", "output_dir": str(self.output), "max_video_mb": 400})
        raised = self.call(records.unsaved)
        self.settings = json.dumps({"account": "alice", "output_dir": str(self.output), "max_video_mb": 0})
        unlimited = self.call(records.unsaved)

        row = same["rows"][0]
        self.assertEqual((row["key"], row["kind"], row["reason"]), ("222_video_1", "영상", "용량 제한"))
        self.assertEqual((row["retryable"], same["retryable"]), (False, 0))
        self.assertEqual((raised["rows"][0]["retryable"], raised["retryable"]), (True, 1))
        self.assertEqual((unlimited["rows"][0]["retryable"], unlimited["retryable"]), (True, 1))

    def test_try_again_for_all_names_only_what_can_be_tried(self):
        self.note("111")
        self.note("222", "video", unsaved.SIZE, size_bytes=300 * 1024 * 1024, limit_mb=200)
        self.note("333", "animated_gif")

        keys = self.call(records.retry_targets)["keys"]

        self.assertEqual(sorted(keys), ["111_1", "333_animated_gif_1"])

    def test_try_again_for_all_reaches_past_the_first_page(self):
        unsaved.record([{"tweet_id": str(1000 + index), "media_type": "photo", "num": 1, "reason": unsaved.FAILED}
                        for index in range(records.UNSAVED_PAGE + 5)], account="alice", output_dir=str(self.output))

        found = self.call(records.unsaved)
        keys = self.call(records.retry_targets)["keys"]

        self.assertEqual((len(found["rows"]), found["total"], found["pages"]), (records.UNSAVED_PAGE, records.UNSAVED_PAGE + 5, 2))
        self.assertEqual(len(keys), records.UNSAVED_PAGE + 5)

    def test_one_listed_media_is_taken_off_the_list_and_the_rest_stay(self):
        self.note("111")
        self.note("222", "video")

        done = self.call(records.forget, json.dumps(["222_video_1"]))

        self.assertEqual(done, {"removed": 1})
        self.assertEqual([row["key"] for row in self.call(records.unsaved)["rows"]], ["111_1"])

    def test_media_past_the_first_page_can_be_taken_off_the_list(self):
        unsaved.record([{"tweet_id": str(1000 + index), "media_type": "photo", "num": 1, "reason": unsaved.FAILED}
                        for index in range(records.UNSAVED_PAGE + 5)], account="alice", output_dir=str(self.output))
        last = self.call(records.unsaved, 1)["rows"][-1]["key"]

        done = self.call(records.forget, json.dumps([last]))

        self.assertEqual(done, {"removed": 1})
        self.assertEqual(self.call(records.unsaved)["total"], records.UNSAVED_PAGE + 4)

    def test_a_name_that_is_not_listed_takes_nothing_off(self):
        self.note("111")

        for keys in (["999_1"], [], ["", None, 5], "nonsense"):
            self.assertEqual(self.call(records.forget, json.dumps(keys)), {"removed": 0})
        self.assertEqual(self.call(records.unsaved)["total"], 1)

    def test_clearing_the_list_takes_off_what_is_listed_and_nothing_else(self):
        self.note("111")
        self.note("222", "video", unsaved.SIZE, size_bytes=300 * 1024 * 1024, limit_mb=200)
        self.note("333", reason=unsaved.EXCLUDED)
        unsaved.record([{"tweet_id": "444", "media_type": "photo", "num": 1, "reason": unsaved.FAILED}],
                       account="carol", output_dir=str(self.output))

        done = self.call(records.forget_all)

        self.assertEqual(done, {"removed": 2})
        self.assertEqual(self.call(records.unsaved)["total"], 0)
        self.assertEqual(unsaved.counts("alice", str(self.output)).get(unsaved.EXCLUDED), 1)
        self.assertEqual(unsaved.counts("carol", str(self.output)).get(unsaved.FAILED), 1)

    def test_taking_off_the_list_without_a_login_does_nothing(self):
        self.note("111")
        self.settings = json.dumps({"account": "", "output_dir": str(self.output)})

        self.assertEqual(self.call(records.forget_all), {"removed": 0})
        self.assertEqual(unsaved.counts("alice", str(self.output)).get(unsaved.FAILED), 1)

    def test_one_retry_never_names_more_than_the_engine_accepts(self):
        from luvbox import core
        self.assertEqual(records.RETRY_LIMIT, core.RETRY_LIMIT)
        self.assertLessEqual(unsaved.MAX_ITEMS, core.RETRY_LIMIT)

    def test_media_the_person_excluded_are_not_listed(self):
        self.note("111", reason=unsaved.EXCLUDED)

        self.assertEqual(self.call(records.unsaved)["total"], 0)
        self.assertEqual(self.call(records.retry_targets)["keys"], [])

    def test_another_folder_or_account_has_its_own_list(self):
        self.note("111")
        other = json.dumps({"account": "carol", "output_dir": str(self.output)})

        self.assertEqual(json.loads(records.unsaved(other))["total"], 0)

    def test_without_a_login_the_list_is_empty(self):
        found = json.loads(records.unsaved(json.dumps({"account": "", "output_dir": str(self.output)})))

        self.assertEqual((found["rows"], found["total"], found["retryable"]), ([], 0, 0))

    def test_a_list_that_cannot_be_read_gives_a_plain_message(self):
        with patch("luvbox.unsaved.page", side_effect=unsaved.UnsavedError("목록을 읽지 못했습니다.")):
            self.assertEqual(self.call(records.unsaved), {"error": "목록을 읽지 못했습니다."})


class RecentTest(RecordsCase):
    def save(self, store, tweet_id, name, media_type="photo", status="saved"):
        path = self.output / name
        path.write_bytes(b"media")
        store.record_media("flat", {"tweet_id": tweet_id, "num": 1, "type": media_type,
                                    "author": {"name": "bob", "id": 7}}, path, status=status)
        return path

    def test_saved_files_are_listed_newest_first_with_where_they_are(self):
        store = self.store()
        with patch("luvbox.history._now", return_value="2026-12-12T10:00:00+09:00"):
            first = self.save(store, "111", "bob_111_1.jpg")
        with patch("luvbox.history._now", return_value="2026-12-12T10:05:00+09:00"):
            second = self.save(store, "222", "bob_222_video_1.mp4", "video")

        rows = self.call(records.recent)["rows"]

        self.assertEqual([row["path"] for row in rows], [str(second), str(first)])
        self.assertEqual([row["kind"] for row in rows], ["video", "photo"])
        self.assertEqual(rows[0]["author"], "@bob")
        self.assertEqual(rows[0]["when"], "2026-12-12 10:05")

    def test_a_file_that_is_no_longer_there_is_left_out(self):
        store = self.store()
        self.save(store, "111", "bob_111_1.jpg").unlink()
        kept = self.save(store, "222", "bob_222_1.jpg")

        self.assertEqual([row["path"] for row in self.call(records.recent)["rows"]], [str(kept)])

    def test_files_that_were_already_in_the_folder_are_not_recent_saves(self):
        store = self.store()
        self.save(store, "111", "bob_111_1.jpg", status="existing")

        self.assertEqual(self.call(records.recent)["rows"], [])

    def test_only_the_asked_number_is_returned(self):
        store = self.store()
        for index in range(5):
            self.save(store, str(100 + index), f"bob_{100 + index}_1.jpg")

        self.assertEqual(len(self.call(records.recent, 3)["rows"]), 3)

    def test_before_the_first_save_the_list_is_empty(self):
        self.assertEqual(self.call(records.recent), {"rows": []})

    def test_damaged_records_are_reported_as_needing_repair(self):
        store = self.store()
        self.save(store, "111", "bob_111_1.jpg")
        store.close()
        wipe_media_table(resolve_storage(self.output, "alice").record_dir / recovery.HISTORY_NAME)

        found = self.call(records.recent)

        self.assertEqual(found["rows"], [])
        self.assertTrue(found["damaged"])
        self.assertIn("‘기록 복구’", found["error"])


class RepairTest(RecordsCase):
    def damaged(self):
        store = self.store()
        path = self.output / "bob_111_1.jpg"
        path.write_bytes(b"media")
        store.record_media("flat", {"tweet_id": "111", "num": 1, "type": "photo", "author": {"name": "bob", "id": 7}},
                           path)
        store.finish_run(store.start_run("flat"), "finished", saved=1)
        store.close()
        self.paths = resolve_storage(self.output, "alice")
        damage_media_table(self.paths.record_dir / recovery.HISTORY_NAME)

    def test_the_shared_repair_rebuilds_the_records_of_one_save_folder(self):
        self.damaged()

        result = recovery.repair_records("alice", str(self.output))

        self.assertEqual(result["counts"]["media"], 1)
        with closing(HistoryStore.for_storage(self.paths)) as store:
            self.assertEqual([row["tweet_id"] for row in store.records()], ["111"])

    def test_repair_from_the_phone_reports_what_was_kept(self):
        self.damaged()

        found = self.call(records.repair)

        self.assertTrue(found["ok"], found)
        self.assertIn("파일 기록 1개", found["message"])
        self.assertIn("실행 기록 1개", found["message"])
        self.assertEqual(self.call(records.recent)["rows"][0]["path"], str(self.output / "bob_111_1.jpg"))

    def test_a_repair_that_fails_gives_a_plain_message(self):
        with patch("luvbox.recovery.repair_records", side_effect=OSError("C:\\secret\\path")):
            found = self.call(records.repair)

        self.assertFalse(found["ok"])
        self.assertIn("복구하지 못했습니다", found["message"])
        self.assertNotIn("secret", found["message"])

    def test_a_repair_while_a_save_holds_the_records_says_so(self):
        from luvbox.protection import ProtectionError
        with patch("luvbox.recovery.repair_records", side_effect=ProtectionError("다른 저장 작업이 실행 중입니다.")):
            found = self.call(records.repair)

        self.assertEqual(found, {"ok": False, "message": "다른 저장 작업이 실행 중입니다."})


class PhoneImportTest(unittest.TestCase):
    """Run as the phone runs it: its own process, no desktop toolkit, the real ``prepare``."""

    def run_phone(self, body):
        home = tempfile.TemporaryDirectory(prefix="luvbox-phone-home-")
        self.addCleanup(home.cleanup)
        # ``prepare`` puts the app's data under HOME; this HOME is a folder of the test's own.
        code = ("import sys; sys.modules['PySide6'] = None; sys.path.insert(0, sys.argv[1]); "
                "from tests import app_data_isolation; " + body)
        environment = dict(os.environ, HOME=home.name)
        return subprocess.run([sys.executable, "-c", code, str(PHONE_CODE)], capture_output=True, text=True,
                              cwd=str(PHONE_CODE.parents[4]), env=environment, timeout=120)

    def test_the_record_readers_load_without_the_desktop_window_toolkit(self):
        """The phone has no PySide6; a reader that needs it would fail there, not here."""
        result = self.run_phone("import luvbox_android.records as records, luvbox.run_history, luvbox.recovery; "
                                "print(records.warm())")

        self.assertEqual((result.returncode, result.stdout.strip()), (0, "ok"), result.stderr[-2000:])

    def test_the_readers_load_nothing_new_after_the_start(self):
        """The app's two processes share Python's unpacked files; the screen's process may load
        modules only while it holds the start lock, which is while ``warm`` runs."""
        result = self.run_phone(
            "import json, os; import luvbox_android.records as records; records.warm(); "
            "before = set(sys.modules); "
            "settings = json.dumps({'account': 'alice', 'output_dir': os.path.join(os.environ['HOME'], 'out'), "
            "'max_video_mb': 200}); "
            "from luvbox import unsaved; unsaved.record([{'tweet_id': '1', 'media_type': 'photo', 'num': 1, "
            "'reason': 'failed', 'detail': 'x'}], account='alice', output_dir=json.loads(settings)['output_dir']); "
            "from luvbox import activity; activity.record_outcome({'status': 'finished', 'message': 'm'}, "
            "origin='manual', account='alice', output_dir=json.loads(settings)['output_dir']); "
            "before = set(sys.modules); "
            "found = [records.runs(settings), records.unsaved(settings), records.retry_targets(settings), "
            "records.recent(settings), records.forget(settings, '[\"1_1\"]'), records.forget_all(settings)]; "
            "assert all('error' not in json.loads(text) for text in found), found; "
            "print(sorted(set(sys.modules) - before))")

        self.assertEqual((result.returncode, result.stdout.strip()), (0, "[]"), result.stderr[-2000:])


if __name__ == "__main__":
    unittest.main()
