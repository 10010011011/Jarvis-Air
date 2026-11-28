# Jarvis Air

Hands-free Android air-gesture mouse, system controller, and voice app launcher built with Kotlin, Jetpack Compose, CameraX, and MediaPipe Tasks Vision (`HandLandmarker` in `LIVE_STREAM` mode).

## Highlights

- **Zero-Bloat Overlay**: Outside the settings app, nothing clutters the screen except a glowing translucent Sci-Fi HUD cursor ring (`TYPE_ACCESSIBILITY_OVERLAY`) and a quiet toggleable notification.
- **12 Air Gestures**:
  - **Index Finger Point** — Smooth air mouse cursor (Ergonomic Inner Box + One Euro Filter)
  - **Quick Pinch (Thumb + Index)** — Tap / Left Click at stabilized anchor
  - **Pinch & Hold (0.45s)** — Long Press (context menus & selection)
  - **Closed Fist (Hold & Move)** — Grab / Drag & Drop (open hand drops)
  - **Two Fingers Up + Move** — Axis-locked Scroll (Up/Down) & Page Swipe (Left/Right)
  - **Three Fingers Up + Slide Up/Down** — Media Volume Up / Down with Android system HUD
  - **Open Palm + Quick Downward Push** — Minimize (Home)
  - **Open Palm + Quick Swipe Left/Right** — Switch Recent Apps
  - **Thumb Flick Left** — System Back
  - **OK Sign (Hold 0.5s)** — Take Screenshot
  - **Shaka / Call Me (Hold 0.3s)** — Activate Voice Command Listener
  - **Open Palm (Hold Still 1.5s)** — Pause / Wake Gesture Tracking (Clutch)
- **Voice Commands (Shaka Trigger)**:
  - **`"Jarvis"`** — Releases `SpeechRecognizer`, waits `200ms` for mic handoff, and launches `Intent.ACTION_VOICE_COMMAND` directly into Gemini voice listening mode.
  - **`"Open [App Name]"`** — Fuzzy-matches custom nicknames (e.g., Chrome → `"browser"`, so `"open brouser"` opens Chrome) and installed launchable apps.
  - **`"Clear background"`** — Accessibility macro that saves the active app, opens Recents, clicks Clear All, and relaunches the saved app.

## Building APKs with GitHub Actions

Push this repository (or upload the exported ZIP contents) to GitHub. The included `.github/workflows/android-build.yml` workflow automatically:

1. Downloads and bundles `hand_landmarker.task` into `app/src/main/assets/` for instant offline tracking.
2. Runs all unit tests (`:app:testDebugUnitTest`).
3. Builds and uploads both **`jarvis-air-debug-apk`** (`app-debug.apk`) and **`jarvis-air-release-unsigned-apk`** (`app-release-unsigned.apk`) as downloadable workflow artifacts.
