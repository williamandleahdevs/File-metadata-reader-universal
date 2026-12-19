# File metadata reader universal

An offline-first Android reader for Google Takeout ZIP archives. The first
version focuses on inspecting conversation/export files and photo metadata
without uploading archive contents.

## What this MVP reads

- Google Takeout ZIP archives, selected through Android's system file picker.
- Text previews for JSON, CSV, HTML, XML, Markdown, plain text, and common
  mail/contact/calendar/location export formats. MBOX previews include a
  message count and common headers. HTML is shown as text, not executed.
- Embedded EXIF fields from supported image formats, including camera,
  timestamp, dimensions, orientation, and GPS fields when present.
- Google Photos-style adjacent `photo.ext.json` sidecar files.
- Archive file names, sizes, timestamps, and MIME type where recognizable.

Archive contents are processed locally. Internet is used only when the user
taps **Check for app updates**; the app checks this repository's latest release
and opens its official download page. It does not upload or extract archive
files. The archive copy is stored in the app's private cache and can be removed
by clearing the app cache.

## Build an APK

Open this project in Android Studio, or use a machine with JDK 17, Gradle 8.7,
and Android SDK platform 35:

```sh
gradle assembleDebug
```

The APK is written to `app/build/outputs/apk/debug/app-debug.apk`. The
`Build Android APK` GitHub Actions workflow also builds this APK and publishes
it as a downloadable workflow artifact on pushes and manual runs.

Future format support is delivered as an update to this same app, not as
downloaded executable plugins. To publish installable updates, create a
long-lived Android signing key and configure the repository Actions secrets
`ANDROID_SIGNING_KEYSTORE_BASE64`, `ANDROID_SIGNING_STORE_PASSWORD`,
`ANDROID_SIGNING_KEY_ALIAS`, and `ANDROID_SIGNING_KEY_PASSWORD`. Keep the key
secure and reuse it for every release; Android will reject updates signed with
a different key. Tag a release `v*` to build and publish its signed APK. The
user downloads it from GitHub Releases and approves Android's normal install
prompt. Without those signing secrets, only debug APK artifacts can be built.

## Current limits

"Universal" cannot mean every file format: Takeout's formats vary by Google
product and change over time, and some exports contain proprietary, binary, or
encrypted data. This first version only previews supported text formats and
reads common EXIF fields; it does not yet render PDFs, decode every image/video
format, handle every camera RAW variant, OCR images, or interpret every
service-specific conversation schema. MBOX summaries are limited to the first
1 MiB of each archive entry.
Individual archive files larger than 1 GiB and previews larger than 16 MiB are
intentionally not read.

Reading supported files works offline. The update check sends no file names or
file contents to GitHub.
