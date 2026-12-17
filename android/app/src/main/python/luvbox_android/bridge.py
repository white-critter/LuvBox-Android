"""Entry points the Android app calls in the engine process."""

from __future__ import annotations

import errno
import json
import os
import re
import sys
import tempfile
import time
import traceback
from pathlib import Path

from . import files, folders, sourcetags, vault

_prepared = False


def prepare() -> None:
    """Give the engine its folders and this system's hooks. Safe to call again."""
    global _prepared
    if _prepared:
        return
    # /data/user/0 is a link to /data/data. The engine refuses record files
    # that resolve outside their folder, so it gets the real location.
    home = Path(os.environ["HOME"]).resolve()
    data, temporary = home / "appdata", home / "tmp"
    data.mkdir(parents=True, exist_ok=True)
    temporary.mkdir(parents=True, exist_ok=True)
    os.environ["LOCALAPPDATA"] = str(data)
    os.environ["TMPDIR"] = str(temporary)
    tempfile.tempdir = None
    from luvbox import host
    # The desktop's helper program for source records does not run on a phone.
    host.register(move_without_overwrite=files.move_without_overwrite, source_tool=record_source)
    try:
        from java import jclass
    except ImportError:
        pass  # not on a device; the login then stays unavailable
    else:
        host.register(protect_secret=vault.make_protector(jclass("app.luvbox.Vault")))
        application = jclass("com.chaquo.python.Python").getPlatform().getApplication()
        folder = str(application.getApplicationInfo().nativeLibraryDir)
        host.register(converter=lambda: converter_in(folder))
    _prepared = True


_recorded = set()


def record_source(arguments, deadline):
    """The engine's source tool on the phone; remembers which files it rewrote.

    The engine swaps the rewritten copy in for the saved file. To the phone's
    gallery that is a new file, and one that was already saved is not
    announced again by the engine, so the app has to be told.
    """
    result = sourcetags.run(arguments, deadline)
    if result.returncode == 0 and arguments and arguments[0] != "-j":
        try:
            _recorded.add(os.stat(arguments[-1]).st_ino)
        except OSError:
            pass
    return result


def _gallery_note(event: dict) -> dict:
    """Mark a skipped file whose source was recorded during this save."""
    path = event.get("path")
    if event.get("type") == "skipped" and isinstance(path, str) and path and _recorded:
        try:
            if os.stat(path).st_ino in _recorded:
                return dict(event, rescan=True)
        except OSError:
            pass
    return event


_CONVERTER = "libluvboxffmpeg.so"


def converter_in(folder: str) -> Path | None:
    """The GIF converter the app ships as a native library, if it is there."""
    program = Path(folder) / _CONVERTER
    return program if program.is_file() else None


def _has_converter() -> bool:
    from luvbox import media
    return media.ffmpeg_path() is not None


_FAILED = "작업을 마치지 못했습니다. 잠시 후 다시 시도해 주세요."
_SETTINGS = ("account", "output_dir", "folder_mode", "scan_mode", "include_videos", "include_gifs", "max_video_mb",
             "gif_format", "gif_size", "targets")


def _text(value) -> str:
    return json.dumps(value, ensure_ascii=False, default=str)


def _message(error: BaseException) -> str:
    from luvbox.user_errors import safe_ui_error
    return _reworded(safe_ui_error(error, _FAILED))


def save_login(token: str, user_id: str, handle: str) -> str:
    """Keep the login the person just made in the app's browser.

    The phone keeps one account: a new login replaces whatever was kept, also
    a store that can no longer be opened (its key stays behind on another phone).
    """
    prepare()
    from luvbox import login
    try:
        try:
            login.account_state()
        except ValueError:
            login.clear_session()
        identity = login.save_authenticated_session(
            str(token), {"user_id": str(user_id), "handle": str(handle), "display_name": str(handle)})
        for other in login.list_accounts():
            if other["user_id"] != identity["user_id"]:
                login.remove_account(other["user_id"])
    except Exception as error:
        return _text({"ok": False, "message": _message(error)})
    return _text({"ok": True, "handle": identity["handle"]})


