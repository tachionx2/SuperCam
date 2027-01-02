# UltraZoom SR – build notes (v1.17.0)

Android app written in Java (no AndroidX, no Gradle). Since v1.9.0 the 3D scan uses OpenCV 4.10.0 (prebuilt, in `libs/`), so the APK carries native libraries for arm64-v8a only. Package `app.ultrazoom.sr`, minSdk 29, targetSdk 34.

## Toolchain (rebuilt from allowed sources, no Google Maven needed)
- `android.jar` (API 34): sparse git clone of github.com/Sable/android-platforms (`android-34/android.jar`)
- `dx.jar`: javac build of `dx/src` from github.com/aosp-mirror/platform_dalvik, branch `android10-dev` (no lambdas in app code: Java 7 style)
- `build/mkres.py`: writes binary AndroidManifest.xml + resources.arsc (replaces aapt2)
- `build/sign.py`: zip-align + APK Signature Scheme v2; key in `build/release.key.pem` / `release.cert.pem` (KEEP: needed for in-place updates). The private key is NOT in the public repository (`.gitignore`): it lives only where the releases are signed.
- `libs/opencv-4.10.0-java.jar`: OpenCV Java classes (packages core, imgproc, imgcodecs, features2d, calib3d, utils) compiled from the official OpenCV 4.10.0 Android SDK sources; `libs/arm64-v8a/libopencv_java4.so` from the same SDK; `libs/arm64-v8a/libc++_shared.so` from the Android NDK r30 (copied by `.github/workflows/ndk-libs.yml` into the branch `ndk-libs`, then stripped). OpenCV licence: `libs/OPENCV-LICENSE.txt` (Apache 2.0).
- `build/build.sh <versionCode> <versionName>` -> `dist/UltraZoomSR-v<name>.apk` (paths to android.jar / dx.jar at the top)

## Layout
- `src/app/ultrazoom/sr/core/` – engine, no Android imports, testable on a desktop JVM (`test/`):
  `Session` (frame store), `Align` (pyramidal LK grid + affine), `Stacker` (rank/align/robust kernel merge on YUV or Bayer, sigma-clip, lucky weights, de-warp, van Cittert), `Deconv` (FFT RL / Wiener, PSF estimation), `Hdr` (exposure fusion), `FocusStack` + `Mesh` + `Render3D` (shape from focus, STL/OBJ, software 3D preview), `Enhance` (DCT denoise, background flattening, auto stretch), `Evm` (motion magnification), `Pano` (gyro-guided panorama / 360), `Stereo` (anaglyph / SBS), `Tiff`, `Par`
- `src/app/ultrazoom/sr/d3/` – 3D scan (photogrammetry): `Recon` (SIFT + FLANN matching, F/E RANSAC, incremental structure from motion with PnP, depth maps by rectification + semi-global matching, cross-check between views), `Ba` (bundle adjustment: Levenberg-Marquardt, Schur complement, Huber), `Tsdf` (volumetric fusion + marching tetrahedra), `TriMesh` (components, smoothing, simplification), `MeshIO` (GLB / PLY / OBJ / STL), `MeshRender` (software viewer, picking). Tests: `test/T3Ba`, `T3Vol`, `T3Pick`, `T3Recon` (desktop JVM with a desktop build of OpenCV 4.10.0 + Java bindings).
- `d3/Texture` (texture atlas from the pictures: per-triangle patches, smooth blend of the best views, depth test), `d3/Guide` (picture-shift estimate for the guided shooting); `TriMesh.fillHoles`, `MeshIO.glbTex/objTex`; `Recon` uses the phone's rotation sensor (pair selection, upright model). Tests: `test/T3Tex`, `T3Fill`.
- `Scan3DActivity` (3D scan screen: guided capture or photos/video -> model, refine, texture, measure, export)
- `Capture3DActivity` (guided shooting with its own small Camera2 code and the rotation sensor; sessions in `<external files>/scan3d/<date>_<scheme>/` with `meta.txt`)
- `Cam` (Camera2), `MainActivity` (camera UI), `LabActivity` (post-production), `Ui` (widgets/theme/strings), `Store` (MediaStore)
- `test/gen.py` synthetic bursts, `test/TestMain.java`, `test/evalr.py`

## Versioning
Bump both arguments of build.sh for every release (versionCode must increase).
