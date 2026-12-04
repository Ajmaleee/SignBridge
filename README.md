# Gesture

Native Android gesture recognition app for the Lenovo Tab M10 LTE (TB-X505X), built as source-only Kotlin/CameraX/MediaPipe project. It runs fully on-device with no WebView, cloud, or server dependency.

## Target
- Device: Lenovo Tab M10 LTE (TB-X505X)
- SoC/RAM: Snapdragon 429, ~2.8 GB RAM
- OS: Android 10 (API 29)
- Screen: 1280x800
- Target FPS: 15-20 inference FPS where possible (real measured FPS/latency shown in debug)

## Stack
- Kotlin, Android Views/ViewBinding, Material 3 theme base
- CameraX (`Preview` + `ImageAnalysis`, `STRATEGY_KEEP_ONLY_LATEST`)
- MediaPipe Tasks Vision `HandLandmarker` (LIVE_STREAM)
- Bundled model: `app/src/main/assets/hand_landmarker.task`

## Architecture
- `domain/` - UI-independent models (`GestureType`, `HandObservation`, `GestureResult`, `SequenceMatch`, `FrameMetrics`)
- `config/` - runtime config and sequence presets (`GestureConfig`, `SequencePresets`)
- `recognition/` - recognition engine
  - `GestureClassifier` - geometric landmark classification
  - `GestureStabilizer` - hold/transition/duplicate suppression, per-hand state
  - `GestureSequenceEngine` - ordered sequence matching, timeout/reset, configurable definitions
  - `HandLandmarkerEngine` - MediaPipe LIVE_STREAM wrapper, result mapping, metrics
- `camera/CameraFrameAnalyzer` - ImageAnalysis -> MPImage, front-camera mirroring, frame drop when busy, bitmap reuse
- `ui/` - `MainActivity`, `GestureViewModel`, XML layout and minimal glass overlay

## Gestures
Recognized: Open Palm, Fist, Pointing, Peace, Thumbs Up, Thumbs Down, Rock. Classifier also includes Pinch and Three internally for extensibility; UI/config can expose them as needed.

Sequence features: consecutive gestures, ordered matching, hold detection, transition detection, configurable confidence threshold, duplicate prevention, sequence timeout/reset, left/right handedness in observations.

## Performance Notes
- Low-res analyzer target: 640x480 RGBA_8888
- Backpressure: `STRATEGY_KEEP_ONLY_LATEST`
- Single analysis executor thread; analyzer drops frames when engine is busy
- Bitmaps are reused; `ImageProxy` is closed in `finally`
- UI updates are StateFlow-driven and avoid per-frame object-heavy rendering

## Build / CI
This repository is source-only and was not compiled in this environment. No APK/AAB is included.

For GitHub Actions, use a standard Android workflow with JDK 17, Android SDK 34, and run `./gradlew assembleDebug` in CI. On Linux runners ensure `gradlew` is executable (`git update-index --chmod=+x gradlew`).

## Release Signing
To install updates over previous installs, use the same release keystore for every build. See `SIGNING.md` and `keystore.properties.example`. Keystores/passwords are gitignored; use GitHub Actions secrets for CI signing.

## SDK / Gradle
- `minSdk 29`, `targetSdk/compileSdk 34`
- AGP `8.5.2`, Kotlin `1.9.24`, Gradle `8.7`
- Java/Kotlin target 17

## Model
The MediaPipe hand landmarker model is expected at `app/src/main/assets/hand_landmarker.task`. If missing in CI, download the official MediaPipe hand landmarker task model before build.

## Features added in this version

- **Hand landmark overlay** – live 21-point skeleton for every tracked hand (toggle in Settings).
- **Two-hand tracking** – up to two hands, each classified separately; trained two-hand gestures supported.
- **Landscape + portrait** – rotates freely; camera frames and the overlay stay aligned.
- **Voice** – every detected gesture and matched sequence is spoken in a deep male voice
  (auto-picks the best male-sounding installed voice, low pitch; change voice/pitch/speed/volume in Settings).
- **Palm hold = read aloud** – hold an open palm for 4 s (configurable) and the whole detected sequence is read out.
- **Train on the spot** – library button → **+ Gesture** (name, optional spoken phrase, one or two hands, hold the pose
  for ~4 s) or **+ Sequence** (perform the gestures in order, tap Save). Tap an item to rename, ✕ to delete.
- **Everything is a setting** – detection, recognition, sequence, palm, voice and display options, all persisted.

## Landmark alignment & humanlike voice

- Preview and analysis frames are bound with a shared CameraX `ViewPort`; each frame is cropped to exactly the
  visible preview area, so landmarks sit on the hand in portrait and landscape. Drawn landmarks use One-Euro
  smoothing (Settings → Landmark smoothing) and disappear if frames stop arriving.
- **Humanlike voice (optional, free):** Settings → *Humanlike voice* → paste a free ElevenLabs API key
  (elevenlabs.io → Profile → API Keys) and pick a voice. Free plan = 10,000 credits/month, non-commercial,
  attribution required. Phrases are cached on the device, so repeated gestures cost no credits and work offline.
  If the network/quota fails the app falls back to the system voice automatically.