def account() -> str:
    """Whether a login is kept, and for which account."""
    prepare()
    from luvbox import login
    try:
        state = login.account_state()
    except Exception:
        return _text({"connected": False, "handle": ""})
    connected = bool(state["connected"])
    return _text({"connected": connected, "handle": state["identity"].get("handle", "") if connected else ""})


def logout() -> str:
    """Forget every kept login; works even when the store cannot be opened."""
    prepare()
    from luvbox import login
    try:
        login.clear_session()
    except Exception as error:
        return _text({"ok": False, "message": _message(error)})
    return _text({"ok": True})


def job_options(settings: dict):
    """Build the engine's options from the app's saved settings."""
    from luvbox.core import JobOptions
    chosen = {name: settings[name] for name in _SETTINGS if name in settings}
    # Before reading the likes, every save takes in the records the PC left in the save folder.
    chosen["record_device"] = "휴대폰"
    if not _has_converter():
        # Without the converter, animated GIF posts stay in X's own video form.
        chosen["gif_format"] = "mp4"
    return JobOptions(**chosen)


_GIF_LINE = "GIF는 받은 뒤 이 PC에서 변환합니다."
_UNSAVED = "‘기록’의 ‘저장하지 못한 미디어’"
_WORDING = (
    ("다른 PC나", "다른 기기나"),
    ("이 PC", "이 폰"),
    ("‘X 연결’에서 다시 연결해 주세요.", "다시 로그인해 주세요."),
    ("계정을 다시 연결해 주세요.", "다시 로그인해 주세요."),
    ("브라우저의 X에서", "X에서"),
    ("Windows 사용자 폴더의 쓰기 권한을 확인해 주세요.", "잠시 후 다시 시도해 주세요."),
    ("Windows 사용자 폴더 권한을 확인해 주세요.", "잠시 후 다시 시도해 주세요."),
    # The phone's list is under its records tab and has its own heading.
    ("받지 못한 파일은 ‘저장 못 한 미디어’ 목록에", "받지 못한 파일은 " + _UNSAVED + " 목록에"),
    ("개는 ‘저장 못 한 미디어’에서 다시 시도할 수 있습니다.", "개는 " + _UNSAVED + "에서 다시 저장할 수 있습니다."),
    ("‘저장 못 한 미디어’ 목록에도 남기지 못했습니다.", "‘저장하지 못한 미디어’ 목록에도 남기지 못했습니다."),
    # The phone's folder button is on its settings tab; making the folder again is on its save tab.
    ("저장 화면 ‘저장 위치’의 ‘폴더 선택’으로 새 위치를 골라 주세요.",
     "‘설정’ 탭 ‘저장 위치’의 ‘폴더 선택’으로 새 위치를 골라 주세요. "
     "폴더를 지웠다면 ‘저장’ 탭의 ‘폴더 다시 만들기’를 눌러 주세요."),
    ("문서 또는 사진 폴더 안의 다른 폴더를 선택해 주세요.", "‘설정’ 탭 ‘저장 위치’의 ‘폴더 선택’으로 다른 폴더를 골라 주세요."),
)
# Lines kept with past saves were written when the folder button was on the save tab.
# These are the phone's own earlier words, not the engine's.
_KEPT = (
    ("‘저장’ 탭 ‘저장 위치’의 ‘폴더 선택’", "‘설정’ 탭 ‘저장 위치’의 ‘폴더 선택’"),
    ("폴더를 지웠다면 ‘폴더 다시 만들기’를", "폴더를 지웠다면 ‘저장’ 탭의 ‘폴더 다시 만들기’를"),
)


_MISSING = "저장 폴더를 찾을 수 없습니다: "
_PLACES = ((re.compile(r"^/storage/emulated/\d+(?=/|$)"), "내장 저장공간"),
           (re.compile(r"^/storage/[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}(?=/|$)"), "SD 카드"))


