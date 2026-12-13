"""Build the GIF converter for Android from the same FFmpeg source as desktop.

    python android/ffmpeg/build.py --ndk <NDK folder> --host-tools <w64devkit folder>
                                   [--abi arm64-v8a x86_64] [--jobs 8]
    python android/ffmpeg/build.py --check

The source archive and the list of enabled parts come from tools/ffmpeg (the
desktop converter): same version, same decoders, encoders and filters, no
network, no GPL parts, no external libraries. Only what names the target
differs. The result is one executable per ABI, stored where the app's build
picks it up as a native library (the only place Android lets an app run a
program from):

    android/app/src/main/jniLibs/<abi>/libluvboxffmpeg.so

Needs the Android NDK (the compiler for the phone) and the w64devkit toolchain
the desktop converter is built with (tools/ffmpeg/README.md): its shell and
make drive the build, and its gcc is the "host compiler" FFmpeg's configure
insists on. Nothing of either is put into the app; only the built executables.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import shutil
import subprocess
import sys
import tarfile
from pathlib import Path

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
DESKTOP = ROOT / "tools" / "ffmpeg"
WORK = ROOT / ".test-output" / "ffmpeg-android"
OUTPUT = ROOT / "android" / "app" / "src" / "main" / "jniLibs"
MANIFEST = HERE / "manifest.json"
NAME = "libluvboxffmpeg.so"
API = 26
ABIS = {"arm64-v8a": ("aarch64", "aarch64-linux-android"), "x86_64": ("x86_64", "x86_64-linux-android")}
# Desktop-only flags: the target, its thread library and its static link.
_DESKTOP_ONLY = ("--target-os=", "--arch=", "--cc=", "--disable-pthreads", "--enable-w32threads", "--extra-ldflags=")


def sha256(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as file:
        for block in iter(lambda: file.read(1 << 20), b""):
            digest.update(block)
    return digest.hexdigest()


def configure_flags(abi: str) -> list[str]:
    arch, triple = ABIS[abi]
    shared = [flag for flag in json.loads((DESKTOP / "configure-flags.json").read_text(encoding="utf-8"))
              if not flag.startswith(_DESKTOP_ONLY)]
    target = f"--target={triple}{API}"
    return [
        "--target-os=android", f"--arch={arch}", "--enable-cross-compile",
        "--cc=clang", "--host-cc=gcc", "--ar=llvm-ar", "--nm=llvm-nm", "--ranlib=llvm-ranlib", "--strip=llvm-strip",
        f"--extra-cflags={target}",
        # 16 KB pages: required by newer phones, harmless on the others.
        f"--extra-ldflags={target} -Wl,-z,max-page-size=16384",
        *shared,
    ]


def run(command: list[str], *, cwd: Path, env: dict, log: Path, timeout: int) -> None:
    with log.open("wb") as output:
        result = subprocess.run(command, cwd=cwd, env=env, stdout=output, stderr=subprocess.STDOUT, timeout=timeout)
    if result.returncode:
        tail = log.read_text(encoding="utf-8", errors="replace").splitlines()[-25:]
        raise SystemExit(f"{command[0]} failed ({result.returncode}); see {log}\n" + "\n".join(tail))


def build(ndk: Path, tools: Path, abi: str, jobs: int) -> dict:
    host = ndk / "toolchains" / "llvm" / "prebuilt" / "windows-x86_64" / "bin"
    sh, make = tools / "bin" / "sh.exe", tools / "bin" / "make.exe"
    for tool in (host / "clang.exe", host / "llvm-ar.exe", host / "llvm-readelf.exe"):
        if not tool.is_file():
            raise SystemExit(f"Not an Android NDK for Windows: missing {tool}")
    for tool in (sh, make, tools / "bin" / "gcc.exe"):
        if not tool.is_file():
            raise SystemExit(f"Not a w64devkit folder: missing {tool}")
    archive = DESKTOP / "ffmpeg-7.1.tar.xz"
    expected = json.loads((DESKTOP / "manifest.json").read_text(encoding="utf-8"))["source"]["sha256"]
    if not archive.is_file() or sha256(archive) != expected:
        raise SystemExit("tools/ffmpeg/ffmpeg-7.1.tar.xz is missing or differs; run tools/ffmpeg/build.py --check.")

    work = WORK / abi
    shutil.rmtree(work, ignore_errors=True)
    work.mkdir(parents=True)
    with tarfile.open(archive) as source_archive:
        source_archive.extractall(work, filter="data")
    source = work / "ffmpeg-7.1"

    env = dict(os.environ)
    # The NDK first: "clang", "llvm-ar" must be the phone's; "gcc" exists only in w64devkit.
    env["PATH"] = os.pathsep.join([str(host), str(tools / "bin"), env.get("SystemRoot", r"C:\Windows") + r"\System32"])
    env["LC_ALL"] = "C"
    # busybox sh needs forward slashes; Windows' default TEMP has backslashes.
    scratch = work / "tmp"
    scratch.mkdir()
    env["TMPDIR"] = env["TEMP"] = env["TMP"] = scratch.as_posix()
    flags = configure_flags(abi)
    run([str(sh), "configure", *flags], cwd=source, env=env, log=work / "configure.log", timeout=900)
    run([str(make), f"-j{jobs}", "ffmpeg"], cwd=source, env=env, log=work / "make.log", timeout=1800)

    built = source / "ffmpeg"
    stripped = work / NAME
    subprocess.run([str(host / "llvm-strip.exe"), "-o", str(stripped), str(built)], check=True)
    needed = subprocess.run([str(host / "llvm-readelf.exe"), "-d", str(stripped)], check=True,
                            capture_output=True, text=True).stdout
    libraries = sorted(line.split("[")[1].split("]")[0] for line in needed.splitlines() if "(NEEDED)" in line)
    extra = [name for name in libraries if name not in {"libc.so", "libm.so", "libdl.so"}]
    if extra:
        raise SystemExit(f"{abi}: the converter needs libraries the system may not have: {extra}")
    # Lines of disabled parts start with "!", so compare whole lines.
    settings = (source / "ffbuild" / "config.mak").read_text(encoding="utf-8", errors="replace").splitlines()
    if any(line.strip() in {"CONFIG_GPL=yes", "CONFIG_NONFREE=yes", "CONFIG_VERSION3=yes"} for line in settings):
        raise SystemExit(f"{abi}: GPL, version 3 or nonfree parts were enabled.")
    if "License: LGPL version 2.1 or later" not in (work / "configure.log").read_text(encoding="utf-8", errors="replace"):
        raise SystemExit(f"{abi}: configure did not report the expected license.")
    target = OUTPUT / abi / NAME
    target.parent.mkdir(parents=True, exist_ok=True)
    shutil.copyfile(stripped, target)
    return {"sha256": sha256(target), "size": target.stat().st_size, "needs": libraries, "configure": flags}


def check() -> int:
    if not MANIFEST.is_file():
        print("android/ffmpeg/manifest.json is missing: the converter has not been built.")
        return 1
    manifest = json.loads(MANIFEST.read_text(encoding="utf-8"))
    problems = []
    for abi in sorted(set(ABIS) - set(manifest["runtime"])):
        problems.append(f"The converter for {abi} has not been built.")
    for abi, entry in manifest["runtime"].items():
        path = OUTPUT / abi / NAME
        if not path.is_file() or sha256(path) != entry["sha256"]:
            problems.append(f"{path.relative_to(ROOT)} is missing or differs from the manifest.")
    desktop = json.loads((DESKTOP / "manifest.json").read_text(encoding="utf-8"))
    if manifest["source"] != desktop["source"]:
        problems.append("The Android converter was built from another source than the desktop one.")
    if manifest["build_files"]["configure-flags.json"] != sha256(DESKTOP / "configure-flags.json"):
        problems.append("tools/ffmpeg/configure-flags.json changed since the Android converter was built.")
    for line in problems:
        print(line)
    if not problems:
        print(f"Android converter: FFmpeg {manifest['version']}, {', '.join(manifest['runtime'])} match the manifest.")
    return 1 if problems else 0


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--ndk", type=Path)
    parser.add_argument("--host-tools", type=Path)
    parser.add_argument("--abi", nargs="+", choices=sorted(ABIS), default=sorted(ABIS))
    parser.add_argument("--jobs", type=int, default=os.cpu_count() or 4)
    parser.add_argument("--check", action="store_true")
    arguments = parser.parse_args()
    if arguments.check:
        return check()
    if arguments.ndk is None or arguments.host_tools is None:
        parser.error("--ndk and --host-tools are required to build")
    desktop = json.loads((DESKTOP / "manifest.json").read_text(encoding="utf-8"))
    manifest = json.loads(MANIFEST.read_text(encoding="utf-8")) if MANIFEST.is_file() else {"runtime": {}}
    for abi in arguments.abi:
        print(f"Building {abi} ...", flush=True)
        manifest["runtime"][abi] = build(arguments.ndk.resolve(), arguments.host_tools.resolve(), abi, arguments.jobs)
        print(f"  {manifest['runtime'][abi]['size']:,} bytes, needs {manifest['runtime'][abi]['needs']}")
    properties = dict(line.split(" = ", 1) for line in
                      (arguments.ndk / "source.properties").read_text(encoding="utf-8").splitlines() if " = " in line)
    manifest.update({
        "version": desktop["version"], "license": desktop["license"], "source": desktop["source"],
        "source_modified": False, "api": API,
        "toolchain": {"name": "Android NDK", "release": properties.get("Pkg.ReleaseName", ""),
                      "revision": properties.get("Pkg.Revision", "")},
        "host_tools": desktop["toolchain"],
        "build_files": {"build.py": sha256(Path(__file__)),
                        "configure-flags.json": sha256(DESKTOP / "configure-flags.json")},
    })
    MANIFEST.write_text(json.dumps(manifest, indent=2, sort_keys=True) + "\n", encoding="utf-8")
    return 0


if __name__ == "__main__":
    sys.exit(main())
