"""Fixtures the phone tests share; taken from the desktop program's tests."""

import base64
import io
import sqlite3
import struct
from contextlib import closing
from pathlib import Path


def damage_media_table(path: Path):
    """Add an unreadable cell to a leaf page, leaving real cells intact.

    SQLite then refuses the table, while every real row stays on its page.
    """
    with closing(sqlite3.connect(path)) as connection:
        connection.execute("PRAGMA wal_checkpoint(TRUNCATE)")
        size = connection.execute("PRAGMA page_size").fetchone()[0]
        root = connection.execute("SELECT rootpage FROM sqlite_master WHERE name='media'").fetchone()[0]
        connection.execute("PRAGMA journal_mode=DELETE")
    data = bytearray(path.read_bytes())
    pending, leaves = [root], []
    while pending:
        number = pending.pop()
        page = data[(number - 1) * size:number * size]
        cells = int.from_bytes(page[3:5], "big")
        if page[0] == 0x05:
            pending.append(int.from_bytes(page[8:12], "big"))
            pending.extend(int.from_bytes(page[int.from_bytes(page[12 + 2 * i:14 + 2 * i], "big"):][:4], "big")
                           for i in range(cells))
        elif page[0] == 0x0D:
            leaves.append(number)
    target = (leaves[len(leaves) // 2] - 1) * size
    cells = int.from_bytes(data[target + 3:target + 5], "big")
    offset = 8 + 2 * (cells + 1)
    content = int.from_bytes(data[target + 5:target + 7], "big") or size
    if content - offset < 6:
        raise AssertionError("The corruption fixture needs six unused bytes")
    # payload size 3, rowid 800, record header size 2, one-byte TEXT (serial 15),
    # invalid UTF-8. SQL decoding fails, and page salvage skips just this fake
    # cell. Pointing at the last row's data could accidentally produce a valid
    # phantom SQL row depending on the path/timestamp bytes at the page end.
    data[target + 3:target + 5] = (cells + 1).to_bytes(2, "big")
    data[target + 8 + 2 * cells:target + 10 + 2 * cells] = offset.to_bytes(2, "big")
    data[target + offset:target + offset + 6] = b"\x03\x86\x20\x02\x0f\xff"
    path.write_bytes(bytes(data))


JPEG = base64.b64decode("/9j/4AAQSkZJRgABAQAAAQABAAD/2wBDAAgGBgcGBQgHBwcJCQgKDBQNDAsLDBkSEw8UHRofHh0aHBwgJC4nICIsIxwcKDcpLDAxNDQ0Hyc5PTgyPC4zNDL/2wBDAQkJCQwLDBgNDRgyIRwhMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjL/wAARCAACAAIDASIAAhEBAxEB/8QAHwAAAQUBAQEBAQEAAAAAAAAAAAECAwQFBgcICQoL/8QAtRAAAgEDAwIEAwUFBAQAAAF9AQIDAAQRBRIhMUEGE1FhByJxFDKBkaEII0KxwRVS0fAkM2JyggkKFhcYGRolJicoKSo0NTY3ODk6Q0RFRkdISUpTVFVWV1hZWmNkZWZnaGlqc3R1dnd4eXqDhIWGh4iJipKTlJWWl5iZmqKjpKWmp6ipqrKztLW2t7i5usLDxMXGx8jJytLT1NXW19jZ2uHi4+Tl5ufo6erx8vP09fb3+Pn6/8QAHwEAAwEBAQEBAQEBAQAAAAAAAAECAwQFBgcICQoL/8QAtREAAgECBAQDBAcFBAQAAQJ3AAECAxEEBSExBhJBUQdhcRMiMoEIFEKRobHBCSMzUvAVYnLRChYkNOEl8RcYGRomJygpKjU2Nzg5OkNERUZHSElKU1RVVldYWVpjZGVmZ2hpanN0dXZ3eHl6goOEhYaHiImKkpOUlZaXmJmaoqOkpaanqKmqsrO0tba3uLm6wsPExcbHyMnK0tPU1dbX2Nna4uPk5ebn6Onq8vP09fb3+Pn6/9oADAMBAAIRAxEAPwDk6KKK+mPAP//Z")


PNG = base64.b64decode("iVBORw0KGgoAAAANSUhEUgAAAAIAAAACCAIAAAD91JpzAAAAEklEQVR4nGNUjl/AwMDAxAAGAA1FASYPxkisAAAAAElFTkSuQmCC")


WEBP = base64.b64decode("UklGRjgAAABXRUJQVlA4ICwAAADQAQCdASoCAAIAAUAmJaACdLoB+AADsAD+8NcD/zNExzH7V//kFywuuIwAAA==")


def image_payload(data, suffix):
    """Compare encoded image bytes, a stronger check than decoded pixel equality."""
    if suffix == ".jpg":
        return data[data.index(b"\xff\xda"):]
    if suffix == ".png":
        result, offset = [], 8
        while offset < len(data):
            size = struct.unpack(">I", data[offset:offset + 4])[0]
            kind = data[offset + 4:offset + 8]
            if kind in {b"IHDR", b"IDAT"}:
                result.append((kind, data[offset + 8:offset + 8 + size]))
            offset += size + 12
        return result
    result, offset = [], 12
    while offset < len(data):
        kind, size = data[offset:offset + 4], struct.unpack("<I", data[offset + 4:offset + 8])[0]
        if kind in {b"VP8 ", b"VP8L", b"ALPH"}:
            result.append((kind, data[offset + 8:offset + 8 + size]))
        offset += size + 8 + size % 2
    return result


def atoms(data):
    result, offset = [], 0
    while offset + 8 <= len(data):
        size, kind = struct.unpack(">I4s", data[offset:offset + 8])
        header = 8
        if size == 1:
            size, header = struct.unpack(">Q", data[offset + 8:offset + 16])[0], 16
        if size == 0:
            size = len(data) - offset
        if size < header:
            raise AssertionError("invalid atom")
        result.append((kind, data[offset + header:offset + size]))
        offset += size
    return result
