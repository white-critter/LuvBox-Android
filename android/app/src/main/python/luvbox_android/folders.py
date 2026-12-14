"""The save folder the person chose, and taking an account's records along when it changes.

The engine keeps one set of records per save folder. Like the desktop app,
the phone moves nothing when another folder is chosen: the files stay where
they are and the records go on in the new folder, so nothing already saved
is saved again. Only the engine's process calls these, one job at a time.
"""

from __future__ import annotations

import errno
import json
import os
import sys
import tempfile
import uuid
from pathlib import Path

_UNUSABLE = "이 폴더에는 저장할 수 없습니다. 다른 폴더를 골라 주세요."
_RECORD_FOLDERS = (".luvbox", ".xlikesaver")  # luvbox.storage keeps its own copies of the records in these


def note_path() -> Path:
    from luvbox.settings import app_directory
    return app_directory() / "phone-folders.json"


def _notes() -> dict:
    try:
        notes = json.loads(note_path().read_text(encoding="utf-8"))
    except (OSError, ValueError):
        return {}
    return notes if isinstance(notes, dict) else {}


def _key(account: str) -> str:
    return str(account or "").strip().lstrip("@").lower()


def known(account: str) -> str:
    """The folder this account's records were last kept for, or nothing."""
    folder = _notes().get(_key(account))
    return folder if isinstance(folder, str) else ""


def remember(account: str, output_dir: str) -> None:
    notes = _notes()
    notes[_key(account)] = str(output_dir)
    target = note_path()
    target.parent.mkdir(parents=True, exist_ok=True)
    temporary = target.with_name(target.name + ".tmp")
    temporary.write_text(json.dumps(notes, ensure_ascii=False), encoding="utf-8")
    os.replace(temporary, target)


def usable(folder: str) -> Path:
    """The folder as the engine will name it, once a file could be made in it."""
    from luvbox.user_errors import UserValueError
    try:
        path = Path(str(folder)).expanduser().resolve()
        if not str(folder).strip() or any(part.lower() in _RECORD_FOLDERS for part in path.parts):
            raise UserValueError(_UNUSABLE)
        path.mkdir(parents=True, exist_ok=True)
        with tempfile.TemporaryFile(dir=path):
            pass
    except (OSError, RuntimeError) as error:
        # The steps tried again can pass where the check failed: the error itself goes first.
        log_steps("folder change", folder, make=True, refused_by=error)
        raise UserValueError(_UNUSABLE) from None
    return path


def _failure(error: BaseException) -> str:
    """The kind of error without its text: the text can name the folder or a file."""
    code = getattr(error, "errno", None)
    return f"{type(error).__name__} {errno.errorcode.get(code, code) if isinstance(code, int) else ''}".strip()


def _steps(path: Path, make: bool) -> list[str]:
    """The file operations of the folder check (``tempfile.TemporaryFile``), tried one by one, then a plain file."""
    done = []

    def attempt(name, action):
        try:
            value = action()
        except Exception as error:
            done.append(f"{name}: {_failure(error)}")
            return None, False
        done.append(f"{name}: ok")
        return value, True

    if make:
        if not attempt("make folder", lambda: path.mkdir(parents=True, exist_ok=True))[1]:
            return done
    elif not path.is_dir():
        return ["folder: missing"]  # a folder that went away is not made again here
    flags = getattr(tempfile, "_bin_openflags", os.O_RDWR | os.O_CREAT | os.O_EXCL)
    if hasattr(os, "O_TMPFILE"):
        attempt("unnamed file", lambda: os.close(os.open(path, (flags | os.O_TMPFILE) & ~os.O_CREAT, 0o600)))
    # mkstemp makes the file with the same name pattern and flags as TemporaryFile's second way.
    created, ok = attempt("create", lambda: tempfile.mkstemp(dir=path))
    if ok:
        handle, name = created
        removed = attempt("remove while open", lambda: os.unlink(name))[1]
        attempt("file info", lambda: os.fstat(handle))
        attempt("close", lambda: os.close(handle))
        if not removed:
            attempt("remove after close", lambda: os.unlink(name))
    # The way a save writes each file. Only a new file: one already there is never written or removed.
    plain, made = path / f"luvbox-check-{uuid.uuid4().hex[:8]}.jpg.part", []

    def write_plain():
        with open(plain, "xb") as written:
            made.append(True)
            written.write(b"x")

    attempt("plain file", write_plain)
    if made:
        attempt("remove plain file", plain.unlink)
    return done


