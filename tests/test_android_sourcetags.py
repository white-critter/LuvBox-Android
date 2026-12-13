"""The phone's source writer, checked against the desktop's bundled tool.

The same file is given its source once by the desktop tool and once by the
phone's writer; the desktop tool must then read the same thing from both.
"""

from tests import app_data_isolation  # noqa: F401  (must precede luvbox imports)

import json
import shutil
import struct
import subprocess
import sys
import tempfile
import time
import unittest
import unittest.mock
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "android" / "app" / "src" / "main" / "python"))

from luvbox import host, media, metadata  # noqa: E402
from luvbox_android import sourcetags  # noqa: E402
from tests.fixtures import JPEG, PNG, WEBP, atoms, image_payload  # noqa: E402

SUFFIXES = (".jpg", ".png", ".webp", ".gif", ".mp4")
# What the phone writes is compared with what the desktop program's own tools
# read and write. Those tools live in the desktop project, beside this one.
DESKTOP_TOOLS = Path(__file__).resolve().parents[2] / "LuvBox" / "tools"
_borrowed = []


def setUpModule():
    converter = DESKTOP_TOOLS / "ffmpeg" / "runtime" / "ffmpeg.exe"
    tagger = DESKTOP_TOOLS / "exiftool" / "runtime" / "exiftool.exe"
    if not (converter.is_file() and tagger.is_file()):
        raise unittest.SkipTest("the desktop project and its tools are not beside this one")
    for target, value in ((media, ("ffmpeg_path", lambda: converter)), (metadata, ("exiftool_path", lambda: tagger))):
        borrowed = unittest.mock.patch.object(target, *value)
        borrowed.start()
        _borrowed.append(borrowed)


def tearDownModule():
    while _borrowed:
        _borrowed.pop().stop()


TEXT = "본문 text <a&b> \"quoted\" #tag\n둘째 줄 😀"
_FIXTURES = None


