# PageGate-202612151157

A lightweight Android app that temporarily lowers system brightness while a newly opened app window is changing, then restores the exact previous brightness after the accessibility window events become quiet.

## New mechanism

This rewrite removes MediaProjection, ImageReader, screenshot analysis, image thresholds, and the screen-capture foreground service.

It uses an Android AccessibilityService to listen only for:
- window state changes;
- system window changes;
- window content changes.

It does not read accessibility node trees or page text, capture screenshots, or upload screen data.

## Runtime behavior

1. When a non-launcher app window appears or changes, save the original brightness value and mode.
2. Switch to manual brightness and set the value to 1/255.
3. When no relevant window/content event arrives for 850 ms, restore the saved brightness value and mode.
4. A 6-second maximum dim interval prevents a page with continuous updates from keeping brightness at minimum indefinitely.
5. Screen-off, service interruption/destruction, app launch, or device reboot also attempts restoration.

## Important limitations

Android does not provide a universal "every app has fully finished loading" callback. Accessibility events describe UI/window changes, not completion of an app's network requests or internal rendering work. This implementation therefore treats 850 ms without relevant events as "the page appears temporarily stable"; it is a heuristic.

The accessibility callback is delivered after a UI/window change. It cannot guarantee lowering brightness before the first frame of the newly opened app is displayed.

Some games, video surfaces, canvas/custom-rendered screens, secure content, or apps that expose little accessibility information may not generate useful events. For those screens, page stability may not be detected accurately.

The service requires the user to enable it manually in Android Accessibility settings and separately grant Modify system settings. This prototype is intended for personal sideload testing, not as a claim of universal or pre-display protection.

## Build

- JDK 17
- Android SDK 35
- Gradle 8.9
- Minimum Android 10 (API 29)

GitHub Actions builds the debug APK and uploads it as `pagegate-202612151157-debug`.