# Android's standard folders at the top of a storage; any other name could be the person's own.
_STANDARD_FOLDERS = ("Alarms", "Android", "Audiobooks", "DCIM", "Documents", "Download", "Movies", "Music",
                     "Notifications", "Pictures", "Podcasts", "Recordings", "Ringtones")


def _where(folder: str) -> str:
    """Which storage the folder is on and its standard top folder; nothing the person named."""
    parts = [part for part in str(folder).replace("\\", "/").split("/") if part]
    if parts[:2] == ["storage", "emulated"] and len(parts) >= 3:
        area, rest = "primary", parts[3:]
    elif parts[:1] == ["storage"] and len(parts) >= 2:
        area, rest = "removable", parts[2:]
    else:
        return "other"
    if not rest:
        return f"{area} top"
    return f"{area} {rest[0] if rest[0] in _STANDARD_FOLDERS else 'other'}"


def _all_files_access() -> str:
    """Whether this process (the engine's) holds the access to all files: yes, no, or unknown."""
    try:
        from java import jclass
        return "yes" if jclass("android.os.Environment").isExternalStorageManager() else "no"
    except Exception:
        return "unknown"  # off the phone, or an Android without that access (before 11)


def log_steps(origin: str, folder: str, make: bool = False, refused_by: BaseException | None = None) -> None:
    """Write to the phone's log which step of making a file in ``folder`` fails, and with which error."""
    facts = [f"where: {_where(folder)}", f"all files access: {_all_files_access()}"]
    if refused_by is not None:
        facts.append(f"refused by: {_failure(refused_by)}")
    try:
        steps = _steps(Path(str(folder)).expanduser(), make)
    except Exception as error:
        steps = [f"check: {_failure(error)}"]
    print(f"LuvBox folder check ({origin}): " + "; ".join(facts + steps), file=sys.stderr, flush=True)


def follow(account: str, output_dir: str, fallback: str = "") -> None:
    """Bring ``account``'s records to ``output_dir`` if they were kept for another folder.

    ``fallback`` is where records made before folders were noted would be: the
    folder the screen was using, or the usual one. It counts only if records
    are kept for it. A folder that is not there is left to the engine, which
    knows a missing folder from a new one, unless the records are kept for
    another folder: starting empty there would save everything again.
    """
    from luvbox import storage
    from luvbox.user_errors import UserValueError
    destination = storage.resolve_storage(output_dir, account)
    noted = known(account)
    previous = noted
    if not previous and str(fallback or "").strip():
        kept = storage.resolve_storage(fallback, account)
        if (kept.record_dir / ".luvbox-history.sqlite3").is_file():
            previous = str(kept.output_dir)
    source = storage.resolve_storage(previous, account) if previous else None
    if not destination.output_dir.is_dir():
        if source is not None and source.output_dir != destination.output_dir:
            raise UserValueError(storage.missing_media_help(destination))
        return
    if source is not None:
        if source.output_dir != destination.output_dir:
            if source.output_dir.is_dir():
                storage.migrate_records(source, destination)
            else:
                # The folder itself was moved or renamed: its files are found again at the same places.
                storage.adopt_moved_folder(source, destination)
    if noted != str(destination.output_dir):
        remember(account, str(destination.output_dir))


def change(settings_json: str) -> str:
    """The person picked another folder: check it and take the records along."""
    from . import bridge
    try:
        bridge.prepare()
        settings = json.loads(settings_json)
        account = _key(settings.get("account"))
        folder = usable(settings.get("output_dir") or "")
        if account:
            follow(account, str(folder), fallback=str(settings.get("previous_dir") or ""))
    except Exception as error:
        from luvbox.user_errors import UserFacingError
        if not isinstance(error, UserFacingError):
            import traceback
            traceback.print_exc()
        return bridge._text({"ok": False, "message": bridge._message(error)})
    return bridge._text({"ok": True, "output_dir": str(folder)})
