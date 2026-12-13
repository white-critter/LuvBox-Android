"""Source records written by the app itself.

The desktop app hands these commands to a bundled helper program that does not
run on a phone. ``run`` answers the same few commands ``luvbox.metadata``
sends: read the source fields of a file, or write them into the private copy
the engine made. The record is a standard XMP packet in the place each file
format reserves for it, so the desktop app reads what the phone wrote.

Anything this module does not fully understand is refused, never guessed: the
engine then keeps the original file as it was.
"""

from __future__ import annotations

import io
import json
import mmap
import os
import re
import struct
import subprocess
import time
import zlib
from xml.etree import ElementTree

RDF = "http://www.w3.org/1999/02/22-rdf-syntax-ns#"
DC = "http://purl.org/dc/elements/1.1/"
XMP = "http://ns.adobe.com/xap/1.0/"
META = "adobe:ns:meta/"
XML = "http://www.w3.org/XML/1998/namespace"

_PACKET_LIMIT = 4 * 1024 * 1024
_COPY_BYTES = 1024 * 1024
_LANG = f"{{{XML}}}lang"
_LI = f"{{{RDF}}}li"
_DESCRIPTION = f"{{{RDF}}}Description"
_CONTAINERS = {f"{{{RDF}}}{name}" for name in ("Bag", "Seq", "Alt")}
# name the engine uses: (namespace, property, kind, container for a new one)
_FIELDS = {
    "XMP-dc:Source": (DC, "source", "text", ""),
    "XMP-dc:Description": (DC, "description", "alt", "Alt"),
    "XMP-dc:Creator": (DC, "creator", "list", "Seq"),
    "XMP-dc:Relation": (DC, "relation", "list", "Bag"),
    "XMP-xmp:Identifier": (XMP, "Identifier", "list", "Bag"),
}
_OPERATION = re.compile(
    r"-(XMP-dc:Source|XMP-dc:Description-x-default|XMP-dc:Creator|XMP-dc:Relation|XMP-xmp:Identifier)"
    r"(<=|\+=|-=|=)(.*)\Z", re.DOTALL)
_DECLARED = re.compile(r"<\?xml\s[^>]*?encoding\s*=\s*[\"']([^\"']*)")
_PREFIX = re.compile(r"[A-Za-z_][A-Za-z0-9_.-]*\Z")
_FORBIDDEN = re.compile("[^\t\n\r\x20-퟿-�\U00010000-\U0010ffff]")


class _Refused(ValueError):
    """The file or its record is not something this writer handles."""


def run(arguments, deadline: float) -> subprocess.CompletedProcess:
    """Answer one command of ``luvbox.metadata``; a refusal is exit status 1."""
    arguments = list(arguments)
    try:
        output = _execute(arguments, deadline)
    except TimeoutError:
        raise
    except Exception:
        return subprocess.CompletedProcess(arguments, 1, "", "")
    return subprocess.CompletedProcess(arguments, 0, output, "")


def _execute(arguments: list, deadline: float) -> str:
    if len(arguments) >= 2 and arguments[0] == "-j":
        path = arguments[-1]
        with _View(path) as view:
            packet = _layout(view).packet
        record = _Record(packet)
        return json.dumps([{"SourceFile": path, **record.fields()}], ensure_ascii=False)
    if len(arguments) >= 4 and arguments[:2] == ["-overwrite_original_in_place", "-P"]:
        path = arguments[-1]
        operations = []
        for argument in arguments[2:-1]:
            match = _OPERATION.match(argument)
            if match is None:
                raise _Refused("unknown command")
            operations.append(match.groups())
        _write(path, operations, deadline)
        return ""
    raise _Refused("unknown command")


def _write(path: str, operations: list, deadline: float) -> None:
    work = path + "_exiftool_tmp"  # a name the engine already removes after a failure
    with _View(path) as view:
        layout = _layout(view)
        record = _Record(layout.packet)
        record.change(operations)
        pieces = _merged(layout.pieces(record.packet()))
        size = len(view)
        append_only = bool(pieces) and pieces[0] == (0, size)
        if not append_only:
            with open(work, "wb") as output:
                for piece in pieces:
                    _emit(output, view, piece, deadline)
    if append_only:
        with open(path, "ab") as output:
            for piece in pieces[1:]:
                output.write(piece)
    else:
        os.replace(work, path)


