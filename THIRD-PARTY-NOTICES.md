# Third-party notices

StealthPDF for Android is free software under the GNU General Public License version 3
(see `LICENSE`). It includes the following third-party software. The full license and
notice texts ship inside the app (About > Licenses) from `app/src/main/assets/licenses/`.

| Component | Version | License | Text in the app |
|-----------|---------|---------|-----------------|
| [PdfBox-Android](https://github.com/TomRoush/PdfBox-Android), a port of Apache PDFBox | 2.0.27.0 | Apache License 2.0 | `PdfBox-Android-LICENSE.txt`, `PdfBox-NOTICE.txt` |
| [Bouncy Castle](https://www.bouncycastle.org) (bcprov, bcpkix, bcutil, jdk15to18) | 1.87 | Bouncy Castle License (MIT-style) | `BouncyCastle-LICENSE.txt` |
| [Tesseract OCR](https://github.com/tesseract-ocr/tesseract), the offline text reader | 5.5.1 | Apache License 2.0 | `PdfBox-Android-LICENSE.txt` (the same Apache 2.0 text) |
| [Tesseract4Android](https://github.com/adaptech-cz/Tesseract4Android), the Android bindings and build files | commit `15c5347` | Apache License 2.0 | `PdfBox-Android-LICENSE.txt` (the same Apache 2.0 text) |
| [tessdata_fast](https://github.com/tesseract-ocr/tessdata_fast) English and Nepali language data | commit `8741641` | Apache License 2.0 | `PdfBox-Android-LICENSE.txt` (the same Apache 2.0 text) |
| [Leptonica](http://www.leptonica.org), image library used by Tesseract | 1.85.0 | BSD 2-clause style | `Leptonica-LICENSE.txt` |
| [libpng](http://www.libpng.org/pub/png/libpng.html) | 1.6.48 | PNG Reference Library License v2 | `libpng-LICENSE.txt` |
| [libjpeg](https://ijg.org) from the Independent JPEG Group | 9f | IJG License | `libjpeg-LICENSE.txt` |
| [Material Symbols](https://github.com/google/material-design-icons) (Rounded), the button icons in `app/src/main/res/drawable/ic_*.xml` except `ic_logo` | from the repository's `master` branch, December 2026 | Apache License 2.0 | `PdfBox-Android-LICENSE.txt` (the same Apache 2.0 text) |

The Apache PDFBox license file also carries the licenses of the font and glyph data that
PDFBox bundles (Adobe Glyph List, Zapf Dingbats Glyph List, Unicode data, TwelveMonkeys ImageIO).

The OCR engine is not stored in this repository: `tools/ocr/build.sh` fetches it at the pinned
commits above, checks the language files against fixed SHA-256 hashes, and builds it. The
searchable-text font (`app/src/main/res/raw/ocr_glyphless_font.ttf`) is the empty
"GlyphLessFont" from Tesseract, under its Apache 2.0 license. This software is based in part
on the work of the Independent JPEG Group.

The illustrations (`ill_*.xml`) are drawn for StealthPDF by `tools/illustrations.py` and are
under the app's own GPL v3 license.
