"""A move that never replaces another file, for Android's shared storage.

The engine's own POSIX move creates a hard link first; shared storage refuses
hard links. Two ways are used here instead:

1. the kernel's exclusive rename (``renameat2`` with ``RENAME_NOREPLACE``),
   which is atomic and fails if the destination exists;
2. where the filesystem does not offer that, claim the destination name by
   creating it exclusively, then rename over that empty file of our own.
   The claim fails if any file is there, so a file that exists is never
   replaced. What remains: a program that puts its own file over the empty
   placeholder in the instant before the rename would lose it.
"""

from __future__ import annotations

import ctypes
import errno
import os
import platform
import stat

_AT_FDCWD = -100
_RENAME_NOREPLACE = 1
_SYSCALL_NUMBERS = {"x86_64": 316, "aarch64": 276, "arm64": 276}
_CLAIM_SUFFIX = ".luvbox-claim"
_UNSUPPORTED = {errno.EINVAL, errno.ENOSYS, getattr(errno, "ENOTSUP", errno.EINVAL),
                getattr(errno, "EOPNOTSUPP", errno.EINVAL)}


def kernel_exclusive_rename(source, destination) -> None:
    """Rename atomically, failing with ``FileExistsError`` if the name is taken."""
    libc = ctypes.CDLL(None, use_errno=True)
    old, new = os.fsencode(source), os.fsencode(destination)
    function = getattr(libc, "renameat2", None)
    if function is not None:
        function.argtypes = [ctypes.c_int, ctypes.c_char_p, ctypes.c_int, ctypes.c_char_p, ctypes.c_uint]
        function.restype = ctypes.c_int
        result = function(_AT_FDCWD, old, _AT_FDCWD, new, _RENAME_NOREPLACE)
    else:
        number = _SYSCALL_NUMBERS.get(platform.machine())
        if number is None:
            raise OSError(errno.ENOSYS, "exclusive rename is not available")
        libc.syscall.restype = ctypes.c_long
        result = libc.syscall(ctypes.c_long(number), ctypes.c_int(_AT_FDCWD), ctypes.c_char_p(old),
                              ctypes.c_int(_AT_FDCWD), ctypes.c_char_p(new), ctypes.c_uint(_RENAME_NOREPLACE))
    if result != 0:
        code = ctypes.get_errno()
        raise OSError(code, os.strerror(code), os.fspath(source), None, os.fspath(destination))


def _claim_record(destination) -> str:
    return os.fspath(destination) + _CLAIM_SUFFIX


def _claimed_move(source, destination) -> None:
    # The record says "an empty file at this name is ours". If the process
    # dies before the move, recover_claims() removes that empty file; without
    # it the engine would take the empty file for saved media.
    record = _claim_record(destination)
    with open(record, "wb"):
        pass
    try:
        descriptor = os.open(destination, os.O_CREAT | os.O_EXCL | os.O_WRONLY, 0o660)
    except BaseException:
        _remove_quietly(record)
        raise
    os.close(descriptor)
    try:
        os.replace(source, destination)
    except BaseException:
        try:
            # Only the empty file claimed above; never one that held data.
            if os.path.getsize(destination) == 0:
                os.unlink(destination)
                _remove_quietly(record)
        except OSError:
            pass
        raise
    _remove_quietly(record)


def _remove_quietly(path) -> None:
    try:
        os.unlink(path)
    except OSError:
        pass


def recover_claims(root) -> int:
    """Remove empty files that interrupted moves left under ``root``.

    Call before a save starts. Only a regular, empty file with a claim record
    beside it is removed; the record itself is always cleared.
    """
    removed = 0
    for folder, _folders, names in os.walk(root):
        for name in names:
            if not name.endswith(_CLAIM_SUFFIX):
                continue
            record = os.path.join(folder, name)
            target = record[:-len(_CLAIM_SUFFIX)]
            try:
                details = os.lstat(target)
                if stat.S_ISREG(details.st_mode) and details.st_size == 0:
                    os.unlink(target)
                    removed += 1
            except OSError:
                pass
            _remove_quietly(record)
    return removed


def move_without_overwrite(source, destination, *, exclusive_rename=None) -> None:
    """Move within one filesystem; raise ``OSError`` rather than replace a file."""
    rename = kernel_exclusive_rename if exclusive_rename is None else exclusive_rename
    try:
        rename(source, destination)
        return
    except OSError as error:
        if error.errno not in _UNSUPPORTED:
            raise
    _claimed_move(source, destination)


def remove_conversion_leftovers(root) -> int:
    """Remove the GIF converter's unfinished work files under ``root``.

    A stopped conversion removes its own; these are from a save the system
    closed. Call before a save starts, while nothing else is converting. The
    names are the ones ``luvbox.media.convert_mp4_to_gif`` makes.
    """
    removed = 0
    for folder, _folders, names in os.walk(root):
        for name in names:
            if not ((name.startswith(".luvbox-gif-palette-") and name.endswith(".bmp"))
                    or (name.startswith(".luvbox-gif-") and name.endswith(".gif"))):
                continue
            path = os.path.join(folder, name)
            try:
                if stat.S_ISREG(os.lstat(path).st_mode):
                    os.unlink(path)
                    removed += 1
            except OSError:
                pass
    return removed


def remove_source_leftovers(root) -> int:
    """Remove unfinished work files of source recording under ``root``.

    ``luvbox.metadata.embed_source`` works on hidden copies beside the media
    and removes them itself; these are from a save the system closed. Call
    before a save starts, while nothing else is recording.
    """
    removed = 0
    for folder, _folders, names in os.walk(root):
        for name in names:
            if not name.startswith(".luvbox-source-"):
                continue
            path = os.path.join(folder, name)
            try:
                if stat.S_ISREG(os.lstat(path).st_mode):
                    os.unlink(path)
                    removed += 1
            except OSError:
                pass
    return removed
