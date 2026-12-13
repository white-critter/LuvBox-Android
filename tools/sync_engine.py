"""The save engine here is a copy of the desktop program's.

It is changed in the desktop project (a folder named LuvBox beside this one)
and brought here with this tool, so both programs keep running one engine.

    python tools/sync_engine.py            copy the engine here
    python tools/sync_engine.py --check    say what differs, change nothing
"""
import shutil
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
HERE = ROOT / "luvbox"
DESKTOP = ROOT.parent / "LuvBox" / "luvbox"


def names(folder: Path) -> set[str]:
    # Desktop screens are left out: nothing the phone runs imports them.
    return {path.name for path in folder.glob("*.py") if not path.name.startswith("qt_")}


def same(first: Path, second: Path) -> bool:
    """The same text; Git may give one project other line endings."""
    return first.read_bytes().replace(b"\r\n", b"\n") == second.read_bytes().replace(b"\r\n", b"\n")


def differences(desktop: Path = DESKTOP, here: Path = HERE) -> list[str]:
    theirs, ours = names(desktop), names(here)
    found = [f"{name}: only in the desktop project" for name in sorted(theirs - ours)]
    found += [f"{name}: only here" for name in sorted(ours - theirs)]
    found += [f"{name}: differs" for name in sorted(theirs & ours)
              if not same(desktop / name, here / name)]
    return found


def copy(desktop: Path = DESKTOP, here: Path = HERE) -> list[str]:
    changed = differences(desktop, here)
    for name in names(here) - names(desktop):
        (here / name).unlink()
    for name in names(desktop):
        if not (here / name).is_file() or not same(desktop / name, here / name):
            shutil.copyfile(desktop / name, here / name)
    return changed


if __name__ == "__main__":
    if not DESKTOP.is_dir():
        sys.exit(f"The desktop project is not at {DESKTOP.parent}.")
    if "--check" in sys.argv[1:]:
        found = differences()
        print("\n".join(found) if found else "The engine here is the desktop program's.")
        sys.exit(1 if found else 0)
    changed = copy()
    print("\n".join(changed) if changed else "Nothing to copy.")