def _shown_folder(message: str) -> str:
    """Name a missing folder the way the screen shows it, not by where the phone mounts it."""
    start = message.find(_MISSING)
    if start < 0:
        return message
    start += len(_MISSING)
    end = message.find("\n", start)
    end = len(message) if end < 0 else end
    folder = message[start:end]
    for place, name in _PLACES:
        folder = place.sub(name, folder)
    return message[:start] + folder + message[end:]


def _current(text: str) -> str:
    """A line the phone wrote earlier, pointing at where its buttons are today."""
    for old, new in _KEPT:
        text = text.replace(old, new)
    return text


def _reworded(message: str) -> str:
    """The engine's lines were written for the desktop app; fit them to the phone."""
    if not _has_converter():
        message = message.replace(_GIF_LINE, "움직이는 GIF는 동영상으로 저장합니다.")
    for old, new in _WORDING:
        message = message.replace(old, new)
    return _shown_folder(_current(message))


def _phone_wording(event: dict) -> dict:
    message = event.get("message")
    return dict(event, message=_reworded(message)) if isinstance(message, str) else event


_STOPPED = re.compile(r"저장을 중단했습니다\.( 다시 실행하면 저장한 파일은 건너뜁니다\.)?")


def _why_stopped(event: dict, stop_path: str) -> dict:
    """Put the app's own reason in a save it stopped by itself.

    The app writes its reason into the stop request; a person's 중지 leaves
    that file empty and keeps the engine's words.
    """
    if event.get("type") != "finished" or event.get("status") != "stopped":
        return event
    try:
        reason = Path(stop_path).read_text(encoding="utf-8").strip()
    except (OSError, ValueError):
        return event
    if not reason:
        return event
    rest = _STOPPED.sub("", str(event.get("message") or ""), count=1).strip()
    return dict(event, message=f"{reason} {rest}".strip())


def run(settings_json: str, stop_path: str, listener, origin: str = "manual") -> int:
    """Run one save; every engine event goes to ``listener.onEvent`` as JSON.

    ``origin`` is "scheduled" for a save the phone started by itself.
    """
    lines, scope, noted = [], {}, []
    scope["origin"] = "scheduled" if origin == "scheduled" else "manual"
    started = _stamp()

    def emit(event):
        event = _why_stopped(_gallery_note(_phone_wording(event)), stop_path)
        if event.get("type") == "log" and isinstance(event.get("message"), str):
            lines.append(event["message"])
        elif event.get("type") == "finished" and not noted:
            # Before the screen hears of it: the screen reads the list again when a save ends.
            noted.append(True)
            _note_outcome(event, lines, scope, started)
        listener.onEvent(_text(event))

    try:
        return _save(settings_json, stop_path, emit, scope)
    finally:
        if not noted:
            _note_outcome({}, lines, scope, started)


def _stamp() -> str:
    from datetime import datetime, timedelta, timezone
    # The engine writes its records in Korean time on every system.
    return datetime.now(timezone(timedelta(hours=9))).isoformat()


_OUTCOME = ("status", "saved", "skipped", "size_skipped", "failed_media", "visited", "message", "retry_at",
            "history_run_id")


def _note_outcome(finished: dict, lines: list, scope: dict, started: str) -> None:
    """Add this save to the list of past saves. A list that cannot be written never fails the save."""
    try:
        from luvbox import activity
        outcome = {name: finished[name] for name in _OUTCOME if name in finished}
        outcome.setdefault("status", "error")
        outcome["log"] = "\n".join(lines)[-30000:]
        activity.record_outcome(outcome, origin=scope.get("origin", "manual"), account=scope.get("account", ""),
                                output_dir=scope.get("output_dir", ""), started_at=started)
    except Exception as error:
        from luvbox.user_errors import UserFacingError
        if not isinstance(error, UserFacingError):
            traceback.print_exc()


