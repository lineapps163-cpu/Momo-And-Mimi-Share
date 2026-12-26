# Momo And Mimi Share

Android sharing app built with Kotlin and Jetpack Compose.

## Implemented
- Premium-style Home, Files, Transfers and Settings screens
- Multi-file picker with MIME categories, file sizes, filters and removal
- Android Sharesheet support for sharing selected files to compatible apps
- English, Myanmar and Japanese UI labels
- Dark and light appearance
- Nearby Connections SDK integration
- Nearby device advertising and discovery
- Connection requests with a verification code shown for manual confirmation
- Runtime permission handling for nearby-device discovery
- GitHub Actions debug APK build

## Current development boundary
Nearby device discovery and verified connection pairing are implemented as the next development layer. Direct in-app file payload sending, receive/save flow, transfer progress/history, pause/resume, QR pairing, and Windows/web support are not implemented yet. The Share button currently uses Android's system Sharesheet; it is not the direct peer-to-peer transfer button.

Google Nearby Connections supports offline peer-to-peer discovery and encrypted device connections. The app still needs the file-transfer protocol and receiver workflow built on top of that connection.

## Build
Requirements: JDK 17, Android SDK 35, Gradle 8.9.

`gradle :app:assembleDebug`

Application ID: `com.momoandmimi.share`

Never commit signing keys, passwords, API tokens, or other private credentials.
