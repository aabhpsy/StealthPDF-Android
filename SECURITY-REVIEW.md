# Security & privacy review — StealthPDF for Android

**Review date:** 2026-12-12  
**Scope:** Android app source at `main` (`013da4b`) and the CI-built debug APK from run `49002876712`
(`app-debug.apk`, SHA-256 `3272f5195f3284f72abf9d775460c9cf44b0f931a6b26ef98e46b7b78bcf134b`).  
**Reviewer:** opencode (AI-assisted review). This is a findings document; no app code is changed in this PR.

## Summary

**No hidden telemetry or network access was found.** The app requests only the camera permission, has no
`INTERNET` permission, no analytics/ads/crash SDKs, no WebView, and no app-authored network code. External
URLs are opened only when the user taps Website / Source code / License in About.

The review did find several issues that should be fixed before wider distribution:

| # | Severity | Finding |
|---|----------|---------|
| 1 | Medium | Public test signing key is committed and CI publishes APKs signed with it |
| 2 | Medium | Deleted documents, shared copies and placed signatures remain in cache |
| 3 | Medium | `PdfBox-Android` pulls Bouncy Castle 1.72, which has known CVEs |
| 4 | Medium | No license/notice texts in the APK (GPL, Apache 2.0, Bouncy Castle) |
| 5 | Low | Exported share target imports files without size/count limits |
| 6 | Low | Gradle wrapper JAR is from 8.14.x while properties pin 8.11.1; no checksum; actions not SHA-pinned |
| 7 | Low | Lint is disabled and CI tests only the `core` engine, not the app |

## Status of the findings

All seven findings were addressed in the same pull request as this report:

1. **Test key:** `app/debug.keystore` is removed. Test builds use the build machine's throwaway debug
   key (fresh on every CI run), install as a separate app (`com.stealthpdf.android.test`, shown as
   "StealthPDF Test") and never share data with the real app. The README says to use signed releases
   for real documents.
2. **Cache retention:** deleting or renaming a PDF removes its previews and any shared copy; placed
   signature copies are deleted once the page is saved, the signature is removed or the editor is
   closed; a startup sweep clears orphaned previews, shared copies older than 15 minutes, placed
   signatures and day-old work files. The delete message now mentions previews.
3. **Bouncy Castle:** pinned to 1.87 (bcprov, bcpkix, bcutil) through a dependency constraint.
   PdfBox-Android's encryption paths (AES-128 and AES-256 with a password, and permission-only PDFs)
   were checked against 1.87 before the change, and every Bouncy Castle class it uses exists in 1.87.
4. **Licenses:** full GPL v3, Apache 2.0 (with the PDFBox third-party texts), PDFBox NOTICE and
   Bouncy Castle texts ship in `assets/licenses/` and open from About > Licenses.
   `THIRD-PARTY-NOTICES.md` lists them.
5. **Import limits:** at most 200 items, 300 MB per file and 1 GB per share or pick, with 50 MB of
   free space kept. Copies stop at the limit whatever size the sender claims, and the user is told
   what was skipped.
6. **Gradle and Actions:** the wrapper now verifies the Gradle 8.11.1 download with
   `distributionSha256Sum`; the wrapper JAR is validated by `setup-gradle`; all actions are pinned to
   commit SHAs; Dependabot checks Gradle and Actions monthly.
7. **Checks:** lint now fails the build (`lintDebug` in CI, lint-vital on release builds); CI fails if
   the APK ever asks for any permission besides the camera; new `core` tests cover the import cap,
   file-name cleaning and the share folder's path check.

## What was checked for telemetry

- `AndroidManifest.xml` requests only `android.permission.CAMERA`; there is no `INTERNET`,
  `ACCESS_NETWORK_STATE`, storage, location, audio, contacts or notification permission.
- The merged APK manifest was checked independently: only `android.permission.CAMERA` is present.
- All app-authored Kotlin was read. There is no `HttpURLConnection`, OkHttp, Retrofit, WebView,
  `java.net` use, analytics call, crash reporter or background service/receiver.
- Only two dependencies exist: the local `:core` module and `com.tom-roush:pdfbox-android:2.0.27.0`.
  The PdfBox-Android AAR manifest declares no permissions, and its dependency tree contains no analytics
  SDK. Bouncy Castle is bundled for PDF encryption.
- The four DEX files in the CI APK contain no analytics/tracker SDK signatures and no unexpected HTTP
  endpoints. URL strings are limited to the About links and library-internal constants (PDFBox XML
  feature names, XML namespaces, a Kotlin issue link and the Bouncy Castle site).
- `AboutActivity` opens external links only from explicit button taps (`AboutActivity.kt:33-42`).
  Sharing is only started from user actions through `ShareProvider.share`.
