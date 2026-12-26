# Momo And Mimi Share

Android file-sharing app foundation using Kotlin and Jetpack Compose.

## Current app foundation
- Home, Files, Transfers and Settings screens
- Multi-file selection through Android's Storage Access Framework
- File names, available sizes and MIME-based file categories
- Filters for images, videos, documents and other files
- Remove individual selected files or clear the selection
- Share selected files through Android's system Sharesheet with read permission grants
- English, Myanmar and Japanese interface labels
- Dark and light appearance setting
- GitHub Actions workflow for a debug APK build

## Important development status
The current Share button opens Android's system Sharesheet. It does not yet perform direct Momo And Mimi phone-to-phone transfer. Nearby-device discovery, QR pairing, encrypted peer-to-peer transfer, transfer progress/history, pause/resume and Windows/web support remain future implementation work.

## Build
JDK 17, Android SDK 35 and Gradle 8.9. Build with:
`gradle :app:assembleDebug`

Package: `com.momoandmimi.share`

Do not commit signing keys, passwords, API tokens or other private credentials.