def _merged(pieces: list) -> list:
    """Join neighbouring pieces so an untouched file shows as one range."""
    result = []
    for piece in pieces:
        if isinstance(piece, tuple):
            if piece[0] == piece[1]:
                continue
            if result and isinstance(result[-1], tuple) and result[-1][1] == piece[0]:
                result[-1] = (result[-1][0], piece[1])
                continue
        elif not piece:
            continue
        result.append(piece)
    return result


def _emit(output, view, piece, deadline: float) -> None:
    if not isinstance(piece, tuple):
        output.write(piece)
        return
    start, end = piece
    while start < end:
        if time.monotonic() >= deadline:
            raise TimeoutError("metadata timeout")
        step = min(_COPY_BYTES, end - start)
        output.write(view[start:start + step])
        start += step


class _View:
    """The file's bytes without loading them: videos can be very large."""

    def __init__(self, path: str):
        self._path = path

    def __enter__(self):
        self._file = open(self._path, "rb")
        try:
            self._map = mmap.mmap(self._file.fileno(), 0, access=mmap.ACCESS_READ)
        except BaseException:
            self._file.close()
            raise
        return self._map

    def __exit__(self, *_error):
        self._map.close()
        self._file.close()


# ---------------------------------------------------------------- the record

class _Record:
    """One XMP packet, parsed just far enough to change five properties."""

    def __init__(self, packet: bytes | None):
        self._prefixes = {}
        if packet is None:
            self._root = ElementTree.Element(f"{{{META}}}xmpmeta")
            self._rdf = ElementTree.SubElement(self._root, f"{{{RDF}}}RDF")
            return
        if len(packet) > _PACKET_LIMIT:
            raise _Refused("record too large")
        text = _decoded(packet)
        # Text in another encoding without its mark reads as UTF-8 full of NUL
        # bytes; the parser would then see what this check cannot.
        declared = _DECLARED.search(text)
        if "\0" in text or (declared and declared.group(1).lower() not in {"utf-8", "utf8"}):
            raise _Refused("a record in another encoding")
        if "<!DOCTYPE" in text or "<!ENTITY" in text:
            raise _Refused("document type in a record")
        root = None
        for event, item in ElementTree.iterparse(io.BytesIO(text.encode("utf-8")), events=("start", "start-ns")):
            if event == "start-ns":
                prefix, uri = item
                if prefix and uri not in self._prefixes:
                    self._prefixes[uri] = prefix
            elif root is None:
                root = item
        if root is None:
            raise _Refused("empty record")
        if root.tag == f"{{{RDF}}}RDF":
            self._root = ElementTree.Element(f"{{{META}}}xmpmeta")
            self._root.append(root)
            self._rdf = root
        else:
            found = [child for child in root if child.tag == f"{{{RDF}}}RDF"]
            if root.tag not in {f"{{{META}}}xmpmeta", f"{{{META}}}xapmeta"} or len(found) != 1:
                raise _Refused("not a record")
            self._root, self._rdf = root, found[0]
        _drop_layout_space(self._root)

    # reading

    def fields(self) -> dict:
        result = {}
        for name, (namespace, local, kind, _container) in _FIELDS.items():
            values = self._values(namespace, local, kind)
            if values is None:
                continue
            if kind != "list":
                result[name] = values
            elif values:
                result[name] = values[0] if len(values) == 1 else values
        return result

    def _hit(self, namespace: str, local: str):
        """Where the property is: (description, element or None for an attribute)."""
        name, hits = f"{{{namespace}}}{local}", []
        for description in self._rdf:
            if description.tag != _DESCRIPTION:
                continue
            if name in description.attrib:
                hits.append((description, None))
            hits.extend((description, child) for child in description if child.tag == name)
        if len(hits) > 1:
            raise _Refused("a property recorded twice")
        return hits[0] if hits else None

    def _values(self, namespace: str, local: str, kind: str):
        hit = self._hit(namespace, local)
        if hit is None:
            return None
        description, element = hit
        if element is None:
            value = description.attrib[f"{{{namespace}}}{local}"]
            return value if kind != "list" else [value]
        container = _container(element)
        if kind == "text":
            if container is not None:
                raise _Refused("a list where one value belongs")
            return _plain(element, ())
        if container is None:
            value = _plain(element, ())
            return value if kind == "alt" else [value]
        if kind == "list":
            return [_plain(item, ()) for item in _items(container)]
        for item in _items(container):
            if item.get(_LANG, "x-default") == "x-default":
                return _plain(item, (_LANG,))
        for item in _items(container):
            _plain(item, (_LANG,))
        return None

    # writing

    def change(self, operations: list) -> None:
        """Apply one command's changes: (field, operator, value) in the order given."""
        lists = {}
        for name, operator, value in operations:
            if name == "XMP-dc:Description-x-default" and operator == "<=":
                with open(value, encoding="utf-8", newline="") as source:
                    self._set_default_text(source.read())
                continue
            kind = _FIELDS[name][2] if name in _FIELDS else ""
            if kind == "text" and operator == "=":
                self._set_text(_FIELDS[name][0], _FIELDS[name][1], value)
            elif kind == "list" and operator in {"+=", "-="}:
                removed, added = lists.setdefault(name, ([], []))
                (added if operator == "+=" else removed).append(value)
            else:
                raise _Refused("unknown command")
        for name, (removed, added) in lists.items():
            self._change_list(*_FIELDS[name][:2], _FIELDS[name][3], removed, added)

    def _element(self, namespace: str, local: str):
        """The property as an empty-or-container element, and its single plain value if it had one.

        A missing property is made; an attribute or a plain value is lifted out
        so the caller can put it back in the shape it needs.
        """
        hit = self._hit(namespace, local)
        name = f"{{{namespace}}}{local}"
        if hit is not None and hit[1] is not None:
            element = hit[1]
            if _container(element) is not None:
                return element, None
            value, element.text = _plain(element, ()), None
            return element, value
        if hit is not None:
            description = hit[0]
            value = description.attrib.pop(name)
            return ElementTree.SubElement(description, name), value
        prefix = f"{{{namespace}}}"
        for description in self._rdf:
            if description.tag == _DESCRIPTION and (
                    any(child.tag.startswith(prefix) for child in description)
                    or any(key.startswith(prefix) for key in description.attrib)):
                return ElementTree.SubElement(description, name), None
        description = ElementTree.SubElement(self._rdf, _DESCRIPTION, {f"{{{RDF}}}about": ""})
        return ElementTree.SubElement(description, name), None

    def _set_text(self, namespace: str, local: str, value: str) -> None:
        self._values(namespace, local, "text")  # refuses shapes this writer does not handle
        element, _old = self._element(namespace, local)
        element.text = value

    def _listed(self, namespace: str, local: str, kind: str, container_name: str):
        """The property and its container; a single plain value becomes the first item."""
        self._values(namespace, local, kind)  # refuses shapes this writer does not handle
        element, old = self._element(namespace, local)
        container = _container(element)
        if container is None:
            container = ElementTree.SubElement(element, f"{{{RDF}}}{container_name}")
            if old is not None:
                item = ElementTree.SubElement(container, _LI)
                item.text = old
                if kind == "alt":
                    item.set(_LANG, "x-default")
        return element, container

    def _change_list(self, namespace: str, local: str, container_name: str, removed: list, added: list) -> None:
        """Like the desktop tool: each removed item gives its place to the next new value."""
        element, container = self._listed(namespace, local, "list", container_name)
        waiting = list(added)

        def new_item():
            item = ElementTree.Element(_LI)
            item.text = waiting.pop(0)
            return item

        items = []
        for item in list(container):
            container.remove(item)
            if (item.text or "") not in removed:
                items.append(item)
            elif waiting:
                items.append(new_item())
        while waiting:
            items.append(new_item())
        container.extend(items)
        if len(container) == 0:
            self._hit(namespace, local)[0].remove(element)

    def _set_default_text(self, value: str) -> None:
        _element, container = self._listed(DC, "description", "alt", "Alt")
        for item in container:
            if item.get(_LANG, "x-default") == "x-default":
                item.text = value
                return
        item = ElementTree.Element(_LI, {_LANG: "x-default"})
        item.text = value
        container.insert(0, item)

    def packet(self) -> bytes:
        body = _serialized(self._root, self._prefixes)
        return ("<?xpacket begin='﻿' id='W5M0MpCehiHzreSzNTczkc9d'?>\n" + body
                + "\n<?xpacket end='w'?>").encode("utf-8")


