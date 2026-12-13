# Working on LuvBox for Android

The guide for people who use the app is [README.md](README.md). This page is for building it.

## What is where

| Folder | What it holds |
| --- | --- |
| `android/` | The app: screens (Kotlin), the phone side of the engine (`app/src/main/python/luvbox_android`), build and release scripts, license texts |
| `luvbox/` | The save engine: a copy of the desktop program's (see below) |
| `tools/ffmpeg/` | The recipe the GIF converter is built from, shared with the desktop program |
| `tests/` | Tests that run on a PC |

## The engine is a copy

The engine is changed in the desktop project, [white-critter/LuvBox](https://github.com/white-critter/LuvBox),
and brought here unchanged. With that project in a folder named `LuvBox` beside this one:

    .venv\Scripts\python.exe tools\sync_engine.py --check    (what differs)
    .venv\Scripts\python.exe tools\sync_engine.py            (copy it here)

A test and the release script refuse an engine that differs.

## Set up, test, build

Python 3.12, the Android SDK with an NDK, and Android Studio's JDK are needed.

    py -3.12 -m venv .venv
    .venv\Scripts\python.exe -m pip install -r requirements-lock.txt
    .venv\Scripts\python.exe -m unittest discover -s tests
    .\android\build.ps1                       (test build; -Serial <device> also installs and checks it)

Some tests compare what the phone writes with what the desktop program's tools read;
they are skipped when the desktop project is not beside this one.

## Releases

`android\release.ps1` builds `android\release\LuvBox.apk` and signs it with the key kept in
this PC's Windows key store (`android\release_key.ps1`). Every release is signed with the same
key: a phone refuses an update signed with another. The version is `android\version.txt`.
The release is published here as `LuvBox.apk` under a tag like `v1.2.3`; installed apps look
for exactly that.
