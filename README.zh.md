<p align="center">
  <img src="docs/icon.png" width="112" alt="PDF metadata inspector 应用图标">
</p>

<h1 align="center">PDF metadata inspector</h1>

<p align="center">
  <b>在 Android 上完全离线地查看、编辑和清理 PDF 文件的元数据。</b><br>
  Info 与 XMP · C2PA / Content Credentials · 数字签名 · 嵌入图像的 EXIF
</p>

<p align="center">
  <a href="LICENSE"><img alt="License: Apache-2.0" src="https://img.shields.io/badge/License-Apache--2.0-blue"></a>
  <img alt="Android 11+" src="https://img.shields.io/badge/Android-11%2B-3DDC84">
  <a href="../../releases/latest"><img alt="版本 3.0.0" src="https://img.shields.io/badge/Version-3.0.0-success"></a>
  <img alt="无需联网权限" src="https://img.shields.io/badge/Internet-not%20required-lightgrey">
</p>

<p align="center">
  <a href="README.md">English</a> ·
  <a href="README.fr.md">Français</a> ·
  <a href="README.de.md">Deutsch</a> ·
  <a href="README.ru.md">Русский</a> ·
  <b>中文</b> ·
  <a href="README.hi.md">हिन्दी</a>
</p>

---

PDF metadata inspector 会显示一个 PDF 文件透露的关于自身的一切：谁在何时用哪个程序创建了它，它是否带有 C2PA Content Credentials 或 AI 迹象，它的数字签名是否有效、签名后是否被修改过，以及其中照片的 EXIF 数据说明了什么。您也可以修改或删除这些元数据。所有处理都在设备上完成；应用没有联网权限。在手机上，该应用显示为 **PDF inspector**。

**下载：** APK 位于 [Releases 页面](../../releases/latest)。需要 Android 11 或更高版本。

## 截图

<p align="center">
  <img src="docs/screenshots/zh/1_main.png" width="200" alt="带文件列表的主界面">
  <img src="docs/screenshots/zh/2_detail.png" width="200" alt="含 C2PA 和 AI 迹象的 PDF 分析，带进度">
  <img src="docs/screenshots/zh/3_signed.png" width="200" alt="已签名合同的分析">
  <img src="docs/screenshots/zh/4_language.png" width="200" alt="首次启动时的语言选择">
</p>

## 应用读取的内容

- **Info 与 XMP 元数据** – 所有 `/Info` 键（包括自定义键）、所有 XMP 数据包和命名空间、编辑历史、来源引用；日期以原始值、UTC 和本地时间显示；比较 `/Info` 与 XMP。
- **文档属性** – PDF 版本、页数与页面格式、语言、声明的 PDF/A、PDF/UA 和 PDF/X 符合性、标签、线性化、文本层与 OCR 迹象、文档 ID、加密、修订版本、嵌入文件、表单、JavaScript、SHA-256/512 哈希。
- **C2PA / Content Credentials** – 文档中以及嵌入图像、字体和文件中的清单；声明、操作、成分、通过哈希的内容绑定、AI 信息（模型、提供商、提示词——如有）、签名、证书链和时间戳，并对照官方 C2PA 信任列表进行验证。
- **数字签名** – 所有签名字段、加密验证、PAdES 级别（B-B 到 B-LTA）、签名时间戳和文档时间戳、`/DSS`、**签名后的更改**、证书的有效期、密钥用法、来自嵌入数据的 OCSP/CRL 以及 eIDAS 迹象。
- **图像** – 每个嵌入图像的 EXIF、GPS、IPTC 和 XMP 数据，读取时不重新编码。
- **文件系统** – 名称、路径、大小和日期，与 PDF 内部的元数据分开显示。

## 应用可以修改的内容

修改或删除任意 Info 键、XMP 属性或命名空间、语言、PDF 版本、页面旋转和文档 ID；删除 C2PA、签名或图像元数据；一次清理多个文件。结果始终写入新文件（`名称_已编辑.pdf`、`名称_已清理.pdf`）——原文件绝不会被改动。已签名的文件可以增量保存，使之前的签名仍可验证。嵌入的图像可以提取出来。

## 报告

TXT、PDF、DOCX、XLSX、JSON、Samsung Notes（`.sdocx`）和 XMP-XML；多个文件时可选生成一份汇总报告（`.xlsx`）。

## 日常使用

- 添加单个文件、多个文件、整个文件夹或 Markdown 路径列表；新的选择永远不会替换现有列表。
- 主界面、详情界面和通知中都显示进度百分比、已用时间和剩余时间。任务可在后台继续运行（在 Android 约 6 小时的限制内）。
- 提供重置所有输入和退出应用的按钮。
- 11 种语言：英语、德语、中文（普通话）、印地语、西班牙语、法语、阿拉伯语、孟加拉语、葡萄牙语、俄语和乌尔都语。首次启动时会出现语言选择界面；之后可在设置中更改。
- 可选的调试日志（文本文件）：安装后最初 24 小时启用，之后在每次启动后的设定时间内启用，也可手动开启；其中记录步骤和错误，绝不包含 PDF 内容。

## 隐私

没有联网权限，没有跟踪，不需要账户。信任列表和库都已包含在 APK 中。OCSP 和 CRL 地址只会显示，绝不会被查询。

## 从源代码构建

JDK 17+，Android SDK 35。然后：

```sh
./gradlew assembleGithubRelease
```

如需为发布版本签名，请将您的密钥和 `github.properties` 文件（`storeFile`、`storePassword`、`keyAlias`、`keyPassword`）放入 `app/` 旁边的 `signing/` 文件夹。没有该文件夹时，APK 不会签名。所有语言的文本都由 `tools/strings/*.py` 通过 `python3 tools/gen_strings.py` 生成。测试通过 `./gradlew testGithubDebugUnitTest` 运行。

## 许可证

PDF metadata inspector 采用 [Apache License 2.0](LICENSE) 许可。第三方组件：PDFBox-Android、metadata-extractor 和 AndroidX（Apache 2.0）、Bouncy Castle（MIT 类许可）、Adobe XMP Core（BSD）、C2PA 信任列表（CC BY 4.0）；详见 `app/src/main/assets/licenses/THIRD_PARTY.txt`。