def _decoded(packet: bytes) -> str:
    for mark, encoding in ((b"\xef\xbb\xbf", "utf-8"), (b"\xff\xfe\x00\x00", "utf-32-le"),
                           (b"\x00\x00\xfe\xff", "utf-32-be"), (b"\xff\xfe", "utf-16-le"), (b"\xfe\xff", "utf-16-be")):
        if packet.startswith(mark):
            return packet[len(mark):].decode(encoding)
    return packet.decode("utf-8")


def _drop_layout_space(element) -> None:
    """Indentation between elements is layout, not content."""
    if len(element):
        if element.text is not None and not element.text.strip():
            element.text = None
        for child in element:
            if child.tail is not None and not child.tail.strip():
                child.tail = None
            _drop_layout_space(child)


def _container(element):
    """The Bag/Seq/Alt inside a property, or None for a single plain value."""
    if len(element) == 0:
        return None
    if len(element) != 1 or element[0].tag not in _CONTAINERS or element.attrib or element.text is not None \
            or element[0].attrib or element[0].text is not None or element[0].tail is not None:
        raise _Refused("a property shape this writer does not handle")
    return element[0]


def _items(container) -> list:
    if any(item.tag != _LI or item.tail is not None for item in container):
        raise _Refused("a list shape this writer does not handle")
    return list(container)


