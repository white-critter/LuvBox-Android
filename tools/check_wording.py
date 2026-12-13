"""Keeps words only a developer knows out of what people read.

Checked: the guide (README.md) and every Korean text in the app's own source
(everything the phone shows is Korean). The rules are the desktop program's.

    python tools/check_wording.py
"""
import re
import sys
from pathlib import Path

_USER_DOC_FILES = ("README.md",)

_FORBIDDEN_INTERNAL_PATTERNS = (
    re.compile(
        r"(?<![A-Za-z0-9_])(?:PySide6|PyInstaller|SQLite|sqlite3|ONNX|onnxruntime|SigLIP|"
        r"gallery-dl|gallery_dl|ExifTool|FFmpeg|Pillow|DPAPI|Win32|QML|"
        r"Qt Quick|WebCrypto|DevTools|LOCALAPPDATA|_internal|PRAGMA|"
        r"Traceback|WinError|PermissionError|OperationalError|ReferenceError|"
        r"Binding loop|AES-GCM|HMAC-SHA-256|SHA-256|SHA256)(?![A-Za-z0-9_])",
        re.IGNORECASE,
    ),
    re.compile(r"%LOCALAPPDATA%", re.IGNORECASE),
    re.compile(r"AppData\\+Local\\+LuvBox", re.IGNORECASE),
    re.compile(r"[A-Za-z]:\\Users\\"),
    re.compile(
        r"(?:settings\.json|history\.sqlite3|unsaved\.sqlite3|profile\.sqlite3|"
        r"last-scheduled\.json|\.luvbox|catalog_meta|image_hashes|missing_choices)",
        re.IGNORECASE,
    ),
    re.compile(r"(?:changelog-detail|development|security-review|verification)\.md", re.IGNORECASE),
    re.compile(r"(?<![0-9.])127\.0\.0\.1(?![0-9.])"),
    # What the phone app is built with.
    re.compile(r"(?<![A-Za-z0-9_])(?:Chaquopy|Kotlin|Gradle|Jetpack|logcat|adb)(?![A-Za-z0-9_])", re.IGNORECASE),
)

_HANGUL_RE = re.compile(r"[\uac00-\ud7a3]")
# Kotlin, in the order the pieces are tried: a raw string, a string, a single
# character (so that '"' opens nothing), a line comment, a block comment.
_KOTLIN_TOKEN_RE = re.compile(
    r'"""(?P<raw>.*?)"""|"(?P<text>(?:[^"\\\n]|\\.)*)"|\'(?:\\.|[^\'\\\n])+\'|//[^\n]*|/\*.*?\*/',
    re.DOTALL,
)
_JOINED_BY_PLUS_RE = re.compile(r"\s*\+\s*")


def _kotlin_literals(text: str) -> list[str]:
    """String literals, with pieces joined by ``+`` taken as the one text they make."""
    literals: list[str] = []
    gap_start = None   # where the text after the previous string begins
    gap = ""           # that text so far, comments left out
    position = 0
    for match in _KOTLIN_TOKEN_RE.finditer(text):
        gap += text[position:match.start()]
        position = match.end()
        value = match.group("raw") if match.group("raw") is not None else match.group("text")
        if value is None:
            if not match.group(0).startswith("/"):
                gap += "'"   # a character literal ends a run of joined strings
            continue
        if gap_start is not None and _JOINED_BY_PLUS_RE.fullmatch(gap):
            literals[-1] += value
        else:
            literals.append(value)
        gap_start, gap = position, ""
    return literals


def _python_literals(text: str, name: str) -> list[str]:
    """String constants, with f-strings and ``+`` chains taken as the one text they make."""
    import ast

    def whole(node):
        if isinstance(node, ast.Constant):
            return node.value if isinstance(node.value, str) else None
        if isinstance(node, ast.JoinedStr):
            return "".join(whole(part) if isinstance(part, ast.Constant) else "{}" for part in node.values)
        if isinstance(node, ast.BinOp) and isinstance(node.op, ast.Add):
            left, right = whole(node.left), whole(node.right)
            if left is None and right is None:
                return None
            return (left if left is not None else "{}") + (right if right is not None else "{}")
        return None

    return [found for node in ast.walk(ast.parse(text, filename=name)) if (found := whole(node)) is not None]


def _android_user_strings(path: Path) -> str:
    """The text a person can meet in one of the phone app's source files.

    Everything the phone shows is Korean, so a text with Korean in it is
    taken as shown; names of files, keys and log lines have none.
    """
    text = path.read_text(encoding="utf-8")
    literals = _python_literals(text, str(path)) if path.suffix == ".py" else _kotlin_literals(text)
    return "\n".join(literal for literal in literals if _HANGUL_RE.search(literal))


def _find_forbidden_terms(text: str) -> list[str]:
    found = []
    for pattern in _FORBIDDEN_INTERNAL_PATTERNS:
        for match in pattern.finditer(text):
            token = match.group(0)
            if token not in found:
                found.append(token)
    return found


def require_user_facing_wording(root: Path) -> None:
    """Refuse internal, system and developer words where people read."""
    root = Path(root)
    violations = []

    def scan(label: str, content: str) -> None:
        hits = _find_forbidden_terms(content)
        if hits:
            violations.append(f"{label}: {', '.join(hits)}")

    for rel in _USER_DOC_FILES:
        path = root / rel
        if path.is_file():
            scan(rel, path.read_text(encoding="utf-8"))
    main = root / "android" / "app" / "src" / "main"
    for folder, pattern in ((main / "kotlin", "*.kt"), (main / "python" / "luvbox_android", "*.py")):
        if folder.is_dir():
            for path in sorted(folder.rglob(pattern)):
                scan(path.relative_to(root).as_posix(), _android_user_strings(path))
    if violations:
        raise ValueError("Words people should not meet:\n" + "\n".join(violations))


if __name__ == "__main__":
    try:
        require_user_facing_wording(Path(__file__).resolve().parents[1])
    except ValueError as error:
        sys.exit(str(error))
