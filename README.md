# PageGate-202612151218

A lightweight Android app that listens for accessibility window events from all packages, temporarily lowers system brightness while a newly opened app window is changing, then restores the exact previous brightness after the current app's events become quiet.

## Listening scope

- No \`packageNames\` allowlist is configured: Android delivers events from all packages.
- Third-party apps and ordinary Android system apps are both eligible.
- Only PageGate itself, the resolved home launcher, Android System UI, and the currently configured input method are excluded from page detection.
- \`TYPE_WINDOWS_CHANGED\` is not used as an app-navigation signal because it describes system-window collection changes (such as windows being added, removed, resized, or reordered), not reliably a page transition.

## Mechanism

This build uses Android AccessibilityService. It does not read accessibility node trees or page text, capture screenshots, or upload screen data.

1. A window-state change from an app starts a dim cycle and saves the original brightness value and mode.
2. The app switches to manual brightness and sets the value to 1/255.
3. Content-change events from the active app reset the quiet timer.
4. After 850 ms without relevant events, the original brightness is restored.
5. A 6-second maximum dim interval prevents continuous updates from keeping brightness at minimum indefinitely.
6. Screen-off, service interruption/destruction, app launch, or device reboot also attempts restoration.

## Limitations

Android does not provide a universal callback for every app's network loading or internal rendering completion. Accessibility events describe UI/window changes only. The 850 ms quiet interval is a heuristic, not proof that the page is fully loaded. Some games, video surfaces, canvas/custom-rendered screens, secure content, or apps exposing few accessibility events may not report useful changes. The service callback also arrives after a UI/window change and cannot guarantee dimming before the first frame.

The service must be enabled manually in Android Accessibility settings, and Modify system settings must be granted separately.

## Build

- JDK 17
- Android SDK 35
- Gradle 8.9
- Minimum Android 10 (API 29)

GitHub Actions builds the debug APK and uploads it as \`pagegate-202612151218-debug\`.
