# Jarvis Air

Hands-free Android air-gesture mouse, system controller, and voice app launcher built with Kotlin, Jetpack Compose, CameraX, and MediaPipe Tasks Vision (`HandLandmarker` in `LIVE_STREAM` mode).

## Highlights

- **Zero-Bloat Overlay**: Outside the settings app, nothing clutters the screen except a glowing translucent Sci-Fi HUD cursor ring (`TYPE_ACCESSIBILITY_OVERLAY`) and a quiet toggleable notification.
- **3D Tutorial tab (Learn)**: an animated, rotatable 3D hand for every gesture, viewable from the palm side, back of the hand and side, with steps and common mistakes. Every lesson is unit-tested against the real classifier, so the tutorial teaches exactly what the app recognises.
- **12 Air Gestures**:
  - **Index Finger Point** — Smooth air mouse cursor (Ergonomic Inner Box + One Euro Filter + stability leash)
  - **Quick Pinch (Thumb + Index)** — open the fingers, then snap them together: Tap / Left Click at the point you aimed at (the aim point is rewound to before the fingers started closing). Optional **Dwell Click** in Tuning.
  - **Pinch & Hold (0.45s)** — Long Press (context menus & selection)
  - **Open Hand, then Tight Fist (Hold & Move)** — Grab / Drag & Drop (open hand drops). A loose or resting fist never grabs.
  - **Two Fingers pointing UP** — flick left / right to swipe pages
  - **Two Fingers pointing DOWN** — move up / down to scroll
  - **Three Fingers Up + Slide Up/Down** — Media Volume Up / Down with Android system HUD
  - **Open Palm + Quick Downward Push** — Minimize (Home)
  - **Open Palm + Flick Left/Right** — Switch apps
  - **Open Palm + Flick Up** — open the app switcher; flick up again inside it closes **only the centered app** (the rest stay open)
  - **Thumb + Middle Fingertip Touch** (index, ring, pinky up) — System Back. (A thumb flick left still works.)
  - **OK Sign (Hold 0.5s)** — Take Screenshot
  - **Shaka / Call Me (Hold 0.3s)** — Activate Voice Command Listener
  - **Open Palm (Hold Still 1.5s)** — Pause / Wake Gesture Tracking (Clutch)
- **Voice Commands (Shaka Trigger)**:
  - **`"Jarvis"`** — Releases `SpeechRecognizer`, waits `200ms` for mic handoff, and launches `Intent.ACTION_VOICE_COMMAND` directly into Gemini voice listening mode.
  - **`"Open [App Name]"`** — Fuzzy-matches custom nicknames (e.g., Chrome → `"browser"`, so `"open brouser"` opens Chrome) and installed launchable apps.
  - **`"Clear background"`** — Accessibility macro that saves the active app, opens Recents, clicks Clear All, and relaunches the saved app.

## How recognition works

- **View-invariant poses.** Finger bend is measured in 3D from MediaPipe *world* landmarks, so gestures read the same from the palm side, the back of the hand or the side. Without world landmarks it falls back to aspect-corrected image landmarks.
- **Tri-state fingers with hysteresis** (extended / half / curled). A loose, relaxed hand is "half" and matches nothing, so resting your hand never clicks, grabs or goes Back.
- **Edge-triggered clicks and armed grabs**: a click needs open fingers that then close; a grab needs an open hand first, then a tight fist.
- **Cursor pipeline**: One Euro filter in screen-normalised units -> stability "leash" dead-zone (soft, no grid snapping) -> aim-point rewind for clicks.
- **Tracking drop-outs** shorter than ~0.3 s are bridged, so drags and pinches are not dropped.
- **Close-range detection**: when no hand is found, the frame alternates between normal and reduced scale so a hand held very close to the screen still fits the palm detector.
- **Gesture dispatch**: Android cancels an in-progress gesture whenever a new one is dispatched. All taps, scrolls and drag segments now go through one gate and drags are chained from completion callbacks.

## Battery

- Adaptive analysis rate: full speed with a hand in view, ~7 fps while searching, ~3 fps after 15 s without a hand.
- Camera is unbound while the screen is off.
- Reused frame buffers (no per-frame allocation) and no accessibility content-change subscription.
- Toggle "Battery Saver" in Tuning.

## Building APKs with GitHub Actions

Push this repository (or upload the exported ZIP contents) to GitHub. The included `.github/workflows/android-build.yml` workflow automatically:

1. Downloads and bundles `hand_landmarker.task` into `app/src/main/assets/` for instant offline tracking.
2. Runs all unit tests (`:app:testDebugUnitTest`).
3. Builds and uploads both **`jarvis-air-debug-apk`** (`app-debug.apk`) and **`jarvis-air-release-unsigned-apk`** (`app-release-unsigned.apk`) as downloadable workflow artifacts.