def fixtures() -> dict:
    """One small file per supported format; the GIF and MP4 are made once."""
    global _FIXTURES
    if _FIXTURES is None:
        with tempfile.TemporaryDirectory() as folder:
            video = Path(folder) / "clip.mp4"
            command = [str(media.ffmpeg_path()), "-nostdin", "-v", "error", "-y", "-f", "lavfi", "-i",
                       "testsrc2=size=64x48:rate=8", "-t", "0.5", "-an", "-c:v", "mpeg4", str(video)]
            subprocess.run(command, check=True, timeout=30,
                           creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
            data = video.read_bytes()
            animated = Path(media.convert_mp4_to_gif(video)).read_bytes()
        _FIXTURES = {".jpg": JPEG, ".png": PNG, ".webp": WEBP, ".gif": animated, ".mp4": data}
    return _FIXTURES


def desktop_run(arguments):
    return metadata._run(arguments, time.monotonic() + 30)


def desktop_tags(path) -> dict:
    """The six fields the engine reads, read by the desktop tool."""
    tags = metadata._read_tags(Path(path), time.monotonic() + 30)
    tags.pop("SourceFile", None)
    return tags


def desktop_dump(path) -> dict:
    """Everything the desktop tool finds in the file's XMP, and its complaints."""
    result = desktop_run(["-j", "-G1", "-a", "-XMP:all", "-ExifTool:Warning", "-ExifTool:Error", str(path)])
    row = json.loads(result.stdout)[0]
    for name in ("SourceFile", "XMP-x:XMPToolkit"):
        row.pop(name, None)
    return row


def payload(data: bytes, suffix: str):
    """The media itself, without any metadata."""
    if suffix == ".mp4":
        return [content for kind, content in atoms(data) if kind in {b"mdat", b"moov"}]
    if suffix == ".gif":
        return _gif_without_xmp(data)
    return image_payload(data, suffix)


def _gif_without_xmp(data: bytes) -> bytes:
    start = data.find(b"\x21\xff\x0bXMP DataXMP")
    if start < 0:
        return data
    end = data.index(bytes([1, *range(255, -1, -1), 0]), start) + 258
    return data[:start] + data[end:]


class Case(unittest.TestCase):
    def setUp(self):
        self.folder = tempfile.TemporaryDirectory()
        self.addCleanup(self.folder.cleanup)
        self.root = Path(self.folder.name)
        self.addCleanup(host.reset)

    def pair(self, suffix, data=None):
        """The same media twice: one for the desktop tool, one for the phone."""
        desktop, phone = self.root / f"desktop{suffix}", self.root / f"phone 한글{suffix}"
        for path in (desktop, phone):
            path.write_bytes(fixtures()[suffix] if data is None else data)
        return desktop, phone

    def on_phone(self, action):
        host.register(source_tool=sourcetags.run)
        try:
            return action()
        finally:
            host.reset()

    def embed_both(self, desktop, phone, *arguments, **options):
        first = metadata.embed_source(desktop, *arguments, **options)
        second = self.on_phone(lambda: metadata.embed_source(phone, *arguments, **options))
        return first, second

    def assert_same_reading(self, desktop, phone):
        self.assertEqual(desktop_tags(phone), desktop_tags(desktop))
        dump = desktop_dump(phone)
        self.assertEqual(dump, desktop_dump(desktop))
        self.assertFalse([name for name in dump if "Warning" in name or "Error" in name], dump)

    def assert_no_work_files(self):
        self.assertEqual([path.name for path in self.root.iterdir() if path.name.startswith(".")], [])


class SameAsDesktopTest(Case):
    def test_a_new_file_gets_the_source_the_desktop_tool_would_write(self):
        for suffix in SUFFIXES:
            with self.subTest(suffix):
                desktop, phone = self.pair(suffix)
                original = phone.read_bytes()

                first, second = self.embed_both(desktop, phone, "100", "Example_Author", "1234567890", text=TEXT)

                self.assertEqual(first["status"], "embedded")
                self.assertEqual(second, first)
                self.assert_same_reading(desktop, phone)
                self.assertEqual(desktop_tags(phone)["XMP-dc:Source"], "https://x.com/i/web/status/100")
                self.assertEqual(payload(phone.read_bytes(), suffix), payload(original, suffix))
                self.assert_no_work_files()

    def test_the_desktop_reads_the_phones_source_and_author(self):
        for suffix in SUFFIXES:
            with self.subTest(suffix):
                _desktop, phone = self.pair(suffix)
                self.on_phone(lambda: metadata.embed_source(phone, "100", "Example_Author", "1234567890"))

                self.assertEqual(metadata.read_source(phone), "https://x.com/i/web/status/100")
                self.assertEqual(metadata.read_author(phone), {
                    "author": "Example_Author", "author_id": "1234567890",
                    "profile_url": "https://x.com/Example_Author"})

    def test_without_post_text_or_author_only_the_source_is_written(self):
        for suffix in SUFFIXES:
            with self.subTest(suffix):
                desktop, phone = self.pair(suffix)

                first, second = self.embed_both(desktop, phone, "100")

                self.assertEqual(second, first)
                self.assert_same_reading(desktop, phone)

    def test_an_empty_post_text_is_recorded_like_the_desktop_does(self):
        for suffix in SUFFIXES:
            with self.subTest(suffix):
                desktop, phone = self.pair(suffix)

                first, second = self.embed_both(desktop, phone, "100", "Example_Author", "", text="")

                self.assertEqual(second, first)
                self.assert_same_reading(desktop, phone)

    def test_a_changed_author_and_text_replace_the_old_ones(self):
        for suffix in SUFFIXES:
            with self.subTest(suffix):
                desktop, phone = self.pair(suffix)
                self.embed_both(desktop, phone, "100", "Old_Name", "1234567890", text="old text")

                first, second = self.embed_both(desktop, phone, "100", "New_Name", "1234567890", text="new text")

                self.assertEqual(first["status"], "embedded")
                self.assertEqual(second, first)
                self.assert_same_reading(desktop, phone)
                self.assertNotIn("@Old_Name", json.dumps(desktop_tags(phone)))

    def test_a_wholly_different_author_replaces_every_old_entry_in_the_same_places(self):
        for suffix in SUFFIXES:
            with self.subTest(suffix):
                desktop, phone = self.pair(suffix)
                for path in (desktop, phone):
                    desktop_run(["-overwrite_original", "-XMP-dc:Relation=first", "-XMP-xmp:Identifier=first",
                                 "-XMP-dc:Creator=first", str(path)])
                self.embed_both(desktop, phone, "100", "Old_Name", "1234567890", text="old text")
                for path in (desktop, phone):
                    desktop_run(["-overwrite_original", "-XMP-dc:Relation+=last", "-XMP-xmp:Identifier+=last",
                                 "-XMP-dc:Creator+=last", str(path)])

                first, second = self.embed_both(desktop, phone, "100", "New_Name", "99", text="new text")

                self.assertEqual(first["status"], "embedded")
                self.assertEqual(second, first)
                self.assert_same_reading(desktop, phone)

    def test_each_writer_can_update_what_the_other_wrote(self):
        for suffix in SUFFIXES:
            with self.subTest(suffix):
                desktop, phone = self.pair(suffix)
                metadata.embed_source(phone, "100", "Old_Name", "1234567890", text="old text")
                self.on_phone(lambda: metadata.embed_source(desktop, "100", "Old_Name", "1234567890", text="old text"))

                first, second = self.embed_both(desktop, phone, "100", "New_Name", "1234567890", text="new text")

                self.assertEqual(first["status"], "embedded")
                self.assertEqual(second, first)
                self.assert_same_reading(desktop, phone)

    def test_what_another_program_recorded_is_kept(self):
        for suffix in SUFFIXES:
            with self.subTest(suffix):
                desktop, phone = self.pair(suffix)
                for path in (desktop, phone):
                    result = desktop_run(["-overwrite_original", "-XMP-dc:Title=제목 <1>", "-XMP-dc:Creator=Photographer",
                                          "-XMP-dc:Description=their words", "-XMP-photoshop:Credit=Someone",
                                          "-XMP-xmp:Identifier=their-id", "-XMP-dc:Description-fr=mots", str(path)])
                    self.assertEqual(result.returncode, 0)

                first, second = self.embed_both(desktop, phone, "100", "Example_Author", "1234567890", text=TEXT)

                self.assertEqual(first["status"], "embedded")
                self.assertEqual(second, first)
                self.assert_same_reading(desktop, phone)
                dump = desktop_dump(phone)
                self.assertEqual(dump["XMP-dc:Title"], "제목 <1>")
                self.assertEqual(dump["XMP-dc:Description"], "their words")
                self.assertEqual(dump["XMP-photoshop:Credit"], "Someone")


class PhoneReaderTest(Case):
    def test_the_phone_reads_what_the_desktop_tool_wrote(self):
        for suffix in SUFFIXES:
            with self.subTest(suffix):
                desktop, _phone = self.pair(suffix)
                desktop_run(["-overwrite_original", "-XMP-dc:Creator=Photographer", "-XMP-dc:Title=t", str(desktop)])
                metadata.embed_source(desktop, "100", "Example_Author", "1234567890", text=TEXT)
                expected = {name: metadata._values(value) for name, value in desktop_tags(desktop).items()}

                seen = self.on_phone(lambda: desktop_tags(desktop))

                self.assertEqual({name: metadata._values(value) for name, value in seen.items()}, expected)
                self.assertEqual(self.on_phone(lambda: metadata.read_source(desktop)), "https://x.com/i/web/status/100")

    def test_a_file_without_any_record_reads_as_empty(self):
        for suffix in SUFFIXES:
            with self.subTest(suffix):
                _desktop, phone = self.pair(suffix)

                self.assertEqual(self.on_phone(lambda: desktop_tags(phone)), {})

    def test_the_short_attribute_form_is_read(self):
        packet = ("<x:xmpmeta xmlns:x='adobe:ns:meta/'><rdf:RDF xmlns:rdf='http://www.w3.org/1999/02/22-rdf-syntax-ns#'>"
                  "<rdf:Description rdf:about='' xmlns:dc='http://purl.org/dc/elements/1.1/' "
                  "dc:source='https://x.com/i/web/status/7'/></rdf:RDF></x:xmpmeta>").encode()
        body = b"http://ns.adobe.com/xap/1.0/\0" + packet
        data = JPEG[:2] + b"\xff\xe1" + struct.pack(">H", len(body) + 2) + body + JPEG[2:]
        desktop, phone = self.pair(".jpg", data)
        self.assertEqual(desktop_tags(desktop), {"XMP-dc:Source": "https://x.com/i/web/status/7"})

        self.assertEqual(self.on_phone(lambda: desktop_tags(phone)), {"XMP-dc:Source": "https://x.com/i/web/status/7"})
        first, second = self.embed_both(desktop, phone, "100", "Example_Author", "1234567890")
        self.assertEqual(second, first)
        self.assert_same_reading(desktop, phone)


class SafetyTest(Case):
    def refused(self, suffix, data):
        _desktop, phone = self.pair(suffix, data)

        result = self.on_phone(lambda: metadata.embed_source(phone, "100", "Example_Author", "1234567890", text=TEXT))

        self.assertEqual(result["status"], "failed")
        self.assertEqual(phone.read_bytes(), data)
        self.assert_no_work_files()

    def test_a_file_that_is_not_what_its_name_says_is_left_untouched(self):
        for suffix in SUFFIXES:
            with self.subTest(suffix):
                self.refused(suffix, b"this is not media at all" * 4)

    def test_a_cut_off_file_is_left_untouched(self):
        for suffix in SUFFIXES:
            with self.subTest(suffix):
                data = fixtures()[suffix]
                self.refused(suffix, data[:len(data) // 2])

    def test_a_record_with_a_document_type_is_refused(self):
        packet = (b"<!DOCTYPE x [<!ENTITY a 'aaaa'>]><x:xmpmeta xmlns:x='adobe:ns:meta/'>"
                  b"<rdf:RDF xmlns:rdf='http://www.w3.org/1999/02/22-rdf-syntax-ns#'/></x:xmpmeta>")
        body = b"http://ns.adobe.com/xap/1.0/\0" + packet
        self.refused(".jpg", JPEG[:2] + b"\xff\xe1" + struct.pack(">H", len(body) + 2) + body + JPEG[2:])

    def jpeg_with(self, packet: bytes) -> bytes:
        body = b"http://ns.adobe.com/xap/1.0/\0" + packet
        return JPEG[:2] + b"\xff\xe1" + struct.pack(">H", len(body) + 2) + body + JPEG[2:]

    def test_a_document_type_hidden_in_another_encoding_is_refused(self):
        text = ("<!DOCTYPE x [<!ENTITY a 'aaaa'>]><x:xmpmeta xmlns:x='adobe:ns:meta/'>"
                "<rdf:RDF xmlns:rdf='http://www.w3.org/1999/02/22-rdf-syntax-ns#'/></x:xmpmeta>")
        for encoding in ("utf-16-le", "utf-16-be", "utf-32-le"):
            with self.subTest(encoding):
                self.refused(".jpg", self.jpeg_with(text.encode(encoding)))

    def test_a_record_declared_in_another_encoding_is_refused_not_garbled(self):
        packet = ("<?xml version='1.0' encoding='ISO-8859-1'?><x:xmpmeta xmlns:x='adobe:ns:meta/'>"
                  "<rdf:RDF xmlns:rdf='http://www.w3.org/1999/02/22-rdf-syntax-ns#'>"
                  "<rdf:Description rdf:about='' xmlns:photoshop='http://ns.adobe.com/photoshop/1.0/'>"
                  "<photoshop:Credit>제목 é</photoshop:Credit></rdf:Description></rdf:RDF></x:xmpmeta>").encode("utf-8")
        self.refused(".jpg", self.jpeg_with(packet))

    def test_an_oversized_record_is_refused_before_it_is_read_into_memory(self):
        for suffix in (".png", ".webp", ".gif", ".mp4"):
            with self.subTest(suffix):
                _desktop, phone = self.pair(suffix)
                result = self.on_phone(lambda: metadata.embed_source(phone, "100", text="가" * 3000))
                self.assertEqual(result["status"], "embedded")
                taken = []
                real = sourcetags._span

                def spy(view, start, end):
                    taken.append(end - start)
                    return real(view, start, end)

                with unittest.mock.patch.object(sourcetags, "_PACKET_LIMIT", 256), \
                        unittest.mock.patch.object(sourcetags, "_span", spy):
                    outcome = sourcetags.run(["-j", str(phone)], time.monotonic() + 5)

                self.assertEqual(outcome.returncode, 1)
                self.assertLess(max(taken), 1024)

    def test_post_text_too_long_for_a_photo_record_is_refused(self):
        _desktop, phone = self.pair(".jpg")
        original = phone.read_bytes()

        result = self.on_phone(lambda: metadata.embed_source(phone, "100", text="가" * 30000))

        self.assertEqual(result["status"], "failed")
        self.assertEqual(phone.read_bytes(), original)
        self.assert_no_work_files()

    def test_a_video_whose_last_part_runs_to_the_end_of_the_file_is_still_readable(self):
        data = fixtures()[".mp4"]
        parts = atoms(data)
        self.assertEqual(parts[-1][0], b"moov")
        tail = len(parts[-1][1]) + 8
        open_ended = data[:-tail] + struct.pack(">I", 0) + data[-tail + 4:]
        desktop, phone = self.pair(".mp4", open_ended)

        first, second = self.embed_both(desktop, phone, "100", "Example_Author", "1234567890")

        self.assertEqual(first["status"], "embedded")
        self.assertEqual(second, first)
        self.assert_same_reading(desktop, phone)

    def test_an_unknown_command_is_an_error_not_a_guess(self):
        _desktop, phone = self.pair(".jpg")
        original = phone.read_bytes()

        result = sourcetags.run(["-overwrite_original_in_place", "-P", "-XMP-dc:Title=x", str(phone)],
                                time.monotonic() + 5)

        self.assertNotEqual(result.returncode, 0)
        self.assertEqual(phone.read_bytes(), original)

    def test_a_large_video_is_not_rewritten_to_add_its_source(self):
        _desktop, phone = self.pair(".mp4")
        original = phone.read_bytes()

        result = self.on_phone(lambda: metadata.embed_source(phone, "100", "Example_Author", "1234567890"))

        self.assertEqual(result["status"], "embedded")
        self.assertGreater(phone.stat().st_size, len(original))
        self.assertEqual(phone.read_bytes()[:len(original)], original)


class LargeFileTest(Case):
    def test_media_is_copied_in_pieces_not_held_in_memory(self):
        data = fixtures()[".gif"]
        _desktop, phone = self.pair(".gif", data)
        shutil.copyfile(phone, self.root / "before.gif")
        with unittest.mock.patch.object(sourcetags, "_COPY_BYTES", 64):
            result = self.on_phone(lambda: metadata.embed_source(phone, "100", "Example_Author", "1234567890"))

        self.assertEqual(result["status"], "embedded")
        self.assertEqual(payload(phone.read_bytes(), ".gif"), payload(data, ".gif"))
        self.assertEqual(desktop_tags(phone)["XMP-dc:Source"], "https://x.com/i/web/status/100")


if __name__ == "__main__":
    unittest.main()
