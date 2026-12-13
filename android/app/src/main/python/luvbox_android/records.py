"""What the app's record screens show: past saves, media not saved, recent files.

The screen's own process calls the readers here while a save may be running
in the engine's process. They only read. ``repair`` changes the records and
is run by the engine's process, which runs one job at a time.
"""

from __future__ import annotations

import json
import os
import traceback

from . import bridge

RUN_PAGE = 30
RETRY_LIMIT = 2000  # luvbox.core.RETRY_LIMIT; that module is too heavy for the screen's process
UNSAVED_PAGE = 50
_FAILED = "기록을 읽지 못했습니다. 잠시 후 다시 시도해 주세요."
_REPAIR_FAILED = "기록을 복구하지 못했습니다. 손상된 원본은 그대로 두었습니다. 잠시 후 다시 시도해 주세요."
_CUT_OFF = "저장이 끝나기 전에 앱이 닫혔습니다. 받은 파일은 그대로입니다."
_STATUS = {"finished": ("완료", "ok"), "stopped": ("중단", "muted"), "error": ("실패", "error"),
           "interrupted": ("결과 확인 필요", "warn"), "partial": ("일부 완료", "warn"),
           "limited": ("일부만 저장", "muted"), "cancelled": ("취소", "muted"),
           "running": ("실행 중", "muted"), "busy": ("다른 작업 중이라 건너뜀", "muted")}
_ORIGIN = {"scheduled": "예약"}
_KIND = {"photo": "사진", "video": "영상", "animated_gif": "GIF"}
_REASON = {"failed": "저장 실패", "size": "용량 제한"}
# What every finished save says first; a list of past saves reads better without it.
ROUTINE = ("X가 보여 주는 좋아요 목록을 모두 확인했습니다.", "새 좋아요 확인을 마쳤습니다.")


def _text(value) -> str:
    return json.dumps(value, ensure_ascii=False, default=str)


def _scope(settings_json: str):
    settings = json.loads(settings_json)
    account = str(settings.get("account") or "").strip().lstrip("@")
    limit = settings.get("max_video_mb")
    return account, str(settings.get("output_dir") or ""), limit if type(limit) is int and limit >= 0 else 0


def _storage(account: str, output_dir: str):
    from luvbox.storage import resolve_storage
    if not account or not output_dir:
        return None
    try:
        return resolve_storage(output_dir, account, False)
    except (OSError, ValueError):
        return None


def _when(value) -> str:
    text = str(value or "").strip().replace("T", " ")
    return text[:16] if len(text) >= 16 and text[4:5] == "-" and text[7:8] == "-" and text[10:11] == " " else text


def _failure(error: BaseException) -> str:
    from luvbox.user_errors import UserFacingError, safe_ui_error
    if not isinstance(error, UserFacingError):
        traceback.print_exc()
    return bridge._reworded(safe_ui_error(error, _FAILED))


def warm() -> str:
    """Load what the readers need, once, while the app holds its start lock."""
    bridge.prepare()
    from luvbox import activity, history, protection, run_history, storage, unsaved  # noqa: F401
    from luvbox import user_errors  # noqa: F401
    # Reading the list of past saves and wording a line load more on their first use.
    activity.outcome_page(0, 1)
    bridge._reworded("")
    return "ok"


def _run_row(row: dict, saving: bool) -> dict:
    status, message = row.get("status"), str(row.get("message") or "")
    if status == "running":
        if saving:
            message = ""
        else:
            # The save's process ended without a last word.
            status, message = "interrupted", _CUT_OFF
    label, tone = _STATUS.get(status, (str(status or ""), "muted"))
    counts = [f"저장 {row.get('saved', 0):,}개", f"건너뜀 {row.get('skipped', 0):,}개"]
    missed = (row.get("size_skipped") or 0) + (row.get("failed_media") or 0)
    if missed:
        counts.append(f"저장 못 함 {missed:,}개")
    if status == "finished":
        stripped = message.strip()
        for sentence in ROUTINE:
            if stripped == sentence or stripped.startswith(sentence + " "):
                message = stripped[len(sentence):].lstrip()
                break
    return {"status": label, "tone": tone, "origin": _ORIGIN.get(row.get("origin"), ""),
            "when": _when(row.get("started_at") or row.get("finished_at")), "summary": " · ".join(counts),
            "message": bridge._reworded(message), "log": bridge._current(str(row.get("log") or ""))}


def runs(settings_json: str, page: int = 0, saving: bool = False) -> str:
    """One page of past saves, newest first. ``saving``: a save is running now."""
    try:
        bridge.prepare()
        from luvbox import run_history
        account, output_dir, _limit = _scope(settings_json)
        if not account:
            return _text({"rows": [], "total": 0, "page": 0, "pages": 0})
        found = run_history.run_page(_storage(account, output_dir), int(page), RUN_PAGE)
        rows = [row for row in found["rows"]]
        return _text({"rows": [_run_row(row, bool(saving) and index == 0 and found["page"] == 0)
                               for index, row in enumerate(rows)],
                      "total": found["total"], "page": found["page"], "pages": found["pages"]})
    except Exception as error:
        return _text({"error": _failure(error)})


def _can_retry(row: dict, limit: int) -> bool:
    # A file over the size limit only fits after the limit was raised since.
    if row["reason"] != "size" or limit == 0:
        return True
    size = row.get("size_bytes") or 0
    return row["limit_mb"] > 0 and limit > row["limit_mb"] and (size == 0 or size <= limit * 1024 * 1024)


