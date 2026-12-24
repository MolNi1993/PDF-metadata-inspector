package app.pdfinspector.core.analysis

import com.drew.imaging.ImageMetadataReader
import com.drew.lang.ByteArrayReader
import com.drew.metadata.Directory
import com.drew.metadata.Metadata
import com.drew.metadata.exif.ExifDirectoryBase
import com.drew.metadata.exif.ExifIFD0Directory
import com.drew.metadata.exif.ExifReader
import com.drew.metadata.exif.ExifSubIFDDirectory
import com.drew.metadata.exif.ExifThumbnailDirectory
import com.drew.metadata.xmp.XmpDirectory
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSObject
import com.tom_roush.pdfbox.cos.COSString
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSStream
import app.pdfinspector.core.c2pa.Jumbf
import app.pdfinspector.core.model.Entry
import app.pdfinspector.core.model.Group
import app.pdfinspector.core.model.GroupBuilder
import app.pdfinspector.core.model.ImageRef
import app.pdfinspector.core.model.Level
import app.pdfinspector.core.model.Msg
import app.pdfinspector.core.util.Bytes
import app.pdfinspector.core.util.Dates
import app.pdfinspector.core.util.Fmt
import java.io.ByteArrayInputStream

object ImageSection {
    /** Required EXIF fields: label key → tag id (searched in IFD0, SubIFD, thumbnail IFD). */
    val FIELDS: List<Pair<String, Int>> = listOf(
        "exif_artist" to 0x013B, "exif_copyright" to 0x8298, "exif_make" to 0x010F, "exif_model" to 0x0110,
        "exif_body_serial" to 0xA431, "exif_lens_make" to 0xA433, "exif_lens_model" to 0xA434, "exif_lens_serial" to 0xA435,
        "exif_dt_original" to 0x9003, "exif_dt_digitized" to 0x9004, "exif_datetime" to 0x0132,
        "exif_offset_time" to 0x9010, "exif_offset_time_original" to 0x9011, "exif_offset_time_digitized" to 0x9012,
        "exif_software" to 0x0131, "exif_description" to 0x010E, "exif_user_comment" to 0x9286, "exif_owner" to 0xA430,
        "exif_unique_id" to 0xA420, "exif_version" to 0x9000, "exif_pixel_x" to 0xA002, "exif_pixel_y" to 0xA003,
        "exif_orientation" to 0x0112, "exif_color_space" to 0xA001, "exif_iso" to 0x8827, "exif_exposure_time" to 0x829A,
        "exif_fnumber" to 0x829D, "exif_focal_length" to 0x920A, "exif_flash" to 0x9209, "exif_white_balance" to 0xA403,
        "exif_exposure_mode" to 0xA402, "exif_maker_note" to 0x927C,
        "exif_xp_author" to 0x9C9D, "exif_xp_title" to 0x9C9B, "exif_xp_comment" to 0x9C9C, "exif_xp_keywords" to 0x9C9E, "exif_xp_subject" to 0x9C9F,
    )
    private val TAG_NAMES = mapOf(0x013B to "Artist", 0x8298 to "Copyright", 0x010F to "Make", 0x0110 to "Model", 0xA431 to "BodySerialNumber",
        0xA433 to "LensMake", 0xA434 to "LensModel", 0xA435 to "LensSerialNumber", 0x9003 to "DateTimeOriginal", 0x9004 to "DateTimeDigitized",
        0x0132 to "DateTime", 0x9010 to "OffsetTime", 0x9011 to "OffsetTimeOriginal", 0x9012 to "OffsetTimeDigitized", 0x0131 to "Software",
        0x010E to "ImageDescription", 0x9286 to "UserComment", 0xA430 to "CameraOwnerName", 0xA420 to "ImageUniqueID", 0x9000 to "ExifVersion",
        0xA002 to "PixelXDimension", 0xA003 to "PixelYDimension", 0x0112 to "Orientation", 0xA001 to "ColorSpace", 0x8827 to "ISO (PhotographicSensitivity)",
        0x829A to "ExposureTime", 0x829D to "FNumber", 0x920A to "FocalLength", 0x9209 to "Flash", 0xA403 to "WhiteBalance", 0xA402 to "ExposureMode",
        0x927C to "MakerNote", 0x9C9D to "XPAuthor", 0x9C9B to "XPTitle", 0x9C9C to "XPComment", 0x9C9E to "XPKeywords", 0x9C9F to "XPSubject")
    private val DATE_OFFSET = mapOf(0x9003 to 0x9011, 0x9004 to 0x9012, 0x0132 to 0x9010)

