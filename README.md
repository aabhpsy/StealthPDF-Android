# StealthPDF for Android

A light, free and open-source PDF scanner and editor for Android. It works fully offline:
no internet permission, no ads, no tracking, no account and no watermark.

This is the phone companion to the desktop app at [stealthpdf.com](https://stealthpdf.com)
([source](https://github.com/aabhpsy/StealthPDF)).

## What it does

- **Scan with the camera:** the page outline is found live, then straightened and cleaned up.
  Choose Auto color, Gray, Black & white or Original. Scan many pages in one go.
- **Import** photos and PDFs from your phone, or share them to StealthPDF from other apps.
- **Arrange pages:** turn, move, delete, reverse, undo. Copy chosen pages to a new PDF.
- **Merge** several PDFs, **split** by page ranges, every few pages or every page.
- **Add pages** to an existing PDF from the camera, photos or another PDF.
- **Fill forms** in PDFs that have form fields, then lock the answers or keep them editable.
- **Type text** anywhere on a page, and **sign** with a saved signature.
- **Compress** large PDFs. A smaller copy is kept only when it is really smaller.
- **Remove a password** you know, or printing and copying limits.
- **Share** or **save** any PDF to your phone.

Everything stays on the phone. The only permission is the camera, for scanning.

## Download

Test builds come from the CI workflow (the `StealthPDF-test-apk` artifact on each run).
Signed releases will appear on the [Releases](../../releases) page.

Test builds are signed with a public test key (`app/debug.keystore`) so each one installs over
the last. Anyone could sign an app with that key, so only install test APKs from this
repository's own workflow runs. Releases use a separate private key.

## Building

Needs JDK 17 and the Android SDK (API 35).

```sh
./gradlew :core:test :app:assembleDebug
```

The scanning and page logic lives in `core/`, a plain Kotlin module with its own tests, which
also builds without the Android SDK:

```sh
./gradlew -PcoreOnly=true :core:test
```

The app uses only Android's own framework APIs plus
[PdfBox-Android](https://github.com/TomRoush/PdfBox-Android), which keeps the APK small and
free of Google services.

## License

GNU General Public License v3.0. See [LICENSE](LICENSE).
PdfBox-Android is Apache License 2.0; Bouncy Castle is under the MIT-style Bouncy Castle license.
