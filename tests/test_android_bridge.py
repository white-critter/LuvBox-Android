"""The Android app's entry points, exercised on the desktop with stand-ins."""

from tests import app_data_isolation  # noqa: F401  (must precede luvbox imports)

import json
import os
import re
import shutil
import sqlite3
import sys
import tempfile
import unittest
import zipfile
from contextlib import closing
from pathlib import Path
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "android" / "app" / "src" / "main" / "python"))

from luvbox import host, login, record_share  # noqa: E402
from luvbox.history import _ARCHIVES, HistoryStore, archive_key  # noqa: E402
from luvbox.storage import resolve_storage  # noqa: E402
from luvbox.user_errors import UserRuntimeError  # noqa: E402
from luvbox_android import bridge, vault  # noqa: E402


class FakeVault:
    """Stands in for the phone's key store: reversible, bound to the context."""

    def __init__(self):
        self.contexts = []

    def protect(self, data, context):
        self.contexts.append(bytes(context))
        return b"sealed:" + bytes(context) + b":" + bytes(data)[::-1]

    def unprotect(self, data, context):
        prefix = b"sealed:" + bytes(context) + b":"
        if not bytes(data).startswith(prefix):
            raise RuntimeError("wrong key or context")
        return bytes(data)[len(prefix):][::-1]


class FakeVault2(FakeVault):
    def protect(self, data, context):
        return b"other:" + super().protect(data, context)

    def unprotect(self, data, context):
        if not bytes(data).startswith(b"other:"):
            raise RuntimeError("wrong key")
        return super().unprotect(bytes(data)[6:], context)


class Listener:
    def __init__(self):
        self.events = []

    def onEvent(self, text):
        self.events.append(json.loads(text))


class BridgeCase(unittest.TestCase):
    def setUp(self):
        self.folder = tempfile.TemporaryDirectory()
        self.addCleanup(self.folder.cleanup)
        self.root = Path(self.folder.name)
        self.vault = FakeVault()
        host.register(protect_secret=vault.make_protector(self.vault))
        self.addCleanup(host.reset)
        for target in (patch("luvbox.login.session_path", return_value=self.root / "session.bin"),
                       patch("luvbox.activity.activity_path", return_value=self.root / "activity.sqlite3"),
                       patch("luvbox.activity._legacy_row", return_value=None),
                       # Which folder an account's records are kept for is a note of its own per test.
                       patch("luvbox_android.folders.note_path", return_value=self.root / "folders.json"),
                       patch("luvbox_android.bridge.prepare")):
            target.start()
            self.addCleanup(target.stop)


class VaultTest(BridgeCase):
    def test_protector_round_trips_and_binds_the_context(self):
        protector = vault.make_protector(self.vault)

        sealed = protector(b"secret", protect=True, entropy=b"ctx")

        self.assertNotIn(b"secret", sealed)
        self.assertEqual(protector(sealed, protect=False, entropy=b"ctx"), b"secret")
        self.assertEqual(self.vault.contexts, [b"ctx"])

    def test_a_failed_unprotect_is_a_plain_value_error_without_detail(self):
        protector = vault.make_protector(self.vault)
        sealed = protector(b"secret", protect=True, entropy=b"ctx")

        with self.assertRaises(ValueError) as caught:
            protector(sealed, protect=False, entropy=b"other")

        self.assertEqual(caught.exception.args, ())
        self.assertIsNone(caught.exception.__cause__)