def _plain(element, allowed) -> str:
    if len(element) or any(key not in allowed for key in element.attrib):
        raise _Refused("a value shape this writer does not handle")
    return element.text or ""


def _uris(element, deep: bool) -> list:
    found = []
    for item in (element.iter() if deep else (element,)):
        for name in (item.tag, *item.attrib):
            if isinstance(name, str) and name.startswith("{"):
                uri = name[1:name.index("}")]
                if uri != XML and uri not in found:
                    found.append(uri)
    return found


def _serialized(root, document_prefixes: dict) -> str:
    names = {XML: "xml", META: "x", RDF: "rdf"}
    taken = set(names.values())
    for uri in _uris(root, True):
        if uri in names:
            continue
        for candidate in (document_prefixes.get(uri, ""), {DC: "dc", XMP: "xmp"}.get(uri, "")):
            if candidate and _PREFIX.match(candidate) and candidate not in taken \
                    and not candidate.lower().startswith("xml"):
                break
        else:
            number = 1
            while f"ns{number}" in taken:
                number += 1
            candidate = f"ns{number}"
        names[uri] = candidate
        taken.add(candidate)
    structural = {f"{{{META}}}xmpmeta", f"{{{META}}}xapmeta", f"{{{RDF}}}RDF"}
    parts = []

    def qualified(name: str) -> str:
        if not isinstance(name, str):
            raise _Refused("a comment or instruction inside a record")
        if not name.startswith("{"):
            return name
        uri, local = name[1:].split("}", 1)
        return f"{names[uri]}:{local}"

    def emit(element, declared: frozenset, depth: int, pretty: bool) -> None:
        needed = [uri for uri in _uris(element, element.tag not in structural) if uri not in declared]
        indent = "\n" + " " * depth if pretty else ""
        parts.append(f"{indent}<{qualified(element.tag)}")
        for uri in needed:
            parts.append(f" xmlns:{names[uri]}='{_escaped(uri, True)}'")
        for key, value in element.attrib.items():
            parts.append(f" {qualified(key)}='{_escaped(value, True)}'")
        if len(element) == 0 and not element.text:
            parts.append("/>")
        else:
            parts.append(">")
            inner = len(element) > 0 and element.text is None and all(child.tail is None for child in element)
            if element.text:
                parts.append(_escaped(element.text, False))
            for child in element:
                emit(child, declared | frozenset(needed), depth + 1, inner)
                if child.tail:
                    parts.append(_escaped(child.tail, False))
            if inner:
                parts.append("\n" + " " * depth)
            parts.append(f"</{qualified(element.tag)}>")

    emit(root, frozenset(), 0, False)
    return "".join(parts)


