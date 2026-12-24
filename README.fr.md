<p align="center">
  <img src="docs/icon.png" width="112" alt="Icône de l’application PDF metadata inspector">
</p>

<h1 align="center">PDF metadata inspector</h1>

<p align="center">
  <b>Examiner, modifier et nettoyer les métadonnées des fichiers PDF – entièrement hors ligne sous Android.</b><br>
  Info et XMP · C2PA / Content Credentials · Signatures numériques · EXIF des images incorporées
</p>

<p align="center">
  <a href="LICENSE"><img alt="License: Apache-2.0" src="https://img.shields.io/badge/License-Apache--2.0-blue"></a>
  <img alt="Android 11+" src="https://img.shields.io/badge/Android-11%2B-3DDC84">
  <a href="../../releases/latest"><img alt="Version 3.0.0" src="https://img.shields.io/badge/Version-3.0.0-success"></a>
  <img alt="Sans autorisation Internet" src="https://img.shields.io/badge/Internet-not%20required-lightgrey">
</p>

<p align="center">
  <a href="README.md">English</a> ·
  <b>Français</b> ·
  <a href="README.de.md">Deutsch</a> ·
  <a href="README.ru.md">Русский</a> ·
  <a href="README.zh.md">中文</a> ·
  <a href="README.hi.md">हिन्दी</a>
</p>

---

PDF metadata inspector montre tout ce qu’un fichier PDF révèle sur lui-même : qui l’a créé, avec quel programme et quand, s’il contient des Content Credentials C2PA ou des indices d’IA, si ses signatures numériques sont valides et s’il a été modifié après la signature, et ce que disent les données EXIF des photos qu’il contient. Vous pouvez aussi modifier ou supprimer ces métadonnées. Tout se passe sur l’appareil ; l’application n’a pas d’autorisation Internet. Sur votre téléphone, l’application s’appelle **PDF inspector**.

**Téléchargement :** l’APK se trouve sur la [page Releases](../../releases/latest). Android 11 ou version ultérieure requis.

## Captures d’écran

<p align="center">
  <img src="docs/screenshots/fr/1_main.png" width="200" alt="Écran principal avec la liste des fichiers">
  <img src="docs/screenshots/fr/2_detail.png" width="200" alt="Analyse d’un PDF avec C2PA et indices d’IA, avec progression">
  <img src="docs/screenshots/fr/3_signed.png" width="200" alt="Analyse d’un contrat signé">
  <img src="docs/screenshots/fr/4_language.png" width="200" alt="Choix de la langue au premier démarrage">
</p>

## Ce que l’application lit

- **Métadonnées Info et XMP** – toutes les clés `/Info`, y compris personnalisées, tous les paquets et espaces de noms XMP, historique des modifications, références aux sources ; dates en valeur brute, en UTC et en heure locale ; comparaison entre `/Info` et XMP.
- **Propriétés du document** – version PDF, pages et formats de page, langue, conformités PDF/A, PDF/UA et PDF/X déclarées, balisage, linéarisation, couche texte et indices d’OCR, ID du document, chiffrement, révisions, fichiers incorporés, formulaires, JavaScript, empreintes SHA-256/512.
- **C2PA / Content Credentials** – manifestes dans le document, dans les images, polices et fichiers incorporés ; revendication, actions, ingrédients, liaison au contenu par empreinte, détails d’IA (modèle, fournisseur, prompt – s’ils sont indiqués), signature, chaîne de certificats et horodatage, vérifiés avec les listes de confiance officielles C2PA.
- **Signatures numériques** – tous les champs de signature, vérification cryptographique, niveau PAdES (B-B à B-LTA), horodatages de signature et de document, `/DSS`, **modifications après la signature**, certificats avec validité, usage de la clé, OCSP/CRL issus des données incorporées et indices eIDAS.
- **Images** – chaque image incorporée avec ses données EXIF, GPS, IPTC et XMP, lues sans réencodage.
- **Système de fichiers** – nom, chemin, taille et dates, séparés des métadonnées contenues dans le PDF.

## Ce que l’application peut modifier

Modifier ou supprimer toute clé Info, toute propriété ou tout espace de noms XMP, la langue, la version PDF, la rotation des pages et l’ID du document ; supprimer C2PA, signatures ou métadonnées d’images ; nettoyer plusieurs fichiers en une fois. Le résultat est toujours un nouveau fichier (`Nom_modifie.pdf`, `Nom_nettoye.pdf`) – l’original n’est jamais touché. Les fichiers signés peuvent être enregistrés de façon incrémentielle afin que les signatures antérieures restent vérifiables. Les images incorporées peuvent être extraites.

## Rapports

TXT, PDF, DOCX, XLSX, JSON, Samsung Notes (`.sdocx`) et XMP-XML ; pour plusieurs fichiers, en option un rapport groupé (`.xlsx`).

## Utilisation au quotidien

- Ajouter des fichiers isolés, plusieurs fichiers, des dossiers entiers ou une liste Markdown de chemins ; une nouvelle sélection ne remplace jamais la liste.
- Progression avec pourcentage, temps écoulé et temps restant sur l’écran principal, l’écran de détail et dans la notification. Les tâches continuent en arrière-plan (dans la limite d’environ 6 heures fixée par Android).
- Boutons pour réinitialiser toutes les saisies et pour quitter l’application.
- 11 langues : anglais, allemand, mandarin, hindi, espagnol, français, arabe, bengali, portugais, russe et ourdou. Un écran de choix de la langue s’affiche au premier démarrage ; vous pouvez la changer ensuite dans les paramètres.
- Journal de débogage facultatif sous forme de fichier texte (24 premières heures après l’installation, puis une durée réglable après chaque démarrage, ou activé manuellement) ; il contient les étapes et les erreurs, jamais le contenu des PDF.

## Confidentialité

Aucune autorisation Internet, aucun suivi, aucun compte. Les listes de confiance et les bibliothèques sont intégrées à l’APK. Les adresses OCSP et CRL sont affichées, mais jamais interrogées.

## Compiler depuis les sources

JDK 17+, Android SDK 35. Ensuite :

```sh
./gradlew assembleGithubRelease
```

Pour signer la version release, placez votre clé et un fichier `github.properties` (`storeFile`, `storePassword`, `keyAlias`, `keyPassword`) dans un dossier `signing/` à côté de `app/`. Sans lui, l’APK est compilé sans signature. Les textes de toutes les langues sont générés à partir de `tools/strings/*.py` avec `python3 tools/gen_strings.py`. Les tests se lancent avec `./gradlew testGithubDebugUnitTest`.

## Licence

PDF metadata inspector est distribué sous la [licence Apache 2.0](LICENSE). Composants tiers : PDFBox-Android, metadata-extractor et AndroidX (Apache 2.0), Bouncy Castle (de type MIT), Adobe XMP Core (BSD), listes de confiance C2PA (CC BY 4.0) ; détails dans `app/src/main/assets/licenses/THIRD_PARTY.txt`.
