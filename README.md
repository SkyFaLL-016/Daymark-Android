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
- Offline connection recovery

## Download

Download the signed APK from the repository's Releases section.

**Latest version:** v1.0.0

**Minimum Android version:** Android 7.0 (API 24)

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

## Security and integrity

Official release APKs are digitally signed. SHA-256 checksums are provided alongside release assets for integrity verification.

Private signing keys and local environment configurations are excluded from this repository.

## Limitations

Daymark for Android requires an internet connection to access workspace data. The application includes an offline recovery screen but does not currently support offline editing.

The Android client loads the hosted Daymark application through a Capacitor WebView.

## Developer

[Sytharel — SkyFaLL-016](https://github.com/SkyFaLL-016)