class LoginTest(BridgeCase):
    def test_save_login_stores_the_account_through_the_vault(self):
        result = json.loads(bridge.save_login("tokenvalue123", "12345", "Some_User"))

        self.assertEqual(result, {"ok": True, "handle": "some_user"})
        self.assertNotIn(b"tokenvalue123", (self.root / "session.bin").read_bytes())
        self.assertEqual(login.load_session_cookies(account="some_user")[0]["value"], "tokenvalue123")
        self.assertEqual(json.loads(bridge.account()), {"connected": True, "handle": "some_user"})

    def test_save_login_reports_a_bad_value_as_a_message(self):
        result = json.loads(bridge.save_login("bad token;", "12345", "someone"))

        self.assertFalse(result["ok"])
        self.assertTrue(result["message"])
        self.assertNotIn("bad token", result["message"])
        self.assertFalse((self.root / "session.bin").exists())

    def test_a_new_login_replaces_the_account_kept_before(self):
        bridge.save_login("tokenvalue123", "12345", "first")
        bridge.save_login("tokenvalue456", "67890", "second")

        self.assertEqual([row["handle"] for row in login.list_accounts()], ["second"])

    def test_logout_leaves_no_account_behind(self):
        login.save_authenticated_session("tokenvalue123", {"user_id": "12345", "handle": "first"})
        login.save_authenticated_session("tokenvalue456", {"user_id": "67890", "handle": "second"})

        self.assertEqual(json.loads(bridge.logout()), {"ok": True})

        self.assertFalse((self.root / "session.bin").exists())
        self.assertEqual(json.loads(bridge.account()), {"connected": False, "handle": ""})

    def test_a_login_store_that_cannot_be_opened_is_replaced_by_a_new_login(self):
        bridge.save_login("tokenvalue123", "12345", "first")
        host.register(protect_secret=vault.make_protector(FakeVault2()))  # as on a new phone: another key

        result = json.loads(bridge.save_login("tokenvalue456", "67890", "second"))

        self.assertEqual(result, {"ok": True, "handle": "second"})
        self.assertEqual(json.loads(bridge.account()), {"connected": True, "handle": "second"})

    def test_logout_works_when_the_login_store_cannot_be_opened(self):
        bridge.save_login("tokenvalue123", "12345", "first")
        host.register(protect_secret=vault.make_protector(FakeVault2()))

        self.assertEqual(json.loads(bridge.logout()), {"ok": True})
        self.assertFalse((self.root / "session.bin").exists())

    def test_a_failed_login_save_speaks_of_the_phone(self):
        class Broken(FakeVault):
            def protect(self, data, context):
                raise RuntimeError("no key")

        host.register(protect_secret=vault.make_protector(Broken()))

        result = json.loads(bridge.save_login("tokenvalue123", "12345", "first"))

        self.assertFalse(result["ok"])
        self.assertNotIn("Windows", result["message"])

    def test_logout_disconnects(self):
        bridge.save_login("tokenvalue123", "12345", "someone")

        self.assertEqual(json.loads(bridge.logout()), {"ok": True})

        self.assertEqual(json.loads(bridge.account()), {"connected": False, "handle": ""})


class OptionsTest(BridgeCase):
    def settings(self, **changes):
        base = {"account": "someone", "output_dir": str(self.root / "out"), "folder_mode": "author",
                "scan_mode": "quick", "include_videos": False, "include_gifs": True, "max_video_mb": 50}
        base.update(changes)
        return base

    def test_settings_become_job_options(self):
        options = bridge.job_options(self.settings())

        self.assertEqual((options.account, options.folder_mode, options.scan_mode), ("someone", "author", "quick"))
        self.assertEqual((options.include_videos, options.include_gifs, options.max_video_mb), (False, True, 50))
        self.assertEqual(options.output_dir, str(self.root / "out"))

    def test_gif_posts_stay_as_video_on_a_phone_without_the_converter(self):
        host.register(converter=lambda: None)

        self.assertEqual(bridge.job_options(self.settings(gif_format="gif")).gif_format, "mp4")

    def test_gif_format_and_size_are_passed_on_when_the_converter_is_there(self):
        program = self.root / "converter"
        program.write_bytes(b"")
        host.register(converter=lambda: program)

        options = bridge.job_options(self.settings(gif_format="gif", gif_size="480"))

        self.assertEqual((options.gif_format, options.gif_size), ("gif", "480"))

    def test_gif_format_defaults_to_gif_like_the_desktop_app(self):
        program = self.root / "converter"
        program.write_bytes(b"")
        host.register(converter=lambda: program)

        self.assertEqual(bridge.job_options(self.settings()).gif_format, "gif")

    def test_the_converter_is_found_only_where_the_app_keeps_it(self):
        (self.root / "libluvboxffmpeg.so").write_bytes(b"")

        self.assertEqual(bridge.converter_in(str(self.root)), self.root / "libluvboxffmpeg.so")
        self.assertIsNone(bridge.converter_in(str(self.root / "missing")))

    def test_media_chosen_for_another_try_are_passed_on(self):
        options = bridge.job_options(self.settings(targets=["111_1", "222_video_1"])).validate()

        self.assertEqual(options.targets, ("111_1", "222_video_1"))

    def test_unknown_settings_are_ignored_not_passed_on(self):
        options = bridge.job_options(self.settings(allow_recreate_media=True, confirm_each=True, nonsense=1))

        self.assertFalse(options.allow_recreate_media)
        self.assertFalse(options.confirm_each)

    def test_a_save_takes_in_the_pcs_records_first(self):
        options = bridge.job_options(self.settings()).validate()

        self.assertEqual(options.record_device, "휴대폰")

    def test_the_device_is_not_a_setting_a_screen_can_change(self):
        options = bridge.job_options(self.settings(record_device="PC")).validate()

        self.assertEqual(options.record_device, "휴대폰")