    data class JpegSegments(val app1Exif: Boolean, val app1Xmp: Boolean, val app13: Boolean, val app11: Boolean, val com: Boolean, val icc: Boolean, val adobe: Boolean, val jfif: Boolean) {
        val strippable get() = app1Exif || app1Xmp || app13 || com
    }

    fun jpegSegments(b: ByteArray): JpegSegments {
        var exif = false; var xmp = false; var a13 = false; var a11 = false; var com = false; var icc = false; var adobe = false; var jfif = false
        var p = 2
        while (p + 4 <= b.size) {
            if ((b[p].toInt() and 0xff) != 0xFF) { p++; continue }
            val m = b[p + 1].toInt() and 0xff
            if (m == 0xFF) { p++; continue }
            if (m == 0xD8 || m == 0x01 || m in 0xD0..0xD7) { p += 2; continue }
            if (m == 0xDA || m == 0xD9) break
            val l = Bytes.u16be(b, p + 2)
            if (l < 2 || p + 2 + l > b.size) break
            val id = String(b, p + 4, minOf(30, l - 2), Charsets.ISO_8859_1)
            when (m) {
                0xE1 -> if (id.startsWith("Exif")) exif = true else if (id.startsWith("http://ns.adobe.com/xap") || id.startsWith("http://ns.adobe.com/xmp")) xmp = true
                0xED -> a13 = true
                0xEB -> a11 = true
                0xFE -> com = true
                0xE2 -> if (id.startsWith("ICC_PROFILE")) icc = true
                0xEE -> if (id.startsWith("Adobe")) adobe = true
                0xE0 -> if (id.startsWith("JFIF")) jfif = true
            }
            p += 2 + l
        }
        return JpegSegments(exif, xmp, a13, a11, com, icc, adobe, jfif)
    }

    fun build(ctx: Ctx): List<Group> {
        val imgs = ImageWalker.collect(ctx)
        val groups = ArrayList<Group>()
        val ov = GroupBuilder(Msg("g_images_overview"))
        ov.kv("l_image_count", imgs.size.toString(), key = "XObject /Image")
        var withExif = 0; var strippable = 0
        val sumFacts = LinkedHashSet<String>()
        imgs.forEachIndexed { idx, img ->
            ctx.check()
            ctx.progress(0.82f + 0.16f * idx / maxOf(1, imgs.size), "images")
            val r = ctx.safe("Image ${img.objNum}") { imageGroup(ctx, img, sumFacts) }
            if (r != null) { groups.add(r.first); if (r.second) withExif++; if (r.third) strippable++ }
        }
        ov.kv("l_images_with_exif", withExif.toString(), level = if (withExif > 0) Level.HIGHLIGHT else Level.INFO)
        ov.kv("l_images_strippable", strippable.toString())
        if (sumFacts.isNotEmpty()) ov.kv("l_image_devices", sumFacts.joinToString(" · "), level = Level.HIGHLIGHT)
        ctx.edit = ctx.edit.copy(jpegWithMetadata = strippable)
        ctx.sum(45, Entry(label = Msg("l_image_count"), value = imgs.size.toString(), extra = listOfNotNull(if (withExif > 0) Msg("m_images_exif", withExif) else null) + sumFacts.take(5).map { Msg("m_raw", it) }))
        return listOf(ov.build()) + groups
    }

    /** Colour space as in the file; the palette of an indexed one is binary, so only its size is shown. */
    private fun colorSpace(c: COSBase): String =
        if (c !is COSArray) InfoSection.cosToString(c)
        else c.toList().map { if (it is COSObject) it.getObject() else it }.joinToString(", ", "[", "]") { if (it is COSString) "${it.bytes.size} B" else InfoSection.cosToString(it) }

