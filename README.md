# Momo And Mimi Share

Android file-sharing app built with Kotlin and Jetpack Compose.

## Included in the current development build (0.4.1)
- Premium-style Home, Files, Transfers and Settings screens
- Multi-file picker, MIME filters, file sizes and removal
- Android Sharesheet as a compatibility fallback
- English, Myanmar and Japanese UI labels
- Dark and light appearance
- Google Nearby Connections discovery and advertising
- Connection requests with a verification code for manual comparison
- Nearby payload sender and incoming-file cache
- Received-file Save As flow through Android's document picker
- Transfer progress display and live outgoing queue count
- Improved premium dashboard, device connection panel, and received-file management
- Localized key device and transfer actions in English, Myanmar, and Japanese
- Runtime permissions for nearby devices
- GitHub Actions debug APK workflow

## Important testing notes
The nearby send/receive implementation, sequential multi-file queue, and locally persisted received-file list are included in source. The 0.4.0 CI build and real-device testing must still be checked before treating this as production-ready. Test with two Android phones that both have this app installed, compare the verification digits, and only accept a connection when the digits match. Check sending multiple file types and larger files before treating this as production-ready.

The current transfer screen provides basic progress and a Save As action. Persistent transfer history, reliable pause/resume, QR pairing, group sharing, Windows/web companion, and production hardening remain future work.

## Build
Requirements: JDK 17, Android SDK 35, Gradle 8.9.

`gradle :app:assembleDebug`

Application ID: `com.momoandmimi.share`

Never commit signing keys, passwords, API tokens, or other private credentials.