def _escaped(value: str, attribute: bool) -> str:
    if _FORBIDDEN.search(value):
        raise _Refused("a character a record cannot hold")
    value = value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\r", "&#xD;")
    if attribute:
        value = value.replace("'", "&apos;").replace("\n", "&#xA;").replace("\t", "&#x9;")
    return value


# ------------------------------------------------------------- file formats

class _Layout:
    """Where a file keeps its record, and how to put a new one there."""

    def __init__(self, packet, pieces):
        self.packet = packet
        self.pieces = pieces  # new packet -> list of bytes and (start, end) ranges of the file


def _layout(view) -> _Layout:
    try:
        head = bytes(view[:12])
        if head[:2] == b"\xff\xd8":
            return _jpeg(view)
        if head[:8] == b"\x89PNG\r\n\x1a\n":
            return _png(view)
        if head[:4] == b"RIFF" and head[8:12] == b"WEBP":
            return _webp(view)
        if head[:6] in {b"GIF87a", b"GIF89a"}:
            return _gif(view)
        if head[4:8] == b"ftyp":
            return _mp4(view)
    except (IndexError, struct.error) as error:
        raise _Refused("cut off or damaged") from error
    raise _Refused("not a supported file")


def _at(view, offset: int) -> int:
    if offset >= len(view):
        raise _Refused("cut off")
    return view[offset]


def _span(view, start: int, end: int) -> bytes:
    if start < 0 or end > len(view) or end < start:
        raise _Refused("cut off")
    return bytes(view[start:end])


def _record(view, start: int, end: int) -> bytes:
    """An existing record's bytes; its size is checked before anything is read."""
    if end - start > _PACKET_LIMIT:
        raise _Refused("record too large")
    return _span(view, start, end)


def _one(found: list):
    if len(found) > 1:
        raise _Refused("more than one record")
    return found[0] if found else None


_JPEG_XMP = b"http://ns.adobe.com/xap/1.0/\0"
_JPEG_EXTENDED = b"http://ns.adobe.com/xmp/extension/\0"


def _jpeg(view) -> _Layout:
    offset, insert_at, found = 2, 2, []
    while True:
        if _at(view, offset) != 0xFF:
            raise _Refused("damaged")
        marker = _at(view, offset + 1)
        if marker == 0xFF:
            offset += 1
            continue
        if marker == 0xDA:
            break
        if marker in {0x00, 0x01, 0xD8, 0xD9} or 0xD0 <= marker <= 0xD7:
            raise _Refused("no picture data")
        size = struct.unpack(">H", _span(view, offset + 2, offset + 4))[0]
        if size < 2:
            raise _Refused("damaged")
        end = offset + 2 + size
        start = _span(view, offset + 4, min(end, offset + 4 + len(_JPEG_EXTENDED)))
        if end > len(view):
            raise _Refused("cut off")
        if marker == 0xE1 and start.startswith(_JPEG_XMP):
            found.append((offset, end, _record(view, offset + 4 + len(_JPEG_XMP), end)))
        elif marker == 0xE1 and start.startswith(_JPEG_EXTENDED):
            raise _Refused("a record in several parts")
        elif marker == 0xE0 or (marker == 0xE1 and start.startswith(b"Exif\0\0")):
            insert_at = end
        offset = end
    existing = _one(found)

    def pieces(packet: bytes) -> list:
        body = _JPEG_XMP + packet
        if len(body) + 2 > 0xFFFF:
            raise _Refused("too long for one part")
        segment = b"\xff\xe1" + struct.pack(">H", len(body) + 2) + body
        if existing:
            return [(0, existing[0]), segment, (existing[1], len(view))]
        return [(0, insert_at), segment, (insert_at, len(view))]

    return _Layout(existing[2] if existing else None, pieces)


_PNG_XMP = b"XML:com.adobe.xmp\0"


