# Momo And Mimi Share

**Version 0.5.0** · Android · Kotlin · Jetpack Compose

Momo And Mimi Share is a nearby-device file-sharing app with English, Myanmar and Japanese interfaces.

## Current app features

The latest UI refinement adds clearer transfer status and history filters (All, Sent, Received, Failed), sent/received/failed summary counts, a more structured Settings screen, and an in-app three-step connection guide. The app version displayed in Settings is read from the installed package metadata.

- Momo & Mimi branded Home screen with clear Send and Receive actions
- Browse and select photos, videos, music, documents and other files
- Search, file-type filters, supported media previews and multi-file selection
- Share installed Android apps as APK package parts where Android permits access
- Google Nearby Connections for nearby discovery and file transfer
- Connection confirmation with a verification code; compare the code on both phones before accepting
- QR-based receive and scan-to-connect flow
- Transfer progress, speed, estimated remaining time and queue status
- Local transfer history and received-file list
- Save received files using Android's document picker
- Dark and light appearance; English, Myanmar and Japanese UI
- Minimal ad placement, away from file selection and active transfer screens

## Build

Requirements: JDK 17, Android SDK 35 and Gradle 8.9.

```bash
gradle :app:assembleDebug
```

The debug APK is generated at `app/build/outputs/apk/debug/app-debug.apk`.

Application ID: `com.momoandmimi.share`

## Important testing notes

Nearby discovery, QR pairing and file transfer must be validated on at least two physical Android phones before public release. Confirm that both phones have Bluetooth and Wi-Fi enabled, grant the requested Nearby permissions, compare verification digits, and test small and large files of different types. Test across Android versions and device manufacturers.

Compilation alone does not establish production readiness. Check transfer reliability, interrupted connections, available storage, app-package split handling, Android permission behavior and privacy disclosures before release.

## Privacy and credentials

Never commit signing keys, passwords, API tokens or private credentials. Review AdMob configuration and replace Google test ad unit IDs with approved production IDs only when the app is ready for release.