class RunTest(BridgeCase):
    def run_with(self, worker, settings=None):
        listener = Listener()
        settings = settings or {"account": "someone", "output_dir": str(self.root / "out")}
        with patch("luvbox.core.run_worker", side_effect=worker):
            code = bridge.run(json.dumps(settings), str(self.root / "stop"), listener)
        return code, listener.events

    def test_run_forwards_events_and_the_exit_code(self):
        def worker(options, emit, stop_file):
            emit({"type": "saved", "path": options.output_dir + "/a.jpg"})
            emit({"type": "finished", "status": "finished", "saved": 1})
            return 0

        code, events = self.run_with(worker)

        self.assertEqual(code, 0)
        self.assertEqual([event["type"] for event in events], ["saved", "finished"])

    def test_the_gif_line_says_converted_on_this_phone_when_it_will_be(self):
        program = self.root / "converter"
        program.write_bytes(b"")
        host.register(converter=lambda: program)

        def worker(options, emit, stop_file):
            emit({"type": "log", "level": "info",
                  "message": "사진은 원본, 동영상은 최고 화질로 저장합니다. GIF는 받은 뒤 이 PC에서 변환합니다."})
            return 0

        _code, events = self.run_with(worker)

        self.assertEqual(events[0]["message"],
                         "사진은 원본, 동영상은 최고 화질로 저장합니다. GIF는 받은 뒤 이 폰에서 변환합니다.")

    def test_messages_speak_of_the_phone_not_a_pc(self):
        host.register(converter=lambda: None)

        def worker(options, emit, stop_file):
            emit({"type": "log", "level": "info",
                  "message": "사진은 원본, 동영상은 최고 화질로 저장합니다. GIF는 받은 뒤 이 PC에서 변환합니다."})
            emit({"type": "finished", "status": "finished", "message": "기록은 이 PC에 안전하게 저장됐으며 다음에 반영합니다."})
            return 0

        _code, events = self.run_with(worker)

        self.assertEqual(events[0]["message"],
                         "사진은 원본, 동영상은 최고 화질로 저장합니다. 움직이는 GIF는 동영상으로 저장합니다.")
        self.assertEqual(events[1]["message"], "기록은 이 폰에 안전하게 저장됐으며 다음에 반영합니다.")

    def test_run_clears_interrupted_moves_before_saving(self):
        out = self.root / "out"
        out.mkdir()
        (out / "a.jpg").write_bytes(b"")
        (out / "a.jpg.luvbox-claim").write_bytes(b"")
        seen = []

        def worker(options, emit, stop_file):
            seen.append((out / "a.jpg").exists())
            return 0

        self.run_with(worker)

        self.assertEqual(seen, [False])

    def test_a_stop_asked_while_the_engine_was_starting_is_kept(self):
        # The app clears old requests before it starts the engine; one that
        # exists by now was made for this save.
        (self.root / "stop").write_bytes(b"")
        seen = []

        def worker(options, emit, stop_file):
            seen.append(Path(stop_file).exists())
            return 0

        self.run_with(worker)

        self.assertEqual(seen, [True])

    def stopped(self, message, reason=None, status="stopped"):
        """The last event of a save that ended this way while the app had left this stop request."""
        def worker(options, emit, stop_file):
            if reason is not None:
                Path(stop_file).write_text(reason, encoding="utf-8")
            emit({"type": "finished", "status": status, "saved": 2, "message": message})
            return 0

        _code, events = self.run_with(worker)
        return events[-1]["message"]

    def test_a_save_the_app_stopped_by_itself_says_why(self):
        lost = "와이파이가 끊겨 멈췄습니다."
        self.assertEqual(self.stopped("저장을 중단했습니다.", lost), lost)
        self.assertEqual(self.stopped("저장을 중단했습니다. 다시 실행하면 저장한 파일은 건너뜁니다.", lost), lost)
        # What else the engine had to say about that save is kept.
        self.assertEqual(
            self.stopped("저장을 중단했습니다. 저장하지 못한 2개는 ‘저장 못 한 미디어’에서 다시 시도할 수 있습니다.", lost),
            lost + " 저장하지 못한 2개는 ‘기록’의 ‘저장하지 못한 미디어’에서 다시 저장할 수 있습니다.")
        # The list of past saves says the same.
        from luvbox import activity
        self.assertEqual(activity.outcome_page()["rows"][0]["message"][:len(lost)], lost)

    def test_a_save_the_person_stopped_keeps_the_engines_words(self):
        self.assertEqual(self.stopped("저장을 중단했습니다.", ""), "저장을 중단했습니다.")
        (self.root / "stop").unlink()
        self.assertEqual(self.stopped("저장을 중단했습니다."), "저장을 중단했습니다.")

    def test_a_reason_to_stop_never_hides_how_the_save_really_ended(self):
        lost = "와이파이가 끊겨 멈췄습니다."
        self.assertEqual(self.stopped("확인을 마쳤습니다.", lost, status="finished"), "확인을 마쳤습니다.")
        self.assertEqual(self.stopped("저장 폴더에 쓸 수 없습니다.", lost, status="error"), "저장 폴더에 쓸 수 없습니다.")

    def test_the_engine_still_says_a_save_was_stopped_the_way_the_app_expects(self):
        source = (Path(__file__).resolve().parents[1] / "luvbox" / "core.py").read_text(encoding="utf-8")
        self.assertEqual(set(re.findall(r'"(저장을 중단했습니다[^"]*)"', source)),
                         {"저장을 중단했습니다.", "저장을 중단했습니다. 다시 실행하면 저장한 파일은 건너뜁니다."})

    def test_every_reworded_line_still_exists_in_the_engine(self):
        engine = Path(__file__).resolve().parents[1] / "luvbox"
        source = "".join((engine / name).read_text(encoding="utf-8") for name in ("core.py", "login.py", "storage.py"))

        for old, _new in (*bridge._WORDING, (bridge._GIF_LINE, "")):
            self.assertIn(old, source)

    def test_lines_naming_desktop_screens_are_reworded(self):
        lines = ["X 로그인이 만료됐습니다. ‘X 연결’에서 다시 연결해 주세요.",
                 "저장한 X 연결을 사용할 수 없습니다. 계정을 다시 연결해 주세요.",
                 "끝. 저장하지 못한 3개는 ‘저장 못 한 미디어’에서 다시 시도할 수 있습니다.",
                 "일부 실패. 받지 못한 파일은 ‘저장 못 한 미디어’ 목록에 남아 있으며, 필요 없으면 목록에서 지울 수 있습니다."]

        def worker(options, emit, stop_file):
            for line in lines:
                emit({"type": "log", "level": "info", "message": line})
            return 0

        _code, events = self.run_with(worker)

        for event in events:
            for word in ("‘X 연결’", "저장 못 한 미디어", "다시 연결", "Windows", "PC"):
                self.assertNotIn(word, event["message"])

    def test_lines_about_media_not_saved_point_at_the_phones_own_list(self):
        """The list is under the ‘기록’ tab, headed ‘저장하지 못한 미디어’; rows can be deleted there."""
        lines = ["끝. 저장하지 못한 3개는 ‘저장 못 한 미디어’에서 다시 시도할 수 있습니다.",
                 "일부 실패. 받지 못한 파일은 ‘저장 못 한 미디어’ 목록에 남아 있으며, 필요 없으면 목록에서 지울 수 있습니다.",
                 "미디어 2개를 받지 못했고 ‘저장 못 한 미디어’ 목록에도 남기지 못했습니다. 다시 저장해 주세요."]

        def worker(options, emit, stop_file):
            for line in lines:
                emit({"type": "log", "level": "info", "message": line})
            return 0

        _code, events = self.run_with(worker)

        self.assertEqual([event["message"] for event in events], [
            "끝. 저장하지 못한 3개는 ‘기록’의 ‘저장하지 못한 미디어’에서 다시 저장할 수 있습니다.",
            "일부 실패. 받지 못한 파일은 ‘기록’의 ‘저장하지 못한 미디어’ 목록에 남아 있으며, 필요 없으면 목록에서 지울 수 있습니다.",
            "미디어 2개를 받지 못했고 ‘저장하지 못한 미디어’ 목록에도 남기지 못했습니다. 다시 저장해 주세요."])

    def test_a_crash_is_reported_as_one_event_without_internal_detail(self):
        def worker(options, emit, stop_file):
            raise RuntimeError("C:\\secret\\path exploded")

        code, events = self.run_with(worker)

        self.assertNotEqual(code, 0)
        self.assertEqual([event["type"] for event in events], ["finished"])
        self.assertEqual(events[0]["status"], "error")
        self.assertNotIn("secret", json.dumps(events, ensure_ascii=False))

    def test_bad_settings_are_reported_with_the_engines_own_message(self):
        code, events = self.run_with(lambda *a: 0, {"account": "someone", "output_dir": str(self.root / "out"),
                                                    "folder_mode": "nonsense"})

        self.assertNotEqual(code, 0)
        self.assertEqual(events[-1]["type"], "finished")
        self.assertIn("폴더 구성", events[-1]["message"])