def unsaved(settings_json: str, page: int = 0) -> str:
    """One page of media a save could not store, with what can be tried again."""
    try:
        bridge.prepare()
        from luvbox import unsaved as ledger
        from luvbox.history import archive_key
        account, output_dir, limit = _scope(settings_json)
        if not account:
            return _text({"rows": [], "total": 0, "page": 0, "pages": 0, "retryable": 0})
        found = ledger.page(account, output_dir, (ledger.FAILED, ledger.SIZE), int(page), UNSAVED_PAGE)
        rows = [{"key": archive_key(row["tweet_id"], row["num"], row["media_type"]),
                 "kind": _KIND.get(row["media_type"], ""), "author": ("@" + row["author"]) if row["author"] else "",
                 "reason": _REASON.get(row["reason"], ""), "when": _when(row["last_seen"]),
                 "detail": bridge._reworded(str(row["detail"] or "")), "retryable": _can_retry(row, limit)}
                for row in found["rows"]]
        return _text({"rows": rows, "total": found["total"], "page": found["page"], "pages": found["pages"],
                      "retryable": ledger.retryable_count(account, output_dir, limit)})
    except Exception as error:
        return _text({"error": _failure(error)})


def retry_targets(settings_json: str) -> str:
    """Every listed media that can be tried again, as the engine names them."""
    try:
        bridge.prepare()
        from luvbox import unsaved as ledger
        from luvbox.history import archive_key
        account, output_dir, limit = _scope(settings_json)
        keys, page = [], 0
        # The list itself is kept to a few hundred rows, well under what one retry accepts.
        while account and len(keys) < RETRY_LIMIT:
            found = ledger.page(account, output_dir, (ledger.FAILED, ledger.SIZE), page, 200)
            keys += [archive_key(row["tweet_id"], row["num"], row["media_type"])
                     for row in found["rows"] if _can_retry(row, limit)]
            page += 1
            if page >= found["pages"]:
                break
        return _text({"keys": keys[:RETRY_LIMIT]})
    except Exception as error:
        return _text({"error": _failure(error)})


def forget(settings_json: str, keys_json: str) -> str:
    """Take the named media off the list; files, and what a later save does, are untouched."""
    try:
        bridge.prepare()
        from luvbox import unsaved as ledger
        from luvbox.history import archive_key
        account, output_dir, _limit = _scope(settings_json)
        keys = json.loads(keys_json)
        wanted = {key for key in keys if isinstance(key, str) and key} if isinstance(keys, list) else set()
        items, page = [], 0
        while account and wanted:
            found = ledger.page(account, output_dir, (ledger.FAILED, ledger.SIZE), page, 200)
            items += [(row["tweet_id"], row["num"], row["media_type"]) for row in found["rows"]
                      if archive_key(row["tweet_id"], row["num"], row["media_type"]) in wanted]
            page += 1
            if page >= found["pages"]:
                break
        return _text({"removed": ledger.remove(account, output_dir, items=items) if items else 0})
    except Exception as error:
        return _text({"error": _failure(error)})


def forget_all(settings_json: str) -> str:
    """Take everything the list shows off it; media the person set aside elsewhere stay."""
    try:
        bridge.prepare()
        from luvbox import unsaved as ledger
        account, output_dir, _limit = _scope(settings_json)
        if not account:
            return _text({"removed": 0})
        return _text({"removed": ledger.remove(account, output_dir, kinds=(ledger.FAILED, ledger.SIZE))})
    except Exception as error:
        return _text({"error": _failure(error)})


def recent(settings_json: str, limit: int = 60) -> str:
    """The files saved last, newest first; a file that is gone is left out."""
    from contextlib import closing
    try:
        bridge.prepare()
        from luvbox.history import CatalogDamaged, ReadOnlyHistory
        account, output_dir, _limit = _scope(settings_json)
        paths = _storage(account, output_dir)
        if paths is None:
            return _text({"rows": []})
        try:
            with closing(ReadOnlyHistory(paths)) as store:
                found = store.recent_saved(max(1, min(int(limit), 500)))
        except FileNotFoundError:
            return _text({"rows": []})  # nothing was saved yet
        except CatalogDamaged as error:
            return _text({"rows": [], "damaged": True, "error": bridge._reworded(str(error))})
        return _text({"rows": [{"path": row["path"], "kind": row["media_type"],
                                "author": ("@" + row["author"]) if row["author"] else "", "when": _when(row["saved_at"])}
                               for row in found if os.path.isfile(row["path"])]})
    except Exception as error:
        return _text({"rows": [], "error": _failure(error)})


def repair(settings_json: str) -> str:
    """Rebuild damaged records. Media files and the list of what was saved are not touched."""
    try:
        bridge.prepare()
        from luvbox import recovery
        from luvbox.protection import ProtectionError
        account, output_dir, _limit = _scope(settings_json)
        try:
            result = recovery.repair_records(account, output_dir)
        except ProtectionError as error:
            return _text({"ok": False, "message": bridge._reworded(str(error))})
        counts = result.get("counts", {})
        message = (f"기록 복구를 마쳤습니다 · 파일 기록 {counts.get('media', 0):,}개, "
                   f"실행 기록 {counts.get('runs', 0):,}개를 살렸습니다. 손상된 원본은 앱 안에 따로 보관했습니다.")
        warnings = [item for item in result.get("warnings") or [] if isinstance(item, str) and item]
        return _text({"ok": True, "message": bridge._reworded(" ".join([message, *warnings]))})
    except Exception:
        traceback.print_exc()
        return _text({"ok": False, "message": _REPAIR_FAILED})
