# StealthPDF for Android

A light, free and open-source PDF scanner and editor for Android. It works fully offline:
no internet permission, no ads, no tracking, no account and no watermark.

This is the phone companion to the desktop app at [stealthpdf.com](https://stealthpdf.com)
([source](https://github.com/aabhpsy/StealthPDF)).

## What it does

- **Scan with the camera:** the page outline is found live, then straightened and cleaned up.
  Choose Auto color, Gray, Black & white or Original. Scan many pages in one go.
- **Import** photos and PDFs from your phone, or share them to StealthPDF from other apps.
- **Read** any document in one smooth scroll with pinch and double-tap zoom, **find** words (every match
  marked, step through them), **go to a page**, and **dark pages** for reading at night. It reopens at the
  page you were reading.
- **Arrange pages:** turn, move, delete, reverse, undo. Copy chosen pages to a new PDF.
- **Merge** several PDFs, **split** by page ranges, every few pages or every page.
- **Add pages** to an existing PDF from the camera, photos or another PDF.
- **Fill forms** in PDFs that have form fields, then lock the answers or keep them editable.
- **Type text** anywhere on a page, and **sign** with a saved signature.
- **Compress** large PDFs. A smaller copy is kept only when it is really smaller.
- **Redact** words, names, emails, phone, card and bank numbers, dates and web addresses: they are removed from the file, not just covered, and the copy is checked before it is kept.
- **Make text searchable (OCR):** reads scanned pages on the phone and adds hidden text, so
  you can search, select and copy. English and Nepali are built in; add other languages from
  a Tesseract `.traineddata` file.
- **Remove a password** you know, or printing and copying limits.
- **Remove hidden info** before sharing: author, software and dates, metadata, attached files, scripts and
  editor leftovers (and comments, if you tick them), saved as a clean copy.
- **Share** or **save** any PDF to your phone.
- **Copies on your phone:** pick a folder once and every document is copied there and kept up
  to date, so nothing is lost if the app is removed. Choose the folder again to bring them back.
- **Nothing unsaved is lost:** scanned pages, page changes and Fill & sign work are kept until
  you save or discard them, even if Android closes the app.
- **Help** with search, explaining every feature, from the menu on each main screen.

Everything stays on the phone. The only permission is the camera, for scanning.

## Download

The latest test build from `main` downloads straight to a phone, no sign-in needed:
[StealthPDF-test.apk](https://github.com/aabhpsy/StealthPDF-Android/releases/download/test-build/StealthPDF-test.apk)
(from the [test-build](https://github.com/aabhpsy/StealthPDF-Android/releases/tag/test-build) pre-release).
Each CI run also keeps it as the `StealthPDF-test-apk` artifact.
Signed releases will appear on the [Releases](../../releases) page.

Test builds show up as "StealthPDF Test" and install beside the real app, so they never touch
its files. The published test build is signed with one fixed test key (kept only as repository
secrets, used for nothing else), so a newer test build installs over the older one and keeps its
documents. Builds from pull requests keep a fresh throwaway key. Test builds are debuggable, so use a signed release for
real documents. Releases use a separate private key kept in GitHub secrets.

Third-party licenses are listed in [THIRD-PARTY-NOTICES.md](THIRD-PARTY-NOTICES.md) and
included in the app under About > Licenses. A security and privacy review is in
[SECURITY-REVIEW.md](SECURITY-REVIEW.md).

## Building

Needs JDK 17, the Android SDK (API 36), the Android NDK and cmake.

```sh
tools/ocr/build.sh            # builds the OCR engine once, into third_party/
./gradlew :core:test :app:assembleDebug
```

`tools/ocr/build.sh` fetches Tesseract (through Tesseract4Android) at a pinned commit, builds
it for phones, and downloads the English and Nepali language files, checked by SHA-256.

The scanning and page logic lives in `core/`, a plain Kotlin module with its own tests, which
also builds without the Android SDK:

```sh
./gradlew -PcoreOnly=true :core:test
```

The app uses only Android's own framework APIs plus
[PdfBox-Android](https://github.com/TomRoush/PdfBox-Android) and
[Tesseract](https://github.com/tesseract-ocr/tesseract) for OCR, which keeps it free of Google
services.

## License

GNU General Public License v3.0. See [LICENSE](LICENSE).
PdfBox-Android is Apache License 2.0; Bouncy Castle is under the MIT-style Bouncy Castle license.