class RunRecordTest(BridgeCase):
    """Every save leaves one line in the list of past saves."""

    def run_with(self, worker, settings=None):
        listener = Listener()
        settings = settings or {"account": "someone", "output_dir": str(self.root / "out")}
        with patch("luvbox.core.run_worker", side_effect=worker):
            code = bridge.run(json.dumps(settings), str(self.root / "stop"), listener)
        return code, listener.events

    def rows(self):
        from luvbox import activity
        return activity.outcome_page()["rows"]

    def test_a_finished_save_is_written_to_the_list_of_past_saves(self):
        def worker(options, emit, stop_file):
            emit({"type": "log", "level": "info", "message": "좋아요 목록을 확인합니다."})
            emit({"type": "log", "level": "warning", "message": "이 PC에서 확인했습니다."})
            emit({"type": "finished", "status": "finished", "saved": 3, "skipped": 2, "size_skipped": 1,
                  "failed_media": 4, "visited": 9, "history_run_id": 7, "message": "이 PC의 목록을 모두 확인했습니다."})
            return 0

        code, _events = self.run_with(worker)

        self.assertEqual(code, 0)
        (row,) = self.rows()
        self.assertEqual((row["origin"], row["account"], row["status"]), ("manual", "someone", "finished"))
        self.assertEqual(Path(row["output_dir"]), (self.root / "out").resolve())
        self.assertEqual((row["saved"], row["skipped"], row["size_skipped"], row["failed_media"], row["visited"]),
                         (3, 2, 1, 4, 9))
        self.assertEqual(row["history_run_id"], 7)
        self.assertEqual(row["message"], "이 폰의 목록을 모두 확인했습니다.")
        self.assertEqual(row["log"], "좋아요 목록을 확인합니다.\n이 폰에서 확인했습니다.")
        self.assertRegex(row["started_at"], r"^\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d")
        self.assertLessEqual(row["started_at"], row["finished_at"])

    def test_a_scheduled_save_is_listed_as_scheduled(self):
        def worker(options, emit, stop_file):
            emit({"type": "finished", "status": "finished", "saved": 1, "skipped": 0, "message": ""})
            return 0

        with patch("luvbox.core.run_worker", side_effect=worker):
            bridge.run(json.dumps({"account": "someone", "output_dir": str(self.root / "out")}),
                       str(self.root / "stop"), Listener(), "scheduled")

        self.assertEqual([row["origin"] for row in self.rows()], ["scheduled"])

    def test_a_save_started_some_unknown_way_is_listed_as_started_by_hand(self):
        def worker(options, emit, stop_file):
            emit({"type": "finished", "status": "finished", "saved": 1, "skipped": 0, "message": ""})
            return 0

        with patch("luvbox.core.run_worker", side_effect=worker):
            bridge.run(json.dumps({"account": "someone", "output_dir": str(self.root / "out")}),
                       str(self.root / "stop"), Listener(), "nonsense")

        self.assertEqual([row["origin"] for row in self.rows()], ["manual"])

    def test_the_save_is_in_the_list_by_the_time_the_screen_hears_it_ended(self):
        """The screen reads the list again when a save ends; a row written later would be missed."""
        seen = []

        class ReadingListener(Listener):
            def onEvent(inner, text):
                super().onEvent(text)
                if json.loads(text)["type"] == "finished":
                    seen.append(len(self.rows()))

        def worker(options, emit, stop_file):
            emit({"type": "finished", "status": "finished", "saved": 1, "skipped": 0, "message": ""})
            return 0

        listener = ReadingListener()
        with patch("luvbox.core.run_worker", side_effect=worker):
            bridge.run(json.dumps({"account": "someone", "output_dir": str(self.root / "out")}),
                       str(self.root / "stop"), listener)

        self.assertEqual(seen, [1])
        self.assertEqual(len(self.rows()), 1)

    def test_a_save_that_crashed_is_written_as_failed(self):
        def worker(options, emit, stop_file):
            raise RuntimeError("C:\\secret\\path exploded")

        self.run_with(worker)

        (row,) = self.rows()
        self.assertEqual(row["status"], "error")
        self.assertNotIn("secret", json.dumps(row, ensure_ascii=False))

    def test_a_save_refused_for_its_settings_is_written_too(self):
        self.run_with(lambda *a: 0, {"account": "someone", "output_dir": str(self.root / "out"),
                                     "folder_mode": "nonsense"})

        (row,) = self.rows()
        self.assertEqual((row["status"], row["account"]), ("error", "someone"))
        self.assertIn("폴더 구성", row["message"])

    def test_a_list_that_cannot_be_written_does_not_change_the_saves_result(self):
        from luvbox import activity

        def worker(options, emit, stop_file):
            emit({"type": "finished", "status": "finished", "saved": 1, "skipped": 0, "message": ""})
            return 0

        with patch("luvbox.activity.record_outcome", side_effect=activity.ActivityError("no")):
            code, events = self.run_with(worker)

        self.assertEqual(code, 0)
        self.assertEqual([event["type"] for event in events], ["finished"])

    def test_only_the_named_fields_of_the_result_reach_the_list(self):
        def worker(options, emit, stop_file):
            emit({"type": "finished", "status": "error", "saved": 0, "skipped": 0, "message": "다시 로그인해 주세요.",
                  "auth_state": "reconnect_required", "cookie": "auth_token=SECRETVALUE", "code": "SECRETVALUE"})
            return 1

        self.run_with(worker, {"account": "someone", "output_dir": str(self.root / "out"),
                               "token": "SECRETVALUE"})

        (row,) = self.rows()
        self.assertNotIn("SECRETVALUE", json.dumps(row, ensure_ascii=False))