def _save(settings_json: str, stop_path: str, emit, scope: dict) -> int:
    try:
        prepare()
        from luvbox import core
        settings = json.loads(settings_json)
        if isinstance(settings, dict):
            # Known before the settings are checked, so a refused save is listed under its account.
            scope.update(account=str(settings.get("account") or "").strip().lstrip("@"),
                         output_dir=str(settings.get("output_dir") or ""))
        options = job_options(settings).validate()
        scope.update(account=options.account, output_dir=options.output_dir)
        # The app clears old stop requests before it starts this process; one
        # that exists now was made for this save and must be honoured.
        stop = Path(stop_path)
        _recorded.clear()
        if Path(options.output_dir).is_dir():
            files.recover_claims(options.output_dir)
            files.remove_conversion_leftovers(options.output_dir)
            files.remove_source_leftovers(options.output_dir)
        # Records kept for another folder come along before anything is saved here.
        folders.follow(options.account, options.output_dir, fallback=str(settings.get("default_dir") or ""))
        code = core.run_worker(options, emit, stop)
        if code:
            # The screen shows one plain line; the phone's log says whether a file step fails in the folder.
            folders.log_steps("save", options.output_dir)
        return code
    except BaseException as error:
        from luvbox.user_errors import UserFacingError
        if not isinstance(error, UserFacingError):
            traceback.print_exc()
        emit({"type": "finished", "status": "error", "saved": 0, "skipped": 0, "message": _message(error)})
        return 99


_SHARE_FAILED = "기록을 주고받지 못했습니다. 잠시 후 다시 시도해 주세요."


def export_records(settings_json: str) -> str:
    """‘기록 내보내기’: leave this phone's records in the save folder for the PC."""
    return _share("export", settings_json)


def import_records(settings_json: str) -> str:
    """‘기록 가져오기’: merge the records the PC left in the save folder."""
    return _share("import", settings_json)


def _share(kind: str, settings_json: str) -> str:
    """One line for the settings screen's folder card, as JSON: ``{"ok", "message"}``."""
    try:
        prepare()
        from luvbox import record_share
        settings = json.loads(settings_json)
        account = str(settings.get("account") or "").strip().lstrip("@")
        output_dir = str(settings.get("output_dir") or "")
        # Records kept for another folder come along first, as before a save:
        # otherwise the new folder's empty records would be sent.
        folders.follow(account, output_dir, fallback=str(settings.get("default_dir") or ""))
        from luvbox import storage
        if not Path(output_dir).is_dir() and not storage.saved_media_missing(storage.resolve_storage(output_dir, account)):
            # A folder no save has made yet, not one that was deleted: say so, and make nothing.
            from luvbox.user_errors import UserValueError
            raise UserValueError(record_share.NONE_FOUND if kind == "import" else record_share.NO_RECORDS)
        action = record_share.import_records if kind == "import" else record_share.export_records
        result = action(account, output_dir, separate_accounts=False,
                        folder_mode=str(settings.get("folder_mode") or "flat"), device="휴대폰")
        return json.dumps({"ok": True, "message": _reworded(result["message"])}, ensure_ascii=False)
    except Exception as error:
        from luvbox.user_errors import UserFacingError
        if isinstance(error, UserFacingError):
            message = _message(error)
        else:
            traceback.print_exc()
            message = _SHARE_FAILED
        return json.dumps({"ok": False, "message": message}, ensure_ascii=False)


