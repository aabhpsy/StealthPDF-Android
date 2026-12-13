# Third-party notices

StealthPDF for Android is free software under the GNU General Public License version 3
(see `LICENSE`). It includes the following third-party software. The full license and
notice texts ship inside the app (About > Licenses) from `app/src/main/assets/licenses/`.

| Component | Version | License | Text in the app |
|-----------|---------|---------|-----------------|
| [PdfBox-Android](https://github.com/TomRoush/PdfBox-Android), a port of Apache PDFBox | 2.0.27.0 | Apache License 2.0 | `PdfBox-Android-LICENSE.txt`, `PdfBox-NOTICE.txt` |
| [Bouncy Castle](https://www.bouncycastle.org) (bcprov, bcpkix, bcutil, jdk15to18) | 1.87 | Bouncy Castle License (MIT-style) | `BouncyCastle-LICENSE.txt` |
| [Material Symbols](https://github.com/google/material-design-icons) (Rounded), the button icons in `app/src/main/res/drawable/ic_*.xml` except `ic_logo` | from the repository's `master` branch, December 2026 | Apache License 2.0 | `PdfBox-Android-LICENSE.txt` (the same Apache 2.0 text) |

The Apache PDFBox license file also carries the licenses of the font and glyph data that
PDFBox bundles (Adobe Glyph List, Zapf Dingbats Glyph List, Unicode data, TwelveMonkeys ImageIO).

The illustrations (`ill_*.xml`) are drawn for StealthPDF by `tools/illustrations.py` and are
under the app's own GPL v3 license.