class LeftoverTest(BridgeCase):
    def test_a_save_starts_by_clearing_unfinished_conversion_files(self):
        output = self.root / "media"
        output.mkdir()
        leftover = output / ".luvbox-gif-killed.gif"
        leftover.write_bytes(b"partial")
        seen = []

        def worker(options, emit, stop_file):
            seen.append(leftover.exists())
            return 0

        settings = json.dumps({"account": "someone", "output_dir": str(output)})
        with patch("luvbox.core.run_worker", worker):
            bridge.run(settings, str(self.root / "stop"), lambda event: None)

        self.assertEqual(seen, [False])

    def test_a_save_starts_by_clearing_unfinished_source_recording_files(self):
        output = self.root / "media"
        (output / "author").mkdir(parents=True)
        leftover = output / "author" / ".luvbox-source-killed.jpg"
        leftover.write_bytes(b"partial")
        seen = []

        def worker(options, emit, stop_file):
            seen.append(leftover.exists())
            return 0

        settings = json.dumps({"account": "someone", "output_dir": str(output)})
        with patch("luvbox.core.run_worker", worker):
            bridge.run(settings, str(self.root / "stop"), lambda event: None)

        self.assertEqual(seen, [False])


class GalleryNoteTest(BridgeCase):
    """A file whose source was recorded is a new file to the phone's gallery."""

    def run_with(self, worker):
        output = self.root / "media"
        output.mkdir(exist_ok=True)
        listener = Listener()
        settings = json.dumps({"account": "someone", "output_dir": str(output)})
        with patch("luvbox.core.run_worker", worker):
            bridge.run(settings, str(self.root / "stop"), listener)
        return listener.events

    def test_a_skipped_file_that_got_its_source_is_shown_to_the_gallery_again(self):
        from luvbox import metadata
        from tests.fixtures import JPEG
        output = self.root / "media"
        output.mkdir()
        recorded, untouched = output / "recorded.jpg", output / "untouched.jpg"
        recorded.write_bytes(JPEG)
        untouched.write_bytes(JPEG)

        def worker(options, emit, stop_file):
            host.register(source_tool=bridge.record_source)
            result = metadata.embed_source(recorded, "100", "Example_Author", "1234567890")
            self.assertEqual(result["status"], "embedded")
            for path in (recorded, untouched):
                emit({"type": "skipped", "path": str(path)})
            emit({"type": "skipped", "path": str(output / "gone.jpg")})
            return 0

        events = self.run_with(worker)

        self.assertEqual([(event["type"], event.get("rescan", False)) for event in events],
                         [("skipped", True), ("skipped", False), ("skipped", False)])

    def test_a_refused_recording_marks_nothing(self):
        from luvbox import metadata
        output = self.root / "media"
        output.mkdir()
        broken = output / "broken.jpg"
        broken.write_bytes(b"not a picture")

        def worker(options, emit, stop_file):
            host.register(source_tool=bridge.record_source)
            self.assertEqual(metadata.embed_source(broken, "100")["status"], "failed")
            emit({"type": "skipped", "path": str(broken)})
            return 0

        events = self.run_with(worker)

        self.assertEqual([(event["type"], event.get("rescan", False)) for event in events], [("skipped", False)])


