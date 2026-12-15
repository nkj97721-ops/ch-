# PageGate-202612151228

PageGate lowers system brightness when another app is resumed to the foreground. It keeps the display dimmed until the user taps a floating "恢复亮度" button. Successful restoration removes the button immediately.

## Runtime permissions

After installing the APK, use a separate ADB-shell-capable app (for example, one running commands through Shizuku) and execute:

\`\`\`sh
pm grant com.nkj97721.pagegate.d202612151228 android.permission.READ_LOGS
appops set com.nkj97721.pagegate.d202612151228 WRITE_SETTINGS allow
appops set com.nkj97721.pagegate.d202612151228 SYSTEM_ALERT_WINDOW allow
\`\`\`

Return to PageGate and tap "启动自动监听".

- \`READ_LOGS\` is used only with Android's \`EventLog\` API and only for the ActivityManager/WindowManager activity-resume event tags. The app does not read main/system log buffers.
- \`WRITE_SETTINGS\` saves and restores the brightness value and brightness mode.
- \`SYSTEM_ALERT_WINDOW\` displays the one-tap restore button over other apps.
- A foreground service keeps the event reader alive while monitoring is enabled.

## Behavior

1. The first foreground-resume event from a different app triggers dimming to brightness 1/255.
2. The original brightness value and automatic/manual mode are saved before dimming.
3. A floating button stays visible; app switching does not automatically restore brightness.
4. Tapping the button restores the saved value and mode. The button is removed only after restoration succeeds.
5. Screen-off and explicit "停止监听并恢复亮度" are safety exits that restore brightness.
6. A reboot receiver attempts to restore any saved brightness snapshot.

The event reader checks the Android event-log buffer for new app-resume events at a short interval. This is necessary because the public EventLog API exposes snapshot reads rather than a streaming listener. The interval is 180 ms; this is event-buffer monitoring, not repeated permission polling.

## Limitations

Android/OEM builds can change or suppress ActivityManager/WindowManager event tags. If the device does not emit the expected activity-resume events, the monitor cannot detect every launch. This must be verified on the target phone. Battery-management software can also stop long-running background services; keep the foreground-service notification enabled and exempt PageGate from aggressive battery restrictions if needed.

The app does not become UID 2000 (ADB shell). The separate command-line app grants only the listed permissions/AppOps to PageGate.

## Build

- JDK 17
- Android SDK 35
- Gradle 8.9
- Minimum Android 10 (API 29)

GitHub Actions builds \`pagegate-202612151228-debug\`.