- Backups are disabled (`android:allowBackup="false"` plus `data_extraction_rules.xml`).

The offline claim is technically accurate. To keep it true, CI should assert that `INTERNET` never appears
in the merged manifest.

## Findings

### 1. Public test signing key is committed

`app/debug.keystore` is a PKCS#12 file containing a private key, with the password hard-coded in
`app/build.gradle.kts:22-30`. The certificate is self-signed (`CN=StealthPDF Test,O=StealthPDF,C=NP`,
2048-bit RSA, valid until 2054). Debug builds and the CI artifact are signed with it
(`.github/workflows/ci.yml:60-64`).

README lines 30-32 correctly warn that anyone can sign an app with this key, but a user cannot easily
verify that a downloaded test APK came from this repository. Android treats same-package, same-certificate
installs as updates, so a malicious APK signed with the public key can replace an installed test build and
inherit its private app data. The comment at `app/build.gradle.kts:6-7` says "Nothing secret lives in this
repository"; that is misleading because the test keystore contains a private key, even though its
password is intentionally public.

Recommendation: keep the release key separate (already done), but move the test key into a GitHub Actions
secret or generate a per-run test key. If a stable test key is required for install-over updates, publish
its certificate SHA-256 in the README and prefer signed releases over debug APKs for anyone handling real
documents. Debug APKs are also `android:debuggable="true"`.

### 2. Cached sensitive data survives delete

The app keeps several useful caches, but they are not cleaned when documents or signatures are deleted:

- `PdfPages.thumbnail()` writes page 1 of every PDF to `cache/thumbs`
  (`PdfPages.kt:79-88`). Deleting a document only deletes the PDF itself (`MainActivity.kt:153-155`);
  its thumbnail stays in cache.
- `ShareProvider.share()` copies full PDFs into `cache/share` (`ShareProvider.kt:61-68`). A previous
  share is removed only when the user starts another share; otherwise the copies remain until Android
  clears the cache.
- `SignatureStore.clear()` deletes saved signatures (`Signatures.kt:33-35`), but placed signature copies
  live in `cache/work` (`PageEditActivity.kt:184-188`) and are only swept by `App.onCreate` after 24 hours
  (`App.kt:11`).

The delete dialog says "This removes it from StealthPDF", and About says files stay in the app until shared
or saved, but cached page images and full share copies contradict that expectation. The data is app-private,
so this is not cross-app exposure, but it is a retention/privacy issue for a PDF app.

Recommendation: on document delete, remove its thumbnail entries; clear `cache/share` after use or at
startup; delete placed-signature copies after the PDF has been written; add a startup sweep for `thumbs`
and `share`; update the delete wording.

### 3. Outdated Bouncy Castle 1.72

`com.tom-roush:pdfbox-android:2.0.27.0` (the latest PdfBox-Android release, January 2023) depends on
`bcprov-jdk15to18:1.72`, `bcpkix-jdk15to18:1.72` and `bcutil-jdk15to18:1.72` (`app/build.gradle.kts:90`).
The CI APK confirms the bundled provider reports `BouncyCastle Security Provider v1.72` and contains
5,437 Bouncy Castle classes.

Bouncy Castle 1.72 is affected by published issues fixed in later releases, including CVE-2024-29857
(CPU exhaustion parsing crafted EC parameters), CVE-2025-8885 (excessive allocation in
`ASN1ObjectIdentifier`) and CVE-2026-13506 (ASN.1 nesting-depth guard). The app parses untrusted PDFs
through `PDDocument.load` and uses Bouncy Castle for PDF encryption, so dependency maintenance matters
even if not every CVE is reachable from this app's call paths.

Recommendation: declare newer Bouncy Castle versions explicitly (current 1.8x) if PdfBox-Android works
with them, add a dependency constraint, and test encrypted/restricted PDFs. Also track that PdfBox-Android
has had no release since 2023. Run `./gradlew :app:dependencies` and a vulnerability scanner in CI.

### 4. License and notice texts are missing from the APK

`app/build.gradle.kts:58-66` excludes `META-INF/LICENSE*` and `META-INF/NOTICE*` from packaging. The APK
contains no license or notice assets at all, and the root `LICENSE` file is not packaged. AboutActivity
only names the licenses and links to the GPL page (`AboutActivity.kt:29-35`).

This is a compliance gap. The app is distributed under GPLv3 (GPLv3 section 4/5 requires conveying the
license), and PdfBox is Apache 2.0 (section 4 requires a copy of the license and retention of NOTICE).
Bouncy Castle's MIT-style license should also be reproduced.

