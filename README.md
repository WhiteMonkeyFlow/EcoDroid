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
delay work, even when battery optimization is disabled. Monitoring can be
paused in Settings. Auto eco mode switches to hourly polling when the station
is at least 98% charged and both input and output are zero; the next successful
poll switches back to 15 minutes when the station is active. Activity that
starts between hourly polls is not detected until the next poll.
The app requests notification permission on Android 13+; blocked low-battery
notifications do not mark that alert as delivered. Grid power alerts are independently configurable and
report changes in input power after the first valid reading. A zero-input,
zero-output reading at 98% charge or above is treated as standby and does not
change the remembered grid state. Grid transitions observed while alerts are
disabled or blocked are not replayed later.
The optional battery-optimization exemption uses a restricted permission;
review Google Play's policy before distributing the app there.

History is pruned to 30 days during successful syncs. Nonempty API responses
without valid battery charge, input/output power, or remaining time are treated
as errors rather than recording fabricated values or sending false alerts.
The dashboard's average output is the arithmetic mean of displayed samples.
The last-discharge summary uses the most recent consecutive samples with zero
input and positive output, within the last seven days. Changing device or host
starts a new visible history without deleting older database records.

## GitHub Releases and in-app updates

The workflow builds a **debuggable** APK and, when signing is configured,
publishes `EcoDroid.apk` on the `latest` release for `main`. Debuggable builds
are intended for trusted, personal use, not production distribution. Repository Actions must be
allowed to create releases. Workflow runs on other branches build an artifact
with an ephemeral debug key but do not publish it or use signing secrets.

Android requires every update to have the same signing certificate as the
installed APK. Create and securely retain one Android signing keystore outside
the repository, then configure these GitHub Actions repository secrets:

* `ECODROID_KEYSTORE_BASE64` — base64-encoded keystore file.
* `ECODROID_KEYSTORE_PASSWORD` — keystore password.
* `ECODROID_KEY_ALIAS` — signing key alias.
* `ECODROID_KEY_PASSWORD` — signing key password.

For example, create a keystore with `keytool -genkeypair` and encode it with
`base64 -w 0` on Linux. Do not commit the keystore or secrets. If any signing
secret is missing or the keystore secret is invalid Base64, CI warns and builds
a debug-key artifact without publishing a release. Re-encode the original
keystore and update the secret if it is invalid. Keep the same keystore for
all future builds; losing it prevents updates of installed copies. A locally built
APK signed by the default debug key generally cannot be updated by the CI
release key; switching keys requires uninstalling the old app and loses its
local data.

The Settings update button checks the GitHub release, downloads the APK to
private cache, and verifies its package, newer version and signing certificate.
Android prompts for permission to install from this source and still requires
the user to confirm installation. GitHub API rate limits and network errors are
shown in the app. `REQUEST_INSTALL_PACKAGES` is subject to Google Play policy.
