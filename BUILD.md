# UltraZoom SR – build notes (v1.8.0)

Pure-Java Android app (no AndroidX, no Gradle, no NDK). Package `app.ultrazoom.sr`, minSdk 29, targetSdk 34.

## Toolchain (rebuilt from allowed sources, no Google Maven needed)
- `android.jar` (API 34): sparse git clone of github.com/Sable/android-platforms (`android-34/android.jar`)
- `dx.jar`: javac build of `dx/src` from github.com/aosp-mirror/platform_dalvik, branch `android10-dev` (no lambdas in app code: Java 7 style)
- `build/mkres.py`: writes binary AndroidManifest.xml + resources.arsc (replaces aapt2)
- `build/sign.py`: zip-align + APK Signature Scheme v2; key in `build/release.key.pem` / `release.cert.pem` (KEEP: needed for in-place updates)
- `build/build.sh <versionCode> <versionName>` -> `dist/UltraZoomSR-v<name>.apk` (paths to android.jar / dx.jar at the top)

## Layout
- `src/app/ultrazoom/sr/core/` – engine, no Android imports, testable on a desktop JVM (`test/`):
  `Session` (frame store), `Align` (pyramidal LK grid + affine), `Stacker` (rank/align/robust kernel merge on YUV or Bayer, sigma-clip, lucky weights, de-warp, van Cittert), `Deconv` (FFT RL / Wiener, PSF estimation), `Hdr` (exposure fusion), `FocusStack` + `Mesh` + `Render3D` (shape from focus, STL/OBJ, software 3D preview), `Enhance` (DCT denoise, background flattening, auto stretch), `Evm` (motion magnification), `Pano` (gyro-guided panorama / 360), `Stereo` (anaglyph / SBS), `Tiff`, `Par`
- `Cam` (Camera2), `MainActivity` (camera UI), `LabActivity` (post-production), `Ui` (widgets/theme/strings), `Store` (MediaStore)
- `test/gen.py` synthetic bursts, `test/TestMain.java`, `test/evalr.py`

## Versioning
Bump both arguments of build.sh for every release (versionCode must increase).