Recommendation: add a `THIRD-PARTY-NOTICES` file (the desktop app already has one) and bundle the full
GPL/Apache/Bouncy Castle texts in `assets/` or a Licenses screen. Stop globally excluding license/notice
files, or include them explicitly.

### 5. Exported share target imports without limits

`MainActivity` is exported for `VIEW`, `SEND` and `SEND_MULTIPLE` (`AndroidManifest.xml:19-40`). Incoming
URIs are imported immediately in `handleIncoming` (`MainActivity.kt:202-209`) and `Imports.copyIn` copies
every URI to cache with no size or count limit (`Imports.kt:54-74`). `DocStore.copyIn` streams the whole
input; `largeHeap="true"` increases the memory ceiling.

Any app can start the exported activity with a content URI and push arbitrarily large files into
StealthPDF's storage, then trigger PdfBox/image parsing. That is a disk/memory DoS and expands the PDF
parser attack surface. The share-sheet path is user-initiated, but the exported activity itself is not
restricted to the share sheet.

Recommendation: query `OpenableColumns.SIZE`, cap per-file and total bytes (for example 100 MB / 20 files),
stream with a hard limit, and catch `OutOfMemoryError`. Consider a dedicated share activity and/or a
confirmation for externally sourced intents.

### 6. Gradle wrapper and CI pinning

`gradle/wrapper/gradle-wrapper.properties:3` points to Gradle 8.11.1, but the committed
`gradle-wrapper.jar` has SHA-256 `7d3a4ac4...`, which matches the official Gradle 8.14.1/8.14.2/8.14.3
wrapper, not 8.11.1 (`2db75c40...`). The JAR is genuine (verified against upstream Gradle), so this is a
version mismatch rather than a trojan, but the launcher is newer than the distribution it downloads and
provenance is harder to audit.

There is also no `distributionSha256Sum` in the wrapper properties. CI uses the JAR to download the
distribution. The expected checksum for 8.11.1 is
`f397b287023acdba1e9f6fc5ea72d22dd63669d59ed4a289a29b1a76eee151c6`.

Recommendation: regenerate the wrapper with 8.11.1 (or update the distribution URL to 8.14.3), add
`distributionSha256Sum`, and validate the wrapper in CI. Pin `actions/setup-java`, `gradle/actions` and
`actions/upload-artifact` to commit SHAs instead of moving `@v4` tags. Consider signing release artifacts
or enabling GitHub artifact attestations; the release currently publishes only an unsigned SHA-256 file.

### 7. Lint and tests

`app/build.gradle.kts:76-79` sets `lint { abortOnError = false; checkReleaseBuilds = false }`. CI runs
`:core:test` and `:app:assembleDebug` only (`.github/workflows/ci.yml:53-54`); there are no app unit or
instrumentation tests, no dependency/vulnerability scan, and the minified release build is only exercised
by the manual release workflow.

Recommendation: make lint fail on release builds, run `:app:lintDebug` in CI, and add focused tests for
the storage and sharing boundaries (`DocStore.cleanName`, `Imports.copyIn` limits,
`ShareProvider.fileFor` path checks, and a manifest assertion that `INTERNET` is absent). Add Dependabot
or an OSV/Gradle dependency scan.

## Notes on provenance

`git log` shows the initial implementation and follow-up CI/camera fixes authored by
`Claude <noreply@anthropic.com>` (commits `30eb68c`, `34a3da1`, `aea3769`, `66cae15`, `166aa03`,
`8d3d0dd`); the merge commit is by the repository owner. No hidden prompts, unexpected credentials,
analytics code or unexpected binaries were found. This review treats the code as AI-assisted and checks
for typical gaps; the findings above are evidence-based rather than a judgment about how the code was
produced.

## Suggested order of work

1. Replace or tightly document the public test key; prefer signed release builds for real use.
2. Fix cache retention and delete messaging.
3. Update Bouncy Castle / review PdfBox-Android maintenance.
4. Bundle GPL, Apache and Bouncy Castle license/notice texts.
5. Add import limits and manifest permission regression checks.
6. Pin the Gradle wrapper/checksum and GitHub Actions SHAs.
7. Enable lint and add app-level tests.

## Commands used for verification

```sh
unzip -l app-debug.apk
unzip -p app-debug.apk AndroidManifest.xml | strings -el | grep -i permission
strings -n 6 classes*.dex | grep -iE 'https?://|analytics|firebase|crashlytics|okhttp|retrofit'
sha256sum app/debug.keystore gradle/wrapper/gradle-wrapper.jar
```

The only permission found in the built APK was `android.permission.CAMERA`; no `INTERNET` permission or
tracker SDK signatures were present.