class PrepareTest(unittest.TestCase):
    def test_the_engine_is_told_to_record_sources_with_the_apps_own_writer(self):
        from luvbox import metadata
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.addCleanup(host.reset)
        host.reset()
        with patch.dict(os.environ, {"HOME": folder.name}), patch.object(bridge, "_prepared", False), \
                patch.object(tempfile, "tempdir", None):
            bridge.prepare()

            self.assertIs(host.source_tool(), bridge.record_source)
            self.assertTrue(metadata.available())


class FullCheckNoteTests(unittest.TestCase):
    def test_the_apps_marker_ends_every_full_check_note(self):
        # The save screen shows the engine's note that this save checks the whole list; it knows the note by its end.
        root = Path(__file__).resolve().parents[1]
        prefs = (root / "android" / "app" / "src" / "main" / "kotlin" / "app" / "luvbox" / "Prefs.kt").read_text(encoding="utf-8")
        marker = re.search(r'const val FULL_CHECK = "([^"]+)"', prefs)
        self.assertIsNotNone(marker)
        core = (root / "luvbox" / "core.py").read_text(encoding="utf-8")
        notes = re.findall(r'"([^"\n]*전체 목록을 확인합니다\.)"', core)
        self.assertEqual(len(notes), 3)
        for note in notes:
            with self.subTest(note=note):
                self.assertTrue(note.endswith(marker.group(1)))