def probe_folder(folder: str) -> dict:
    """Try, one by one, the file operations a save needs in ``folder``."""
    import sqlite3
    root = Path(folder)
    results = {}

    def attempt(name, action):
        try:
            results[name] = str(action() or "ok")
        except BaseException as error:
            results[name] = f"FAILED {type(error).__name__}: {error}"

    part, final = root / "probe_1.jpg.part", root / "probe_1.jpg"
    marker = root / "probe_1.jpg.part.luvbox-complete"
    video_part, video = root / "probe_2.mp4.part", root / "probe_2.mp4"
    records = root / ".luvbox" / "probe"

    def cleanup():
        for path in (part, final, marker, video_part, video, records / "probe.sqlite3",
                     records / "probe.sqlite3-wal", records / "probe.sqlite3-shm"):
            path.unlink(missing_ok=True)
        for path in (records, root / ".luvbox"):
            if path.is_dir() and not any(path.iterdir()):
                path.rmdir()

    def record_file():
        records.mkdir(parents=True, exist_ok=True)
        with sqlite3.connect(records / "probe.sqlite3") as database:
            database.execute("CREATE TABLE t (a)")
            database.execute("INSERT INTO t VALUES (1)")
        return "ok"

    def exclusive():
        files.kernel_exclusive_rename(part, final)
        return "ok"

    def claimed():
        video_part.write_bytes(b"v")
        files.move_without_overwrite(video_part, video, exclusive_rename=_forced_unsupported)
        return "ok"

    def refuse():
        part.write_bytes(b"again")
        try:
            files.move_without_overwrite(part, final)
        except FileExistsError:
            return "ok"
        raise RuntimeError("an existing file was replaced")

    attempt("make folder", lambda: root.mkdir(parents=True, exist_ok=True))
    attempt("clean start", cleanup)
    attempt("unfinished file (.part)", lambda: part.write_bytes(b"new"))
    attempt("completion marker", lambda: marker.write_bytes(b"{}"))
    attempt("exclusive rename to .jpg", exclusive)
    attempt("claimed move to .mp4", claimed)
    attempt("refuse existing", refuse)
    attempt("set file time", lambda: os.utime(final, (1_700_000_000, 1_700_000_000)))
    attempt("hidden record folder + database", record_file)
    attempt("clean up", cleanup)
    return results


def _forced_unsupported(source, destination):
    raise OSError(errno.EINVAL, "forced")


# 2x2 pictures for the device check; no imaging library is needed to make them.
_SOURCE_SAMPLES = {
    "probe_source.jpg": "/9j/4AAQSkZJRgABAQAAAQABAAD/2wBDAAgGBgcGBQgHBwcJCQgKDBQNDAsLDBkSEw8UHRofHh0aHBwgJC4nICIsIxwcKDcpLDAxNDQ0Hyc5PTgyPC4zNDL/2wBDAQkJCQwLDBgNDRgyIRwhMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjL/wAARCAACAAIDASIAAhEBAxEB/8QAHwAAAQUBAQEBAQEAAAAAAAAAAAECAwQFBgcICQoL/8QAtRAAAgEDAwIEAwUFBAQAAAF9AQIDAAQRBRIhMUEGE1FhByJxFDKBkaEII0KxwRVS0fAkM2JyggkKFhcYGRolJicoKSo0NTY3ODk6Q0RFRkdISUpTVFVWV1hZWmNkZWZnaGlqc3R1dnd4eXqDhIWGh4iJipKTlJWWl5iZmqKjpKWmp6ipqrKztLW2t7i5usLDxMXGx8jJytLT1NXW19jZ2uHi4+Tl5ufo6erx8vP09fb3+Pn6/8QAHwEAAwEBAQEBAQEBAQAAAAAAAAECAwQFBgcICQoL/8QAtREAAgECBAQDBAcFBAQAAQJ3AAECAxEEBSExBhJBUQdhcRMiMoEIFEKRobHBCSMzUvAVYnLRChYkNOEl8RcYGRomJygpKjU2Nzg5OkNERUZHSElKU1RVVldYWVpjZGVmZ2hpanN0dXZ3eHl6goOEhYaHiImKkpOUlZaXmJmaoqOkpaanqKmqsrO0tba3uLm6wsPExcbHyMnK0tPU1dbX2Nna4uPk5ebn6Onq8vP09fb3+Pn6/9oADAMBAAIRAxEAPwDk6KKK+mPAP//Z",
    "probe_source.png": "iVBORw0KGgoAAAANSUhEUgAAAAIAAAACCAIAAAD91JpzAAAAEklEQVR4nGNUjl/AwMDAxAAGAA1FASYPxkisAAAAAElFTkSuQmCC",
    "probe_source.webp": "UklGRjgAAABXRUJQVlA4ICwAAADQAQCdASoCAAIAAUAmJaACdLoB+AADsAD+8NcD/zNExzH7V//kFywuuIwAAA==",
}


