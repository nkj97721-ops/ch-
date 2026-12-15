# PageGate-202612151241

This build replaces EventLog tag parsing with Android's documented UsageStatsManager queryEvents API.

Run these ADB commands after installing:

\`\`\`sh
pm grant com.nkj97721.pagegate.d202612151241 android.permission.PACKAGE_USAGE_STATS
appops set com.nkj97721.pagegate.d202612151241 GET_USAGE_STATS allow
appops set com.nkj97721.pagegate.d202612151241 WRITE_SETTINGS allow
appops set com.nkj97721.pagegate.d202612151241 SYSTEM_ALERT_WINDOW allow
\`\`\`

Then open PageGate and tap "启动自动监听".

The monitor queries foreground activity-resume events every 120 ms with a 5-second overlap. It ignores PageGate, the current launcher and System UI. On the first other-app resume it saves the original brightness and mode, sets brightness to 1/255, and shows the floating restore button. It does not automatically restore on app switches. Screen-off and explicit stop are safety restore paths.

PACKAGE_USAGE_STATS is a special development/app-op permission. Android documents UsageStatsManager.queryEvents as requiring this permission. The app does not become ADB shell and does not read logcat, screenshots or page text.