class ShareTest(BridgeCase):
    """‘기록 내보내기’ and ‘기록 가져오기’: the phone's records and the PC's, through the save folder."""

    account = "someone"

    def setUp(self):
        super().setUp()
        protection = patch("luvbox.protection.state_directory", return_value=self.root / "request-protection")
        protection.start()
        self.addCleanup(protection.stop)
        self.out = self.root / "out"
        self.out.mkdir()
        self.paths = resolve_storage(self.out, self.account)
        self.settings = json.dumps({"account": "@someone", "output_dir": str(self.out),
                                    "folder_mode": "flat", "default_dir": str(self.out)})

    def saved_once(self):
        """What a save leaves behind: a file, its record and its line in the downloaded list."""
        path = self.out / "bob_111_1.jpg"
        path.write_bytes(b"photo 111")
        with closing(HistoryStore.for_storage(self.paths, protected=True)) as store:
            store.record_media("flat", {"tweet_id": "111", "num": 1, "type": "photo",
                                        "author": {"name": "bob"}}, path)
        with closing(sqlite3.connect(self.paths.record_dir / _ARCHIVES["flat"])) as db, db:
            db.execute("CREATE TABLE IF NOT EXISTS archive(entry TEXT PRIMARY KEY)")
            db.execute("INSERT OR IGNORE INTO archive(entry) VALUES (?)", ("twitter" + archive_key("111", 1, "photo"),))

    def pc_file(self):
        """A record file as the PC leaves it: made by the engine as the PC, marked by another device."""
        made = Path(record_share.export_records(self.account, self.out, device="PC")["path"])
        with zipfile.ZipFile(made) as opened:
            members = {name: opened.read(name) for name in opened.namelist()}
        manifest = json.loads(members.pop(record_share.MANIFEST))
        manifest["device_id"] = "c" * 32
        with zipfile.ZipFile(made, "w", compression=zipfile.ZIP_DEFLATED) as rewritten:
            rewritten.writestr(record_share.MANIFEST, json.dumps(manifest, ensure_ascii=False))
            for name, data in members.items():
                rewritten.writestr(name, data)
        return made

    def answer(self, call):
        return json.loads(call(self.settings))

    def test_export_leaves_the_phones_record_file(self):
        self.saved_once()

        answer = self.answer(bridge.export_records)

        self.assertEqual(answer, {"ok": True, "message": record_share.EXPORTED["휴대폰"]})
        made = self.out / "LuvBox 기록 (휴대폰, @someone).luvrec"
        with zipfile.ZipFile(made) as package:
            self.assertEqual(json.loads(package.read(record_share.MANIFEST))["device"], "휴대폰")

    def test_export_without_records_says_to_save_first(self):
        self.assertEqual(self.answer(bridge.export_records), {"ok": False, "message": record_share.NO_RECORDS})

    def test_import_takes_in_the_pcs_records(self):
        self.saved_once()
        self.pc_file()
        shutil.rmtree(self.paths.record_dir)

        # The tests run on Windows, as the PC does; the phone writes its own locations the other way.
        with patch("luvbox.record_share.local_style", return_value="posix"):
            answer = self.answer(bridge.import_records)

        self.assertEqual(answer, {"ok": True, "message": "PC 기록을 합쳤습니다. 새로 알게 된 미디어 1개."})

    def test_before_the_first_save_a_new_folder_has_no_records_to_send(self):
        shutil.rmtree(self.out)

        self.assertEqual(self.answer(bridge.export_records), {"ok": False, "message": record_share.NO_RECORDS})
        self.assertFalse(self.out.exists())

    def test_before_the_first_save_a_new_folder_has_no_pc_file_either(self):
        shutil.rmtree(self.out)

        self.assertEqual(self.answer(bridge.import_records), {"ok": False, "message": record_share.NONE_FOUND})
        self.assertFalse(self.out.exists())

    def test_a_deleted_folder_with_records_is_still_said_to_be_missing(self):
        self.saved_once()
        shutil.rmtree(self.out)

        answer = self.answer(bridge.export_records)

        self.assertFalse(answer["ok"])
        self.assertTrue(answer["message"].startswith("저장 폴더를 찾을 수 없습니다"), answer["message"])

    def test_import_with_nothing_from_the_pc(self):
        self.assertEqual(self.answer(bridge.import_records), {"ok": False, "message": record_share.NONE_FOUND})

    def test_the_engine_is_asked_as_the_phone(self):
        self.settings = json.dumps({"account": " @someone", "output_dir": str(self.out), "folder_mode": "author"})
        with patch("luvbox.record_share.import_records", return_value={"message": "합침"}) as merge:
            self.answer(bridge.import_records)

        merge.assert_called_once_with("someone", str(self.out), separate_accounts=False,
                                      folder_mode="author", device="휴대폰")

    def test_a_record_file_held_by_the_sync_app_says_so(self):
        self.saved_once()
        with patch("luvbox.record_share.export_records", side_effect=UserRuntimeError(record_share.LOCKED)):
            answer = self.answer(bridge.export_records)

        self.assertEqual(answer, {"ok": False, "message": record_share.LOCKED})

    def test_an_unexpected_failure_is_one_plain_line(self):
        with patch("luvbox.record_share.import_records", side_effect=RuntimeError("disk said no")), \
                patch("luvbox_android.bridge.traceback.print_exc") as logged:
            answer = self.answer(bridge.import_records)

        self.assertEqual(answer, {"ok": False, "message": bridge._SHARE_FAILED})
        logged.assert_called_once()

    def test_records_follow_the_folder_first(self):
        calls = []
        with patch("luvbox_android.folders.follow", side_effect=lambda *a, **k: calls.append(("follow", a, k))), \
                patch("luvbox.record_share.export_records",
                      side_effect=lambda *a, **k: calls.append("export") or {"message": "만듦", "path": ""}):
            self.answer(bridge.export_records)

        self.assertEqual(calls, [("follow", ("someone", str(self.out)), {"fallback": str(self.out)}), "export"])

    def test_record_lines_keep_their_words_on_the_phone(self):
        lines = [record_share.EXPORTED["휴대폰"], record_share.NO_RECORDS, record_share.LOCKED,
                 record_share.NONE_FOUND, record_share.NEWER, record_share.DAMAGED, record_share.UNREADABLE,
                 record_share.LAYOUT, record_share.MERGED.format(device="PC", count=3),
                 record_share.ALREADY.format(device="PC"),
                 *(line.format(device="PC") for line in record_share.SAVE_REFUSALS.values())]

        for line in lines:
            with self.subTest(line=line):
                self.assertEqual(bridge._reworded(line), line)


if __name__ == "__main__":
    unittest.main()
