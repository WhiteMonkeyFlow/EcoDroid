# EcoDroid

Android app with a dark Compose dashboard and a resizable Glance home screen widget.

## Build without Android Studio

Install JDK 17 and the Android SDK command-line tools. Use `sdkmanager` to
install `platforms;android-35` and `build-tools;34.0.0`, and accept the SDK
licenses. Set `JAVA_HOME` to the JDK and `ANDROID_HOME` to the SDK directory
(or set `sdk.dir` in an untracked `local.properties` file).

Run `./gradlew assembleDebug` on macOS/Linux or `gradlew.bat assembleDebug`
on Windows. The APK is written to `app/build/outputs/apk/debug/app-debug.apk`.
The first build downloads Gradle and the project dependencies.

The app declares notification permission; apps targeting Android 13 and later
must request it at runtime before posting notifications.

## Backend

`SettingsRepository` stores the EcoFlow credentials and notification settings
in Preferences DataStore. The supported API hosts are `https://api-e.ecoflow.com`
and `https://api.ecoflow.com`. Preferences are not encrypted; app backup is
disabled to avoid backing up credentials.

Enter and save credentials in Settings to start network-constrained periodic
sync and an immediate refresh. The widget refresh button also requests a sync.
WorkManager's 15-minute interval is a minimum, not a guarantee: Android can
delay work, even when battery optimization is disabled. The app requests
notification permission on Android 13+; blocked notifications do not mark an
alert as delivered.
The optional battery-optimization exemption uses a restricted permission;
review Google Play's policy before distributing the app there.

History is pruned to 30 days during successful syncs. Nonempty API responses
without valid battery charge, input/output power, or remaining time are treated
as errors rather than recording fabricated values or sending false alerts.
The dashboard's average output is the arithmetic mean of displayed samples.
The last-discharge summary uses the most recent consecutive samples with zero
input and positive output, within the last seven days. Changing device or host
starts a new visible history without deleting older database records.
