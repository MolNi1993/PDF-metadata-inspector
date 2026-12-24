<p align="center">
  <img src="docs/icon.png" width="112" alt="PDF metadata inspector app icon">
</p>

<h1 align="center">PDF metadata inspector</h1>

<p align="center">
  <b>Inspect, edit and clean the metadata of PDF files – fully offline on Android.</b><br>
  Info &amp; XMP · C2PA / Content Credentials · Digital signatures · EXIF of embedded images
</p>

<p align="center">
  <a href="LICENSE"><img alt="License: Apache-2.0" src="https://img.shields.io/badge/License-Apache--2.0-blue"></a>
  <img alt="Android 11+" src="https://img.shields.io/badge/Android-11%2B-3DDC84">
  <a href="../../releases/latest"><img alt="Version 3.0.0" src="https://img.shields.io/badge/Version-3.0.0-success"></a>
  <img alt="No internet permission" src="https://img.shields.io/badge/Internet-not%20required-lightgrey">
</p>

<p align="center">
  <b>English</b> ·
  <a href="README.fr.md">Français</a> ·
  <a href="README.de.md">Deutsch</a> ·
  <a href="README.ru.md">Русский</a> ·
  <a href="README.zh.md">中文</a> ·
  <a href="README.hi.md">हिन्दी</a>
</p>

---

PDF metadata inspector shows everything a PDF file reveals about itself: who created it with which program and when, whether it carries C2PA Content Credentials or AI indications, whether its digital signatures are valid and whether it was changed after signing, and what the photos inside it say in their EXIF data. You can also change or remove that metadata. Everything happens on the device; the app has no internet permission. On your phone the app is called **PDF inspector**.

**Download:** the APK is on the [Releases page](../../releases/latest). Requires Android 11 or later.

## Screenshots

<p align="center">
  <img src="docs/screenshots/en/1_main.png" width="200" alt="Main screen with the file list">
  <img src="docs/screenshots/en/2_detail.png" width="200" alt="Analysis of a PDF with C2PA and AI indications, with progress">
  <img src="docs/screenshots/en/3_signed.png" width="200" alt="Analysis of a signed contract">
  <img src="docs/screenshots/en/4_language.png" width="200" alt="Language selection on first start">
</p>

## What it reads

- **Info and XMP metadata** – every `/Info` key including custom ones, every XMP packet and namespace, edit history, source references; dates as raw value, UTC and local time; comparison of `/Info` and XMP.
- **Document properties** – PDF version, pages and page formats, language, PDF/A, PDF/UA and PDF/X claims, tagging, linearization, text layer and OCR hints, document IDs, encryption, revisions, embedded files, forms, JavaScript, SHA-256/512 hashes.
- **C2PA / Content Credentials** – manifests in the document, in embedded images, fonts and files; claim, actions, ingredients, data hash binding, AI details (model, provider, prompt – if present), signature, certificate chain and timestamp, checked against the official C2PA trust lists.
- **Digital signatures** – all signature fields, cryptographic check, PAdES level (B-B to B-LTA), signature and document timestamps, `/DSS`, **changes after signing**, certificates with validity, key usage, OCSP/CRL from embedded data and eIDAS hints.
- **Images** – every embedded image with its EXIF, GPS, IPTC and XMP data, read without re-encoding.
- **File system** – name, path, size and dates, kept separate from the metadata inside the PDF.

## What it can change

Edit or delete any Info key, XMP property or namespace, the language, PDF version, page rotation and document ID; remove C2PA, signatures or image metadata; clean many files at once. The result is always a new file (`Name_edited.pdf`, `Name_cleaned.pdf`) – the original is never touched. Signed files can be saved incrementally so earlier signatures stay verifiable. Embedded images can be extracted.

## Reports

TXT, PDF, DOCX, XLSX, JSON, Samsung Notes (`.sdocx`) and XMP-XML; for several files optionally one collection report (`.xlsx`).

## Everyday use

- Add single files, several files, whole folders or a Markdown list of paths; new selections never replace the list.
- Progress with percentage, elapsed and remaining time on the main and the detail screen and in the notification. Jobs keep running in the background (within Android's limit of about 6 hours).
- Buttons to reset all input and to exit the app.
- 11 languages: English, German, Mandarin, Hindi, Spanish, French, Arabic, Bengali, Portuguese, Russian and Urdu. A language screen appears on the first start; you can change it later in the settings.
- Optional debug log as a text file (first 24 hours after installation, then a set time after each start, or switched on manually); it contains steps and errors, never PDF contents.

## Privacy

No internet permission, no tracking, no accounts. Trust lists and libraries are bundled in the APK. OCSP and CRL addresses are shown but never queried.

## Build from source

JDK 17+, Android SDK 35. Then:

```sh
./gradlew assembleGithubRelease
```

To sign the release build, put your key and a `github.properties` file (`storeFile`, `storePassword`, `keyAlias`, `keyPassword`) into a folder `signing/` next to `app/`. Without it the APK is built unsigned. Texts for all languages are generated from `tools/strings/*.py` with `python3 tools/gen_strings.py`. The tests run with `./gradlew testGithubDebugUnitTest`.

## License

PDF metadata inspector is licensed under the [Apache License 2.0](LICENSE). Third-party components: PDFBox-Android, metadata-extractor and AndroidX (Apache 2.0), Bouncy Castle (MIT-style), Adobe XMP Core (BSD), C2PA trust lists (CC BY 4.0); details in `app/src/main/assets/licenses/THIRD_PARTY.txt`.