    private fun imageGroup(ctx: Ctx, img: ImageWalker.Img, sumFacts: MutableSet<String>): Triple<Group, Boolean, Boolean> {
        val s: COSStream = img.stream
        val ref = "${img.objNum} ${img.gen} R"
        val g = GroupBuilder(Msg("g_image", ref, GeneralSection.ranges(img.pages.toList()).ifEmpty { "–" }))
        val w = s.getInt(COSName.WIDTH); val h = s.getInt(COSName.HEIGHT)
        val filters = try { com.tom_roush.pdfbox.pdmodel.common.PDStream(s).filters?.map { it.name } ?: emptyList() } catch (_: Exception) { emptyList() }
        g.kv("l_image_dims", "$w × $h px", key = "/Width /Height")
        g.kv("l_image_bpc", s.getInt(COSName.BITS_PER_COMPONENT).let { if (it < 0) "—" else it.toString() }, key = "/BitsPerComponent")
        g.kv("l_image_cs", s.getDictionaryObject(COSName.COLORSPACE)?.let { colorSpace(it).take(120) } ?: "—", key = "/ColorSpace")
        g.kv("l_image_filter", filters.joinToString(" → ").ifEmpty { "—" }, key = "/Filter")
        g.kv("l_image_stream_size", Fmt.group3(s.getLong(COSName.LENGTH).coerceAtLeast(0)) + " B", key = "/Length")
        if (s.getDictionaryObject(COSName.METADATA) != null) g.km("l_image_xmp", Msg("v_yes"), key = "/Metadata", extra = listOf(Msg("m_see_xmp")), level = Level.HIGHLIGHT)
        if (s.getDictionaryObject(COSName.SMASK) != null) g.km("l_image_smask", Msg("v_yes"), key = "/SMask")
        val last = filters.lastOrNull()
        val ext = when (last) { "DCTDecode", "DCT" -> "jpg"; "JPXDecode" -> "jp2"; "JBIG2Decode" -> "jb2"; else -> "png" }
        ctx.images.add(ImageRef(img.objNum, img.gen, img.pages.toList(), w, h, filters, ext))
        var hasExif = false; var strip = false
        when (last) {
            "DCTDecode", "DCT" -> {
                val raw = ImageWalker.rawBytes(img) ?: return Triple(g.build(), false, false)
                val seg = jpegSegments(raw)
                strip = seg.strippable
                g.kv("l_image_segments", listOfNotNull(if (seg.jfif) "APP0 JFIF" else null, if (seg.app1Exif) "APP1 Exif" else null, if (seg.app1Xmp) "APP1 XMP" else null,
                    if (seg.icc) "APP2 ICC" else null, if (seg.app11) "APP11 JUMBF" else null, if (seg.app13) "APP13 IPTC/Photoshop" else null,
                    if (seg.adobe) "APP14 Adobe" else null, if (seg.com) "COM" else null).joinToString(", ").ifEmpty { "—" }, key = "JPEG", mono = true)
                g.km("l_image_reencode", Msg("m_not_reencoded"), level = Level.OK)
                val md = try { ImageMetadataReader.readMetadata(ByteArrayInputStream(raw), raw.size.toLong()) } catch (e: Exception) { g.kv("l_error", e.toString(), level = Level.WARN); null }
                if (md != null) hasExif = describeMetadata(md, g, sumFacts)
            }
            "JPXDecode" -> {
                val raw = ImageWalker.rawBytes(img) ?: return Triple(g.build(), false, false)
                val md = Metadata()
                var xmpBox = false
                for (b in Jumbf.parse(raw)) {
                    if (b.type == "uuid" && b.length > b.headerLen + 16) {
                        val u = raw.copyOfRange(b.payloadStart, b.payloadStart + 16)
                        val data = raw.copyOfRange(b.payloadStart + 16, b.payloadEnd)
                        if (u.contentEquals(Jumbf.EXIF_UUID)) {
                            val off = if (data.size > 6 && String(data, 0, 4, Charsets.ISO_8859_1) == "Exif") 6 else 0
                            try { ExifReader().extract(ByteArrayReader(data, off), md) } catch (_: Exception) {}
                        }
                        if (u.contentEquals(Jumbf.XMP_UUID)) { xmpBox = true; try { com.drew.metadata.xmp.XmpReader().extract(data, md) } catch (_: Exception) {} }
                    }
                    if (b.type == "xml ") xmpBox = true
                }
                g.kv("l_image_segments", Jumbf.parse(raw).joinToString(", ") { it.type }, key = "JP2", mono = true)
                if (xmpBox) g.km("l_image_xmp", Msg("v_yes"), key = "JP2 uuid/xml")
                hasExif = describeMetadata(md, g, sumFacts)
            }
            else -> g.km("l_exif", Msg("v_exif_impossible", last ?: "raw"), level = Level.MUTED)
        }
        if (hasExif) g.level = Level.HIGHLIGHT
        return Triple(g.build(), hasExif, strip)
    }