def check(shared_dir: str, public_dir: str = "") -> str:
    """Report, step by step, whether the engine can work on this device."""
    report = []

    def step(name, action):
        started = time.monotonic()
        try:
            value, ok = str(action()), True
        except BaseException as error:
            traceback.print_exc()
            value, ok = f"{type(error).__name__}: {error}", False
        report.append({"step": name, "ok": ok, "value": value,
                       "ms": round((time.monotonic() - started) * 1000)})

    def versions():
        import sqlite3
        import gallery_dl.version
        import requests
        import luvbox
        return (f"engine {luvbox.__version__}, python {sys.version.split()[0]}, "
                f"gallery-dl {gallery_dl.version.__version__}, requests {requests.__version__}, "
                f"sqlite {sqlite3.sqlite_version}, pid {os.getpid()}")

    def compatibility():
        from luvbox import core
        core.check_gallery_hooks()
        return "ok"

    def folders():
        from luvbox.settings import app_directory
        folder = app_directory()
        if folder != folder.resolve():
            raise RuntimeError(f"data folder is a link: {folder}")
        return folder

    def record_store():
        import sqlite3
        path = Path(os.environ["TMPDIR"]) / "check.sqlite3"
        with sqlite3.connect(path) as database:
            mode = database.execute("PRAGMA journal_mode=WAL").fetchone()[0]
        path.unlink(missing_ok=True)
        return f"journal_mode={mode}"

    root = Path(shared_dir)

    def fresh(name):
        root.mkdir(parents=True, exist_ok=True)
        source, destination = root / f"{name}.part", root / f"{name}.jpg"
        for path in (source, destination):
            path.unlink(missing_ok=True)
        source.write_bytes(b"new")
        return source, destination

    def exclusive_rename():
        source, destination = fresh("kernel")
        try:
            files.kernel_exclusive_rename(source, destination)
        except OSError as error:
            if error.errno in files._UNSUPPORTED:
                return f"not offered here ({errno.errorcode.get(error.errno, error.errno)}); the claimed move is used"
            raise
        if source.exists() or destination.read_bytes() != b"new":
            raise RuntimeError("the file did not move")
        destination.write_bytes(b"old")
        source.write_bytes(b"new")
        try:
            files.kernel_exclusive_rename(source, destination)
        except FileExistsError:
            pass
        else:
            raise RuntimeError("an existing file was replaced")
        if destination.read_bytes() != b"old":
            raise RuntimeError("an existing file was changed")
        return "offered; refuses an existing file"

    def unsupported(source, destination):
        raise OSError(errno.EINVAL, "forced")

    def claimed_move():
        source, destination = fresh("claimed")
        files.move_without_overwrite(source, destination, exclusive_rename=unsupported)
        if source.exists() or destination.read_bytes() != b"new":
            raise RuntimeError("the file did not move")
        destination.write_bytes(b"old")
        source.write_bytes(b"new")
        try:
            files.move_without_overwrite(source, destination, exclusive_rename=unsupported)
        except FileExistsError:
            pass
        else:
            raise RuntimeError("an existing file was replaced")
        if destination.read_bytes() != b"old" or source.read_bytes() != b"new":
            raise RuntimeError("a refused move changed a file")
        return "moves to a free name; refuses an existing file"

    def engine_move():
        from luvbox import media
        source, destination = fresh("engine")
        media.move_without_overwrite(source, destination)
        destination.write_bytes(b"old")
        source.write_bytes(b"new")
        try:
            media.move_without_overwrite(source, destination)
        except OSError:
            pass
        else:
            raise RuntimeError("an existing file was replaced")
        if destination.read_bytes() != b"old":
            raise RuntimeError("an existing file was changed")
        return "the engine's move uses this app's move"

    def network():
        import requests
        return f"x.com -> {requests.get('https://x.com/robots.txt', timeout=20).status_code}"

    step("prepare", prepare)
    step("versions", versions)
    step("engine compatibility check", compatibility)
    step("data folders", folders)
    step("record store", record_store)
    step("exclusive rename on shared storage", exclusive_rename)
    step("claimed move on shared storage", claimed_move)
    step("engine move on shared storage", engine_move)
    step("network", network)

    def login_protection():
        from luvbox import host
        protector = host.secret_protector()
        sealed = protector(b"check value", protect=True, entropy=b"check")
        if b"check value" in sealed or protector(sealed, protect=False, entropy=b"check") != b"check value":
            raise RuntimeError("round trip failed")
        try:
            protector(sealed, protect=False, entropy=b"other")
        except ValueError:
            return f"round trip ok ({len(sealed)} bytes); refuses another context"
        raise RuntimeError("opened with the wrong context")

    step("login protection", login_protection)

    def gif_converter():
        import subprocess
        from luvbox import media
        program = media.ffmpeg_path()
        if program is None:
            raise RuntimeError("the converter is not in the app")
        source = Path(os.environ["TMPDIR"]) / "check.mp4"
        subprocess.run([str(program), "-hide_banner", "-loglevel", "error", "-nostdin", "-y", "-f", "lavfi", "-i",
                        "testsrc2=size=160x120:rate=10:duration=1", "-c:v", "mpeg4", str(source)],
                       check=True, timeout=60)
        result = media.convert_mp4_to_gif(source)
        try:
            data = Path(result).read_bytes()
            if data[:6] != b"GIF89a":
                raise RuntimeError("the result is not a GIF")
            return f"converted a test clip: mp4 {source.stat().st_size} bytes -> gif {len(data)} bytes"
        finally:
            Path(result).unlink(missing_ok=True)
            source.unlink(missing_ok=True)

    step("gif converter", gif_converter)

    def gif_comparison():
        # Clips a developer put in the app's cache, converted by the engine's own
        # code; the same clips converted on a PC must give the same digests.
        import hashlib
        from luvbox import media
        results = []
        for source in sorted((Path(os.environ["HOME"]).resolve().parent / "cache" / "compare").glob("*.mp4")):
            for size in ("original", "480"):
                result = Path(media.convert_mp4_to_gif(source, size=size))
                try:
                    data = result.read_bytes()
                    results.append(f"{source.stem}/{size}: {len(data)} {hashlib.sha256(data).hexdigest()}")
                finally:
                    result.unlink(missing_ok=True)
        return "; ".join(results) or "no clips to compare"

    step("gif comparison", gif_comparison)
    def source_record():
        # Each kind of file gets a source here, in the folder saves really use;
        # the results stay in the check folder so a PC can read them back.
        import base64
        import hashlib
        import shutil
        import subprocess
        from luvbox import media, metadata
        work = Path(public_dir) if public_dir else root
        # The folder check further down makes the check folder; on a fresh phone this step comes first.
        work.mkdir(parents=True, exist_ok=True)
        kept = root / "sourcecheck"
        shutil.rmtree(kept, ignore_errors=True)
        kept.mkdir(parents=True)
        samples = {name: base64.b64decode(data) for name, data in _SOURCE_SAMPLES.items()}
        clip = work / "probe_source.mp4"
        subprocess.run([str(media.ffmpeg_path()), "-hide_banner", "-loglevel", "error", "-nostdin", "-y", "-f", "lavfi",
                        "-i", "testsrc2=size=160x120:rate=10:duration=1", "-c:v", "mpeg4", str(clip)],
                       check=True, timeout=60)
        animated = Path(media.convert_mp4_to_gif(clip))
        samples["probe_source.gif"] = animated.read_bytes()
        animated.unlink()
        samples["probe_source.mp4"] = clip.read_bytes()
        expected = {"author": "Example_Author", "author_id": "1234567890", "profile_url": "https://x.com/Example_Author"}
        results = []
        for name, data in samples.items():
            target = work / name
            target.write_bytes(data)
            try:
                outcome = metadata.embed_source(target, "100", "Example_Author", "1234567890",
                                                text="본문 <a&b> #tag\n둘째 줄")
                if (outcome["status"], outcome["author_status"], outcome["text_status"]) != ("embedded",) * 3:
                    raise RuntimeError(f"{name}: {outcome['status']} ({outcome['reason']})")
                if metadata.read_source(target) != "https://x.com/i/web/status/100" \
                        or metadata.read_author(target) != expected:
                    raise RuntimeError(f"{name}: read back differently")
                written = target.read_bytes()
                (kept / name).write_bytes(written)
                results.append(f"{name} {len(data)}->{len(written)} {hashlib.sha256(written).hexdigest()[:12]}")
            finally:
                target.unlink(missing_ok=True)
        strays = [path.name for path in work.iterdir() if path.name.startswith(".luvbox-source-")]
        if strays:
            raise RuntimeError(f"work files left: {strays}")
        return "; ".join(results)

    step("source record", source_record)

    def record_lists():
        # What the record screens read, for a save folder and an account used only here.
        import base64
        import shutil
        from luvbox import unsaved as ledger
        from luvbox.history import HistoryStore
        from luvbox.storage import records_root, resolve_storage
        from . import records
        account, folder = "luvbox_check", root / "lists"
        shutil.rmtree(folder, ignore_errors=True)
        folder.mkdir(parents=True)
        settings = _text({"account": account, "output_dir": str(folder), "max_video_mb": 200})
        paths = resolve_storage(folder, account)
        try:
            picture = folder / "luvbox_check_1_1.jpg"
            picture.write_bytes(base64.b64decode(_SOURCE_SAMPLES["probe_source.jpg"]))
            store = HistoryStore.for_storage(paths)
            try:
                store.record_media("flat", {"tweet_id": "1", "num": 1, "type": "photo",
                                            "author": {"name": account, "id": 1}}, picture)
                store.start_run("flat")  # a save that never ended
            finally:
                store.close()
            ledger.record([{"tweet_id": "2", "media_type": "video", "num": 1, "reason": ledger.FAILED}],
                          account=account, output_dir=str(folder))
            runs, unsaved = json.loads(records.runs(settings)), json.loads(records.unsaved(settings))
            recent, targets = json.loads(records.recent(settings)), json.loads(records.retry_targets(settings))
            for found in (runs, unsaved, recent, targets):
                if found.get("error"):
                    raise RuntimeError(found["error"])
            if not runs["rows"] or runs["rows"][0]["status"] != "결과 확인 필요":
                raise RuntimeError(f"the cut-off save is not listed: {runs['rows'][:1]}")
            if [row["key"] for row in unsaved["rows"]] != ["2_video_1"] or targets["keys"] != ["2_video_1"]:
                raise RuntimeError(f"unsaved list: {unsaved['rows']} {targets}")
            if [row["path"] for row in recent["rows"]] != [str(picture)]:
                raise RuntimeError(f"recent list: {recent['rows']}")
            return f"past saves {runs['total']}, not saved 1 (retry {targets['keys'][0]}), recent 1"
        finally:
            ledger.remove(account, str(folder))
            if paths.record_dir.parent.parent == records_root():
                shutil.rmtree(paths.record_dir.parent, ignore_errors=True)
            shutil.rmtree(folder, ignore_errors=True)

    step("record lists", record_lists)
    if public_dir:
        from .folders import log_steps, usable  # by name: the step "folders" above hides the module here
        step("public folder: folder check", lambda: usable(public_dir))
        log_steps("check", public_dir)  # the line a refused folder leaves in the phone's log
        outcome = probe_folder(public_dir)
        for name, value in outcome.items():
            report.append({"step": f"public folder: {name}", "ok": not value.startswith("FAILED"),
                           "value": value[:200], "ms": 0})
    for leftover in root.glob("*"):
        if leftover.is_file():
            leftover.unlink(missing_ok=True)
    return json.dumps(report, ensure_ascii=False)
