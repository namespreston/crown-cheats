# Crown Cheats

Autonomous Android gaming assistant (Kotlin, Jetpack Compose, `com.crowncheats.app`).

## How it works
`MediaProjection` frames -> `GamePerceptionEngine` (ML Kit OCR + OpenCV: motion, "X" glyph detection via Canny/Hough, colour-blob object detection) -> `GameDetector` (menu / loading / gameplay / paused / victory / game over) and `AdvertisementDetector` -> `AIController` (game profile + Q-learning `LearningEngine`, persisted in Room) -> `ActionController` (AccessibilityService gestures). `AutomationCoordinator` runs the loop inside the `CaptureService` foreground service.

## Ad safety rules
Only Skip / Close / X controls are ever tapped, only with independent ad evidence, never while a countdown/reward timer is visible, never next to Install/Download/Learn-more text, and only after being seen at the same spot in two consecutive frames. Otherwise it waits.

## Game-specific AI
Register a `GameProfile` for your game's package in `GameProfiles` (button vocabulary, never-tap words). Gameplay actions are learned online (reward = on-screen change, score increase, victory/defeat, ad penalty).

## Build
`gradle wrapper --gradle-version 8.9 && ./gradlew assembleDebug` -> `app/build/outputs/apk/debug/app-debug.apk`.
GitHub Actions (`.github/workflows/build.yml`) builds, verifies, uploads artifacts and publishes a Release containing `Crown-Cheats.apk`.
