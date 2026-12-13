# GIF converter for the Android app

The Android app converts X's animated GIF posts with the same converter as the
desktop app: FFmpeg **7.1**, **LGPL-2.1-or-later**, built from the same
unmodified source archive (`tools/ffmpeg/ffmpeg-7.1.tar.xz`) with the same
enabled parts (`tools/ffmpeg/configure-flags.json`). Only the flags that name
the target differ; `build.py` derives them, and `manifest.json` records the
exact configuration, the toolchain and the SHA-256 of each result.

The app runs it as a separate program. Android only lets an app run a program
from the folder its native libraries are unpacked to, so the executable is
packaged as `app/src/main/jniLibs/<abi>/libluvboxffmpeg.so` (arm64-v8a for
phones, x86_64 for emulators). It needs only the system's `libc` and `libm`.

For the same input the Android build and the desktop build write the same GIF
bytes; the app's debug-only device check has a "gif comparison" step for that.

## Check

```
python android/ffmpeg/build.py --check
```

## Rebuild

1. Android NDK r27c for Windows from Google
   (`https://dl.google.com/android/repository/android-ndk-r27c-windows.zip`,
   SHA-1 `ac5f7762764b1f15341094e148ad4f847d050c38` in Google's SDK repository
   list), unpacked anywhere.
2. The w64devkit toolchain described in `tools/ffmpeg/README.md` (its shell,
   make and host compiler drive the build; none of it enters the app).
3. Run:

```
python android/ffmpeg/build.py --ndk <NDK folder> --host-tools .test-output/ffmpeg-build-tools/w64devkit
```

Work files and logs stay in `.test-output/ffmpeg-android/`. Another NDK
release may produce different bytes.

The notice the app shows under "오픈소스 라이선스" is `android/licenses/NOTICE.txt`
followed by `tools/ffmpeg/LICENSE.LGPLv2.1.txt`.
