# Daymark for Android

Daymark is a productivity application designed to organize tasks, projects, schedules and notes within a unified workspace.

This repository contains the Android client for the Daymark web platform, built using Capacitor.

## Features

- Productivity dashboard
- Task and project management
- Calendar and notes
- Secure account authentication
- Persistent login sessions
- Cross-device synchronization
- Four customizable themes
- Dynamic Android system bar colors
- Native back navigation
- Offline dashboard, tasks, projects, calendar and notes
- Keystore-protected SQLite workspace and durable local edits
- Automatic reconnect synchronization with conflict review

## Download

Download the signed APK from the repository's Releases section.

**Existing public release:** v1.0.0

**Development target:** v1.1.0 (versionCode 2)

**Minimum Android version:** Android 7.0 (API 24). Keep the device's WebView provider up to date. On Android 7–9 this is usually Chrome. Daymark's workspace uses newer web features than Capacitor's baseline.

## Installation

1. Download `Daymark-v1.0.0.apk`.
2. Allow installation from the selected source if prompted by Android.
3. Install and launch Daymark.
4. Log in or create an account.

## Web application

https://daymark.runs-at.dev

## Technology stack

- Capacitor
- Java
- Android SDK
- Gradle
- HTML, CSS and JavaScript
- Flask web backend

## Build from source

Requirements:

- Node.js and npm
- JDK 21
- Android SDK 36
- Android Studio or Android command-line tools

```sh
npm ci
npx cap sync android
cd android
```

On Windows:

```powershell
.\gradlew.bat assembleDebug
```

On Linux or macOS:

```sh
./gradlew assembleDebug
```

Use `:app:assembleRelease` for an unsigned official release candidate. Signing is a separate release-owner step. Keep loopback origins, test signing, test CAs and instrumentation in their isolated debug setup.

## Security and integrity

Official release APKs are digitally signed. SHA-256 checksums are provided alongside release assets for integrity verification.

Private signing keys and local environment configurations are excluded from this repository.

## Limitations

Version 1.1.0 bundles the workspace locally. The first sign-in and initial workspace download require connectivity. An in-place upgrade can require one online sign-in. Registration, password reset, password change and account deletion use the secure hosted account pages. A signed-out workspace with pending changes stays sealed on that device by default and can be reopened by signing in online to the same account.

The operating system controls background scheduling. Force-stop can delay queued work until the app is opened again. A 401 after access-token refresh requires sign-in. Device-only drafts cannot be recovered after uninstall, device loss or unrecoverable loss of the Keystore key.

## Offline verification

- Run `npm test` for workspace model and packaged-asset checks.
- Set `DAYMARK_BROWSER_BINARY` to a local Chromium, Chrome or Edge executable and run `npm run test:browser`. This test uses a loopback fixture server and a synthetic Capacitor bridge.
- Run the Gradle `:app:testDebugUnitTest` and `:app:compileDebugAndroidTestJavaWithJavac` tasks for app-level JVM tests and instrumentation compilation. The connected suite requires an Android test device or emulator and authorized test signing.
- For a staging-only debug build pass `-PdaymarkTestOrigin=https://your-test-host`. The origin must use valid platform-trusted TLS. The release build always targets the production origin. Configure the staging backend for synthetic accounts and mock email. Check browser sign-in using the manual one-time code if the test signer has no App Link association.
- Keep `dev.runsat.daymark` and sign future releases with the existing key through the release owner's authorized process. An unsigned build verifies compilation and manifest contents. A same-signer in-place upgrade requires the official v1.0.0 artifact and a signed v1.1.0 candidate.

## Bundled assets

`www/daymark.css` and `www/daymark.svg` are snapshots of the Daymark web stylesheet and favicon at the v1.1.0 baseline, commit `2319cb6615d68c771387cf90797ade74937c3c2a`. Copy from the approved web revision and rerun the browser tests when changing these assets. `www/vendor` contains the DM Sans Latin and Latin Extended fonts from `@fontsource-variable/dm-sans@5.2.8` and the Lucide UMD distribution from `lucide@0.468.0`. Their licenses are shipped next to the assets. The workspace requires no CDN requests.

## Developer

[Sytharel — SkyFaLL-016](https://github.com/SkyFaLL-016)