def _png(view) -> _Layout:
    offset, insert_at, found, ended = 8, None, [], False
    while offset < len(view) and not ended:
        size, kind = struct.unpack(">I4s", _span(view, offset, offset + 8))
        end = offset + 12 + size
        if end > len(view):
            raise _Refused("cut off")
        if insert_at is None:
            if kind != b"IHDR":
                raise _Refused("damaged")
            insert_at = end
        elif kind == b"iTXt" and _span(view, offset + 8, min(end - 4, offset + 8 + len(_PNG_XMP))) == _PNG_XMP:
            data = _record(view, offset + 8 + len(_PNG_XMP), end - 4)
            if data[:2] != b"\0\0":
                raise _Refused("a compressed record")
            language_end = data.index(b"\0", 2)
            found.append((offset, end, data[data.index(b"\0", language_end + 1) + 1:]))
        ended = kind == b"IEND"
        offset = end
    if not ended:
        raise _Refused("cut off")
    existing = _one(found)

    def pieces(packet: bytes) -> list:
        data = b"iTXt" + _PNG_XMP + b"\0\0\0\0" + packet
        chunk = struct.pack(">I", len(data) - 4) + data + struct.pack(">I", zlib.crc32(data))
        if existing:
            return [(0, existing[0]), chunk, (existing[1], len(view))]
        return [(0, insert_at), chunk, (insert_at, len(view))]

    return _Layout(existing[2] if existing else None, pieces)


def _webp(view) -> _Layout:
    riff = struct.unpack("<I", _span(view, 4, 8))[0]
    end = 8 + riff
    if end > len(view) or riff % 2 or riff < 12:
        raise _Refused("cut off")
    offset, chunks, found = 12, [], []
    while offset < end:
        kind, size = struct.unpack("<4sI", _span(view, offset, offset + 8))
        after = offset + 8 + size + size % 2
        if after > end:
            raise _Refused("damaged")
        chunks.append((kind, offset, size))
        if kind == b"XMP ":
            found.append((offset, after, _record(view, offset + 8, offset + 8 + size)))
        offset = after
    if not chunks:
        raise _Refused("no picture data")
    existing = _one(found)
    kind, first, size = chunks[0]
    data = _span(view, first + 8, first + 8 + min(size, 16))
    if kind == b"VP8X":
        if size < 10:
            raise _Refused("damaged")
        header = [(12, first + 8), bytes([data[0] | 0x04]), (first + 9, None)]
    else:
        if kind == b"VP8 " and len(data) >= 10 and data[3:6] == b"\x9d\x01\x2a":
            width = struct.unpack("<H", data[6:8])[0] & 0x3FFF
            height = struct.unpack("<H", data[8:10])[0] & 0x3FFF
            flags = 0x04
        elif kind == b"VP8L" and len(data) >= 5 and data[0] == 0x2F:
            bits = struct.unpack("<I", data[1:5])[0]
            width, height = (bits & 0x3FFF) + 1, ((bits >> 14) & 0x3FFF) + 1
            flags = 0x04 | (0x10 if bits >> 28 & 1 else 0)
        else:
            raise _Refused("not a supported picture")
        if not width or not height:
            raise _Refused("damaged")
        extended = (b"VP8X" + struct.pack("<I", 10) + bytes([flags, 0, 0, 0])
                    + struct.pack("<I", width - 1)[:3] + struct.pack("<I", height - 1)[:3])
        header = [extended, (12, None)]

    def pieces(packet: bytes) -> list:
        chunk = b"XMP " + struct.pack("<I", len(packet)) + packet + b"\0" * (len(packet) % 2)
        body, position = [], None
        for piece in header:
            if isinstance(piece, tuple) and piece[1] is None:
                position = piece[0]
            else:
                body.append(piece)
        if existing:
            body += [(position, existing[0]), chunk, (existing[1], end)]
        else:
            body += [(position, end), chunk]
        total = sum(piece[1] - piece[0] if isinstance(piece, tuple) else len(piece) for piece in body) + 4
        if total > 0xFFFFFFFE:
            raise _Refused("too large")
        return [b"RIFF", struct.pack("<I", total), b"WEBP", *body, (end, len(view))]

    return _Layout(existing[2] if existing else None, pieces)