    /** @return true when EXIF data was found. */
    private fun describeMetadata(md: Metadata, g: GroupBuilder, sumFacts: MutableSet<String>): Boolean {
        val exifDirs = md.directories.filterIsInstance<ExifDirectoryBase>()
        val ifd0 = md.getFirstDirectoryOfType(ExifIFD0Directory::class.java)
        val sub = md.getFirstDirectoryOfType(ExifSubIFDDirectory::class.java)
        val hasExif = exifDirs.isNotEmpty()
        val f = GroupBuilder(Msg("g_exif_fields"))
        if (!hasExif) f.km("l_exif", Msg("v_none"), level = Level.MUTED)
        else for ((label, tag) in FIELDS) {
            val dir: Directory? = listOfNotNull(ifd0, sub).firstOrNull { it.containsTag(tag) } ?: exifDirs.firstOrNull { it.containsTag(tag) }
            val name = TAG_NAMES[tag] ?: "0x%04X".format(tag)
            if (dir == null) { f.add(Entry(label = Msg(label), key = name, valueMsg = Msg("v_not_present"), level = Level.MUTED)); continue }
            val desc = try { dir.getDescription(tag) } catch (_: Exception) { null }
            val rawV = try { dir.getObject(tag) } catch (_: Exception) { null }
            val rawStr = when (rawV) {
                is ByteArray -> if (tag == 0x927C) "${rawV.size} B · " + Fmt.hex(rawV, 16) else Fmt.hex(rawV, 64)
                is IntArray -> rawV.joinToString(); is ShortArray -> rawV.joinToString(); is LongArray -> rawV.joinToString()
                is Array<*> -> rawV.joinToString(); else -> rawV?.toString()
            }
            if (tag in DATE_OFFSET) {
                val off = listOfNotNull(ifd0, sub).firstNotNullOfOrNull { it.getString(DATE_OFFSET.getValue(tag)) } ?: sub?.getString(0x9010)
                val p = Dates.parseExif(rawV?.toString(), off)
                if (p != null) { f.add(Entry(label = Msg(label), key = name, value = Dates.utc(p.instant), raw = rawV.toString(),
                    extra = listOfNotNull(Msg("m_local_time", Dates.local(p.instant)), if (p.offset == null) Msg("m_exif_no_offset") else Msg("m_orig_offset", p.offset.id)))); continue }
            }
            f.add(Entry(label = Msg(label), key = name, value = Fmt.oneLine(desc ?: rawStr ?: ""), raw = rawStr?.takeIf { it != desc },
                level = if (tag in setOf(0x013B, 0x8298, 0xA431, 0xA435, 0xA430, 0x9C9D)) Level.HIGHLIGHT else Level.INFO))
        }
        // thumbnail
        val thumb = md.getFirstDirectoryOfType(ExifThumbnailDirectory::class.java)
        if (thumb != null) {
            val len = thumb.getLongObject(ExifThumbnailDirectory.TAG_THUMBNAIL_LENGTH)
            f.add(Entry(label = Msg("exif_thumbnail"), key = "ThumbnailImage", value = len?.let { Fmt.group3(it) + " B" + (thumb.getLongObject(ExifThumbnailDirectory.TAG_THUMBNAIL_OFFSET)?.let { o -> " @ $o" } ?: "") }, valueMsg = if (len == null) Msg("v_not_present") else null))
        } else if (hasExif) f.add(Entry(label = Msg("exif_thumbnail"), key = "ThumbnailImage", valueMsg = Msg("v_not_present"), level = Level.MUTED))
        // MakerNote directory
        md.directories.firstOrNull { it.javaClass.simpleName.contains("Makernote") }?.let { mk -> f.rk("MakerNote", "${mk.name} · ${mk.tagCount} Tags", key = "MakerNote") }
        if (hasExif) g.group(f.build())
        listOfNotNull(ifd0?.getString(0x010F), ifd0?.getString(0x0110)).joinToString(" ").ifEmpty { null }?.let { sumFacts.add(it) }
        ifd0?.getString(0x0131)?.let { sumFacts.add(it) }

        // every directory, dynamically
        val all = GroupBuilder(Msg("g_exif_all", md.directoryCount))
        for (d in md.directories) {
            val dg = GroupBuilder(rawTitle = d.name)
            if (d is XmpDirectory) {
                d.xmpProperties.entries.take(500).forEach { (k, v) -> dg.rk(k, Fmt.oneLine(v), key = "XMP") }
            } else for (t in d.tags) {
                val v = try { t.description } catch (_: Exception) { null } ?: try { d.getObject(t.tagType)?.toString() } catch (_: Exception) { null } ?: ""
                dg.rk(t.tagName, Fmt.oneLine(v, 1500), key = "0x%04X".format(t.tagType))
            }
            if (d.hasErrors()) d.errors.forEach { dg.kv("l_error", it, level = Level.WARN) }
            all.group(dg.build())
        }
        g.group(all.build())
        return hasExif
    }
}
