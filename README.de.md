<p align="center">
  <img src="docs/icon.png" width="112" alt="App-Symbol von PDF metadata inspector">
</p>

<h1 align="center">PDF metadata inspector</h1>

<p align="center">
  <b>Metadaten von PDF-Dateien prüfen, bearbeiten und bereinigen – vollständig offline unter Android.</b><br>
  Info und XMP · C2PA / Content Credentials · Digitale Signaturen · EXIF eingebetteter Bilder
</p>

<p align="center">
  <a href="LICENSE"><img alt="License: Apache-2.0" src="https://img.shields.io/badge/License-Apache--2.0-blue"></a>
  <img alt="Android 11+" src="https://img.shields.io/badge/Android-11%2B-3DDC84">
  <a href="../../releases/latest"><img alt="Version 3.0.0" src="https://img.shields.io/badge/Version-3.0.0-success"></a>
  <img alt="Keine Internet-Berechtigung" src="https://img.shields.io/badge/Internet-not%20required-lightgrey">
</p>

<p align="center">
  <a href="README.md">English</a> ·
  <a href="README.fr.md">Français</a> ·
  <b>Deutsch</b> ·
  <a href="README.ru.md">Русский</a> ·
  <a href="README.zh.md">中文</a> ·
  <a href="README.hi.md">हिन्दी</a>
</p>

---

PDF metadata inspector zeigt alles, was eine PDF-Datei über sich verrät: wer sie mit welchem Programm wann erstellt hat, ob sie C2PA-Content-Credentials oder KI-Hinweise enthält, ob ihre digitalen Signaturen gültig sind und ob sie nach der Signierung verändert wurde, und was die EXIF-Daten der enthaltenen Fotos aussagen. Diese Metadaten lassen sich auch ändern oder entfernen. Alles geschieht auf dem Gerät; die App hat keine Internet-Berechtigung. Auf dem Handy heißt die App **PDF inspector**.

**Download:** Die APK liegt auf der [Releases-Seite](../../releases/latest). Erfordert Android 11 oder neuer.

## Bildschirmfotos

<p align="center">
  <img src="docs/screenshots/de/1_main.png" width="200" alt="Hauptbildschirm mit der Dateiliste">
  <img src="docs/screenshots/de/2_detail.png" width="200" alt="Analyse einer PDF mit C2PA und KI-Hinweisen, mit Fortschritt">
  <img src="docs/screenshots/de/3_signed.png" width="200" alt="Analyse eines signierten Vertrags">
  <img src="docs/screenshots/de/4_language.png" width="200" alt="Sprachwahl beim ersten Start">
</p>

## Was die App liest

- **Info- und XMP-Metadaten** – alle `/Info`-Schlüssel einschließlich eigener, alle XMP-Pakete und Namespaces, Bearbeitungshistorie, Quellverweise; Datumswerte als Rohwert, in UTC und Ortszeit; Abgleich von `/Info` und XMP.
- **Dokumenteigenschaften** – PDF-Version, Seiten und Seitenformate, Sprache, PDF/A-, PDF/UA- und PDF/X-Angaben, Tagging, Linearisierung, Textschicht und OCR-Hinweise, Dokument-IDs, Verschlüsselung, Revisionen, eingebettete Dateien, Formulare, JavaScript, SHA-256/512-Prüfsummen.
- **C2PA / Content Credentials** – Manifeste im Dokument, in eingebetteten Bildern, Schriften und Dateien; Claim, Aktionen, Ingredients, Datenbindung per Hash, KI-Angaben (Modell, Anbieter, Prompt – sofern vorhanden), Signatur, Zertifikatskette und Zeitstempel, geprüft mit den offiziellen C2PA-Vertrauenslisten.
- **Digitale Signaturen** – alle Signaturfelder, kryptografische Prüfung, PAdES-Stufe (B-B bis B-LTA), Signatur- und Dokumentzeitstempel, `/DSS`, **Änderungen nach der Signierung**, Zertifikate mit Gültigkeit, Schlüsselverwendung, OCSP/CRL aus den eingebetteten Daten und eIDAS-Hinweisen.
- **Bilder** – jedes eingebettete Bild mit seinen EXIF-, GPS-, IPTC- und XMP-Daten, gelesen ohne Neukodierung.
- **Dateisystem** – Name, Pfad, Größe und Datumsangaben, getrennt von den Metadaten in der PDF.

## Was die App ändern kann

Jeden Info-Schlüssel, jede XMP-Eigenschaft oder jeden Namespace, die Sprache, die PDF-Version, die Seitendrehung und die Dokument-ID ändern oder löschen; C2PA, Signaturen oder Bild-Metadaten entfernen; viele Dateien auf einmal bereinigen. Das Ergebnis ist immer eine neue Datei (`Name_bearbeitet.pdf`, `Name_bereinigt.pdf`) – das Original bleibt unberührt. Signierte Dateien lassen sich inkrementell speichern, sodass frühere Signaturen prüfbar bleiben. Eingebettete Bilder lassen sich extrahieren.

## Berichte

TXT, PDF, DOCX, XLSX, JSON, Samsung Notes (`.sdocx`) und XMP-XML; bei mehreren Dateien optional ein Sammelbericht (`.xlsx`).

## Im Alltag

- Einzelne Dateien, mehrere Dateien, ganze Ordner oder eine Markdown-Liste mit Pfaden hinzufügen; eine neue Auswahl ersetzt die Liste nie.
- Fortschritt mit Prozent, vergangener und verbleibender Zeit im Haupt- und im Detailbildschirm sowie in der Benachrichtigung. Aufträge laufen im Hintergrund weiter (innerhalb der Android-Grenze von etwa 6 Stunden).
- Schaltflächen zum Zurücksetzen aller Eingaben und zum Beenden der App.
- 11 Sprachen: Englisch, Deutsch, Mandarin, Hindi, Spanisch, Französisch, Arabisch, Bengali, Portugiesisch, Russisch und Urdu. Beim ersten Start erscheint ein Sprachwahl-Bildschirm; später lässt sich die Sprache in den Einstellungen ändern.
- Optionales Debug-Protokoll als Textdatei (erste 24 Stunden nach der Installation, danach eine einstellbare Zeit nach jedem Start oder manuell eingeschaltet); es enthält Arbeitsschritte und Fehler, niemals PDF-Inhalte.

## Datenschutz

Keine Internet-Berechtigung, kein Tracking, keine Konten. Vertrauenslisten und Bibliotheken stecken in der APK. OCSP- und CRL-Adressen werden angezeigt, aber nie abgefragt.

## Aus dem Quellcode bauen

JDK 17+, Android SDK 35. Dann:

```sh
./gradlew assembleGithubRelease
```

Zum Signieren der Release-Version den eigenen Schlüssel und eine Datei `github.properties` (`storeFile`, `storePassword`, `keyAlias`, `keyPassword`) in einen Ordner `signing/` neben `app/` legen. Ohne ihn entsteht eine unsignierte APK. Die Texte aller Sprachen werden aus `tools/strings/*.py` mit `python3 tools/gen_strings.py` erzeugt. Die Tests laufen mit `./gradlew testGithubDebugUnitTest`.

## Lizenz

PDF metadata inspector steht unter der [Apache-Lizenz 2.0](LICENSE). Fremdkomponenten: PDFBox-Android, metadata-extractor und AndroidX (Apache 2.0), Bouncy Castle (MIT-artig), Adobe XMP Core (BSD), C2PA-Vertrauenslisten (CC BY 4.0); Einzelheiten in `app/src/main/assets/licenses/THIRD_PARTY.txt`.