_GIF_XMP = b"\x21\xff\x0bXMP DataXMP"
_GIF_MAGIC = bytes([1, *range(255, -1, -1), 0])


def _gif(view) -> _Layout:
    def after_blocks(position: int) -> int:
        while True:
            size = _at(view, position)
            position += 1 + size
            if size == 0:
                return position

    packed = _at(view, 10)
    offset = 13 + (3 * 2 ** ((packed & 7) + 1) if packed & 0x80 else 0)
    insert_at, found = offset, []
    while True:
        kind = _at(view, offset)
        if kind == 0x3B:
            break
        if kind == 0x21:
            if _span(view, offset, offset + len(_GIF_XMP)) == _GIF_XMP:
                start = offset + len(_GIF_XMP)
                end = after_blocks(start)
                if end - start < len(_GIF_MAGIC) or _span(view, end - len(_GIF_MAGIC), end) != _GIF_MAGIC:
                    raise _Refused("damaged record")
                found.append((offset, end, _record(view, start, end - len(_GIF_MAGIC))))
                offset = end
            else:
                offset = after_blocks(offset + 2)
        elif kind == 0x2C:
            packed = _at(view, offset + 9)
            offset = after_blocks(offset + 10 + (3 * 2 ** ((packed & 7) + 1) if packed & 0x80 else 0) + 1)
        else:
            raise _Refused("damaged")
    existing = _one(found)

    def pieces(packet: bytes) -> list:
        if b"\0" in packet:
            raise _Refused("a record this file cannot hold")
        block = _GIF_XMP + packet + _GIF_MAGIC
        version = b"GIF89a"  # only this version has a place for records
        if existing:
            return [version, (6, existing[0]), block, (existing[1], len(view))]
        return [version, (6, insert_at), block, (insert_at, len(view))]

    return _Layout(existing[2] if existing else None, pieces)


_MP4_XMP = bytes.fromhex("be7acfcb97a942e89c71999491e3afac")


def _mp4(view) -> _Layout:
    offset, found, open_ended, total = 0, [], None, len(view)
    while offset < total:
        size, kind = struct.unpack(">I4s", _span(view, offset, offset + 8))
        header = 8
        if size == 1:
            size, header = struct.unpack(">Q", _span(view, offset + 8, offset + 16))[0], 16
        elif size == 0:
            size, open_ended = total - offset, offset
        if size < header or offset + size > total:
            raise _Refused("cut off")
        if kind == b"uuid" and _span(view, offset + header, min(offset + size, offset + header + 16)) == _MP4_XMP:
            found.append((offset, offset + size, header, _record(view, offset + header + 16, offset + size)))
        offset += size
    existing = _one(found)

    def pieces(packet: bytes) -> list:
        box = struct.pack(">I4s", 24 + len(packet), b"uuid") + _MP4_XMP + packet
        if len(box) > 0xFFFFFFFF:
            raise _Refused("too large")
        if existing and existing[1] == total:
            return [(0, existing[0]), box]
        body = [(0, total)]
        if open_ended is not None:
            # A part that "runs to the end of the file" would swallow the record.
            if total - open_ended > 0xFFFFFFFF:
                raise _Refused("too large")
            body = [(0, open_ended), struct.pack(">I", total - open_ended), (open_ended + 4, total)]
        if existing:
            # Parts after the old record are found by their position: keep its
            # room as free space instead of moving them.
            start, end, header, _packet = existing
            size = end - start
            blank = (struct.pack(">I4s", size, b"free") if header == 8
                     else struct.pack(">I4sQ", 1, b"free", size))
            hole = blank + b"\0" * (size - len(blank))
            body = _replaced(body, start, end, hole)
        return [*body, box]

    return _Layout(existing[3] if existing else None, pieces)


def _replaced(pieces: list, start: int, end: int, content: bytes) -> list:
    """Swap the file range ``start:end`` inside ``pieces`` for ``content``."""
    result = []
    for piece in pieces:
        if isinstance(piece, tuple) and piece[0] <= start and end <= piece[1]:
            result += [(piece[0], start), content, (end, piece[1])]
        else:
            result.append(piece)
    return result
