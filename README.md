# AR Photogrammetry Capture — Android App (APK UI)

Native Android app that captures RGBD sequences with ARCore, uploads them to the
Python backend and shows the reconstructed asset measurements.

- GitHub: <https://github.com/Sanskriti-1711/Photogrammetry-frontend>
- Backend it talks to: `../Photogrammetry-backend_andriod`
- Full component-level design: [`../docs/ARCHITECTURE.md`](../docs/ARCHITECTURE.md)

## What it does

1. Starts an ARCore session (or a plain CameraX preview on unsupported devices).
2. Captures RGB + optional 16-bit depth frames at ~10 fps while the user walks
   around the asset, storing them in the app cache.
3. Serialises intrinsics and per-frame ARCore poses as JSON form fields.
4. Uploads `rgb_i` / `depth_i` + metadata to `/process`, `/classify`,
   `/reconstruct` or `/pose_sanity`.
5. Renders measurements (depth, width, diameter, L/W/H), confidence, point count
   and the backend's detected-boundary preview.

## Requirements

- Android 7.0 (API 24) or newer, `compileSdk`/`targetSdk` 34
- ARCore-capable device; ARCore Depth API for real measurements
  (<https://developers.google.com/ar/devices>)
- Recommended: Pixel 4+, Galaxy S20+, OnePlus 8 Pro
- JDK 17+ and the Android SDK to build

## Backend URL

`BASE_URL` is a `BuildConfig` field set in `app/build.gradle.kts` from the
optional `backendUrl` Gradle property, defaulting to
`http://10.0.2.2:5000/` (the host machine as seen from the emulator):

```bash
# emulator, backend on this machine (default, nothing to pass)
./gradlew assembleDebug

# physical phone on the same Wi-Fi
./gradlew assembleDebug -PbackendUrl=http://192.168.1.101:5000/

# tunnelled backend (ngrok)
./gradlew assembleDebug -PbackendUrl=https://<id>.ngrok-free.dev/
```

The URL must end with `/` (Retrofit requirement) and cleartext HTTP is enabled
in the manifest for local development. `ApiConfig` also sends
`ngrok-skip-browser-warning: true` so ngrok free tunnels return JSON.

## Build the APK

```bash
cd Photogrammetry-frontend

# debug APK (app/build/outputs/apk/debug/app-debug.apk)
./gradlew assembleDebug

# install straight to a connected device
./gradlew installDebug

# low-RAM machines: keep the build in one JVM with a small heap
GRADLE_USER_HOME=../.build/gradle-home JAVA_HOME=<jdk> ./gradlew --no-daemon \
  -Dorg.gradle.jvmargs="-Xmx1024m -XX:MaxMetaspaceSize=384m" \
  -Pkotlin.compiler.execution.strategy=in-process assembleDebug
```

Gradle 9.2.1 is provided by the wrapper; the build uses AGP 9.0.1, Kotlin 2.2.10
and the Compose BOM 2023.10.01.

## Project layout

```text
app/src/main/java/com/arphoto/capture/
├── MainActivity.kt              Permission handling + screen switch (capture / results / JSON)
├── arcore/
│   ├── ARCoreManager.kt         Session config, frame acquisition, intrinsics/pose extraction
│   ├── DepthProcessor.kt        Confidence masking + nearest-neighbour depth resize to RGB size
│   └── FrameExporter.kt         JPEG RGB export, hand-written 16-bit grayscale PNG depth export
├── data/                        FrameMetadata, CaptureMetadata, MeasurementResult, AssetCategory
├── network/
│   ├── ApiConfig.kt             OkHttp/Retrofit client, timeouts, logging, ngrok header
│   ├── BackendApi.kt            Retrofit interface for the four endpoints
│   └── UploadManager.kt         Payload alignment, pose transposition, multipart form building
├── ui/                          Compose screens: capture, controls, category picker, results, raw JSON, fallback preview
└── viewmodel/CaptureViewModel.kt  Capture loop, state flows, upload orchestration
```

## Testing end-to-end

1. Start the backend: `python -m api.app` (see `../Photogrammetry-backend_andriod`).
2. Build with the matching `-PbackendUrl=...` (see [Backend URL](#backend-url)).
3. Run the app on a device/emulator, pick a category.
4. Capture, stop, then tap **Process + Measure**.
5. Read the results screen (or **Classify** / **Reconstruct** / **Pose Sanity**
   for the raw JSON payload).

## Notes and limitations

- ARCore needs a GL/texture target; this build uses `EXPOSE_HARDWARE_BUFFER` and
  shows a plain camera preview if the session cannot render. Devices without
  ARCore fall back to preview-only mode (`CameraFallbackPreview`).
- Depth is exported as a true 16-bit grayscale PNG in millimetres. Frames are
  resized to the RGB resolution with nearest-neighbour sampling before upload.
- The backend keeps at most 12 frames per request and downscales to 384 px
  width; uploading more frames is safe but does not add detail.
- `HttpLoggingInterceptor` is set to `BODY`, so full JSON (including base64
  previews) is logged in logcat; lower it to `BASIC` for release builds.
