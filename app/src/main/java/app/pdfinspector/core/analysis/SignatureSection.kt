package app.pdfinspector.core.analysis

import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSObject
import com.tom_roush.pdfbox.cos.COSStream
import com.tom_roush.pdfbox.cos.COSString
import com.tom_roush.pdfbox.pdmodel.common.PDStream
import com.tom_roush.pdfbox.pdmodel.interactive.digitalsignature.PDSignature
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDSignatureField
import app.pdfinspector.core.crypto.Pki
import app.pdfinspector.core.model.Entry
import app.pdfinspector.core.model.Group
import app.pdfinspector.core.model.GroupBuilder
import app.pdfinspector.core.model.Level
import app.pdfinspector.core.model.Msg
import app.pdfinspector.core.util.Bytes
import app.pdfinspector.core.util.Dates
import app.pdfinspector.core.util.Fmt
import org.bouncycastle.asn1.ASN1ObjectIdentifier
import org.bouncycastle.asn1.ASN1Primitive
import org.bouncycastle.asn1.ASN1Sequence
import org.bouncycastle.asn1.ASN1TaggedObject
import org.bouncycastle.asn1.cms.Attribute
import org.bouncycastle.asn1.cms.CMSAttributes
import org.bouncycastle.asn1.cms.Time
import org.bouncycastle.cert.X509CertificateHolder
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.ocsp.BasicOCSPResp
import org.bouncycastle.cms.CMSProcessableByteArray
import org.bouncycastle.cms.CMSSignedData
import org.bouncycastle.cms.SignerInformation
import org.bouncycastle.cms.jcajce.JcaSimpleSignerInfoVerifierBuilder
import org.bouncycastle.tsp.TimeStampToken
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.security.cert.X509CRL
import java.security.cert.X509Certificate
import java.util.Date

object SignatureSection {
    private val OID_SIG_TST = ASN1ObjectIdentifier("1.2.840.113549.1.9.16.2.14")
    private val OID_SIGNING_CERT_V2 = ASN1ObjectIdentifier("1.2.840.113549.1.9.16.2.47")
    private val OID_SIGNING_CERT = ASN1ObjectIdentifier("1.2.840.113549.1.9.16.2.12")
    private val OID_ADBE_REV = ASN1ObjectIdentifier("1.2.840.113583.1.1.8")
    private val OID_SIG_POLICY = ASN1ObjectIdentifier("1.2.840.113549.1.9.16.2.15")
    private val OID_CMS_ALG_PROTECT = ASN1ObjectIdentifier("1.2.840.113549.1.9.52")

    private fun deref(b: COSBase?): COSBase? = if (b is COSObject) b.getObject() else b

    /** Validation material in the document security store (/DSS) and adbe-revocationInfoArchival. */
    class Material {
        val certs = ArrayList<X509Certificate>()
        val ocsps = ArrayList<BasicOCSPResp>()
        val crls = ArrayList<X509CRL>()
        val vri = HashMap<String, COSDictionary>()
    }

    private fun streams(a: COSBase?): List<ByteArray> = (deref(a) as? COSArray)?.mapNotNull { (deref(it) as? COSStream)?.let { s -> try { PDStream(s).toByteArray() } catch (_: Exception) { null } } } ?: emptyList()

    fun build(ctx: Ctx): List<Group> {
        val doc = ctx.doc
        val groups = ArrayList<Group>()
        val cat = doc.documentCatalog.cosObject
        val eofs = Rev.eofOffsets(ctx.src)

        // DSS
        val dss = deref(cat.getDictionaryObject(COSName.getPDFName("DSS"))) as? COSDictionary
        val mat = Material()
        if (dss != null) {
            streams(dss.getDictionaryObject("Certs")).forEach { Pki.cert(it)?.let(mat.certs::add) }
            streams(dss.getDictionaryObject("OCSPs")).forEach { Pki.basicOcsp(it)?.let(mat.ocsps::add) }
            streams(dss.getDictionaryObject("CRLs")).forEach { Pki.crl(it)?.let(mat.crls::add) }
            (deref(dss.getDictionaryObject("VRI")) as? COSDictionary)?.let { v -> v.keySet().forEach { k -> (deref(v.getDictionaryObject(k)) as? COSDictionary)?.let { mat.vri[k.name.uppercase()] = it } } }
        }

        // signature fields (incl. unsigned ones)
        data class SigItem(val field: PDSignatureField?, val sig: PDSignature?, val dict: COSDictionary?)
        val items = ArrayList<SigItem>()
        val acro = doc.documentCatalog.acroForm
        try {
            acro?.fieldTree?.forEach { f -> if (f is PDSignatureField) items.add(SigItem(f, f.signature, f.signature?.cosObject)) }
        } catch (_: Exception) {}
        val known = items.mapNotNull { it.dict }.toHashSet()
        try { doc.signatureDictionaries.filter { it.cosObject !in known }.forEach { items.add(SigItem(null, it, it.cosObject)) } } catch (_: Exception) {}
        val signed = items.filter { it.sig != null }

        val ov = GroupBuilder(Msg("g_sig_overview"))
        ov.km("l_sig_present", Msg(if (signed.isNotEmpty()) "v_yes" else "v_no"), key = "/Sig", level = if (signed.isNotEmpty()) Level.HIGHLIGHT else Level.INFO)
        ov.kv("l_sig_fields", items.size.toString(), key = "/FT /Sig")
        ov.kv("l_sig_count", signed.size.toString())
        val perms = deref(cat.getDictionaryObject(COSName.PERMS)) as? COSDictionary
        val docMdpSig = perms?.let { deref(it.getDictionaryObject(COSName.getPDFName("DocMDP"))) as? COSDictionary }
        ov.km("l_certifying", Msg(if (docMdpSig != null) "v_yes" else "v_no"), key = "/Perms /DocMDP")
        perms?.getDictionaryObject(COSName.getPDFName("UR3"))?.let { ov.km("l_ur3", Msg("v_yes"), key = "/Perms /UR3") }
        if (dss != null) {
            ov.kv("l_dss", "Certs ${mat.certs.size} · OCSPs ${mat.ocsps.size} · CRLs ${mat.crls.size} · VRI ${mat.vri.size}", key = "/DSS", level = Level.HIGHLIGHT)
        } else ov.km("l_dss", Msg("v_not_present"), key = "/DSS")
        acro?.cosObject?.getInt(COSName.getPDFName("SigFlags"), 0)?.takeIf { it != 0 }?.let { ov.kv("l_sigflags", it.toString() + listOfNotNull(if (it and 1 != 0) "SignaturesExist" else null, if (it and 2 != 0) "AppendOnly" else null).joinToString(", ", " (", ")"), key = "/SigFlags") }
        groups.add(ov.build())
        ctx.edit = ctx.edit.copy(signatureCount = signed.size)
        val sumParts = ArrayList<String>()

        // ordered by ByteRange end (revision)
        val sorted = signed.sortedBy { it.sig!!.byteRange?.let { r -> if (r.size == 4) r[2].toLong() + r[3] else 0L } ?: 0L }
        val docTsAfterDss = ArrayList<Long>()
        val dssOffset = findDssRevision(ctx, eofs)
        sorted.forEachIndexed { idx, it ->
            ctx.check()
            val g = ctx.safe("Signature ${idx + 1}") { signatureGroup(ctx, idx + 1, it.field, it.sig!!, mat, eofs, dssOffset, docTsAfterDss) }
            if (g != null) { groups.add(g.first); sumParts.add(g.second) }
        }
        items.filter { it.sig == null }.forEach { f ->
            groups.add(GroupBuilder(Msg("g_sig_unsigned", f.field?.fullyQualifiedName ?: "?")).apply { km("l_status", Msg("v_unsigned_field"), level = Level.MUTED); widget(ctx, f.field, this) }.build())
        }
        if (dss != null) groups.add(dssGroup(mat))
        if (signed.isNotEmpty()) ctx.sum(30, Entry(label = Msg("l_sig_count"), value = signed.size.toString(), extra = sumParts.map { Msg("m_raw", it) }, level = Level.HIGHLIGHT))
        else ctx.sum(30, Entry(label = Msg("l_sig_present"), valueMsg = Msg("v_no")))
        return groups
    }

    /** Offset (revision end) at which /DSS first appears, best effort. */
    private fun findDssRevision(ctx: Ctx, eofs: List<Long>): Long? {
        val pat = "/DSS".toByteArray()
        var prev = 0L
        for (e in eofs) {
            var found = false
            ctx.src.feed(prev, e) { b, o, n -> if (!found && Bytes.indexOf(b, pat, o, o + n) >= 0) found = true }
            if (found) return e
            prev = e
        }
        return null
    }

    private fun widget(ctx: Ctx, field: PDSignatureField?, g: GroupBuilder) {
        val w = field?.widgets?.firstOrNull() ?: return
        val r = w.rectangle
        val visible = r != null && r.width > 0.5f && r.height > 0.5f && !w.isHidden && !w.isNoView
        var page = w.page?.let { p -> ctx.doc.pages.indexOf(p) + 1 } ?: 0
        if (page <= 0) ctx.doc.pages.forEachIndexed { i, p -> try { if (p.annotations.any { a -> a.cosObject == w.cosObject }) page = i + 1 } catch (_: Exception) {} }
        val onPage = if (page > 0) listOf(Msg("m_on_page", page)) else emptyList()
        if (visible) g.kv("l_sig_visible", "[${Fmt.pt(r.lowerLeftX)}, ${Fmt.pt(r.lowerLeftY)}, ${Fmt.pt(r.upperRightX)}, ${Fmt.pt(r.upperRightY)}] pt · ${Fmt.mm(r.width)} × ${Fmt.mm(r.height)} mm", key = "/Rect", level = Level.HIGHLIGHT, extra = onPage)
        else g.km("l_sig_invisible", Msg("v_yes"), key = "/Rect [0 0 0 0]", extra = onPage)
        (deref(field.cosObject.getDictionaryObject(COSName.getPDFName("Lock"))) as? COSDictionary)?.let { l ->
            g.kv("l_fieldmdp", "Lock: /Action /${l.getNameAsString(COSName.getPDFName("Action"))} " + (l.getDictionaryObject(COSName.getPDFName("Fields"))?.let { InfoSection.cosToString(it) } ?: ""), key = "/Lock (FieldMDP)")
        }
        field.cosObject.getDictionaryObject(COSName.getPDFName("SV"))?.let { g.kv("l_seed_value", InfoSection.cosToString(it), key = "/SV", mono = true) }
    }

    private fun signatureGroup(ctx: Ctx, n: Int, field: PDSignatureField?, sig: PDSignature, mat: Material, eofs: List<Long>, dssRev: Long?, docTs: MutableList<Long>): Pair<Group, String> {
        val d = sig.cosObject
        val isDocTs = d.getNameAsString(COSName.TYPE) == "DocTimeStamp" || sig.subFilter == "ETSI.RFC3161"
        val g = GroupBuilder(Msg(if (isDocTs) "g_doc_timestamp" else "g_signature", n, field?.fullyQualifiedName ?: field?.partialName ?: "?"))
        g.kv("l_sig_field_name", field?.partialName ?: "—", key = "/T")
        field?.fullyQualifiedName?.takeIf { it != field.partialName }?.let { g.rk("FQN", it) }
        sig.name?.let { g.kv("l_sig_name", it, key = "/Name") }
        val m = d.getString(COSName.M)
        if (m != null) g.add(InfoSection.dateEntry("l_sig_date", null, "/M", m, null))
        sig.reason?.let { g.kv("l_sig_reason", it, key = "/Reason") }
        sig.location?.let { g.kv("l_sig_location", it, key = "/Location") }
        sig.contactInfo?.let { g.kv("l_sig_contact", it, key = "/ContactInfo") }
        g.kv("l_sig_filter", sig.filter ?: "—", key = "/Filter")
        g.kv("l_sig_subfilter", sig.subFilter ?: "—", key = "/SubFilter")
        (deref(d.getDictionaryObject(COSName.getPDFName("Prop_Build"))) as? COSDictionary)?.let { pb ->
            val app = (deref(pb.getDictionaryObject(COSName.getPDFName("App"))) as? COSDictionary)?.getNameAsString(COSName.NAME)
                ?: (deref(pb.getDictionaryObject(COSName.getPDFName("App"))) as? COSDictionary)?.getString(COSName.NAME)
            g.kv("l_sig_prop_build", (app?.let { "$it · " } ?: "") + InfoSection.cosToString(pb), key = "/Prop_Build", mono = true)
        }
        val br = sig.byteRange
        val fileSize = ctx.src.size
        val contents = (d.getDictionaryObject(COSName.CONTENTS) as? COSString)?.bytes ?: ByteArray(0)
        val cmsLen = derLength(contents)
        val cms = if (cmsLen in 1..contents.size) contents.copyOf(cmsLen) else contents
        g.kv("l_sig_contents", "${Fmt.group3(cmsLen.toLong())} B / ${Fmt.group3(contents.size.toLong())} B · " + Fmt.hex(cms, 24), key = "/Contents", mono = true)

        var coverMsg = Msg("v_unknown"); var coverLevel = Level.WARN
        var signed: RangeContent? = null
        var coverEnd = 0L
        if (br != null && br.size == 4) {
            g.kv("l_sig_byterange", "[${br[0]} ${br[1]} ${br[2]} ${br[3]}]", key = "/ByteRange", mono = true)
            coverEnd = br[2].toLong() + br[3]
            val gapOk = br[0] == 0
            if (br[0] >= 0 && br[1] >= 0 && br[2] >= 0 && br[3] >= 0 && br[2].toLong() + br[3] <= fileSize)
                signed = RangeContent(ctx.src, listOf(br[0].toLong() to br[0].toLong() + br[1], br[2].toLong() to br[2].toLong() + br[3]))
            val after = fileSize - coverEnd
            when {
                !gapOk -> { coverMsg = Msg("v_cover_gap"); coverLevel = Level.ERROR }
                after == 0L -> { coverMsg = Msg("v_cover_full"); coverLevel = Level.OK }
                after > 0 -> {
                    val later = eofs.count { it > coverEnd + 2 }
                    coverMsg = Msg("v_cover_partial", Fmt.group3(after), later); coverLevel = Level.HIGHLIGHT
                }
                else -> { coverMsg = Msg("v_cover_beyond"); coverLevel = Level.ERROR }
            }
            g.km("l_sig_changes_after", coverMsg, level = coverLevel, extra = if (after > 0) changesAfter(ctx, coverEnd) else emptyList())
        }
        widget(ctx, field, g)
        // DocMDP / FieldMDP transform parameters
        (deref(d.getDictionaryObject(COSName.getPDFName("Reference"))) as? COSArray)?.forEach { r ->
            val rd = deref(r) as? COSDictionary ?: return@forEach
            val method = rd.getNameAsString(COSName.getPDFName("TransformMethod"))
            val tp = deref(rd.getDictionaryObject(COSName.getPDFName("TransformParams"))) as? COSDictionary
            when (method) {
                "DocMDP" -> {
                    val p = tp?.getInt(COSName.P, 2) ?: 2
                    g.km("l_docmdp", Msg("v_docmdp_$p"), key = "/DocMDP /P $p", level = Level.HIGHLIGHT)
                    g.km("l_transform_params", Msg("v_docmdp_$p"), key = "/TransformParams")
                }
                "FieldMDP" -> g.kv("l_fieldmdp", "/Action /${tp?.getNameAsString(COSName.getPDFName("Action"))} " + (tp?.getDictionaryObject(COSName.getPDFName("Fields"))?.let { InfoSection.cosToString(it) } ?: ""), key = "/FieldMDP")
                "UR", "UR3" -> g.kv("l_transform_params", "UR3 " + (tp?.let { InfoSection.cosToString(it) } ?: ""), key = "/UR3")
                else -> g.rk("/Reference", method ?: "?")
            }
        }

        // CMS / timestamp verification
        var summary = (field?.partialName ?: "#$n")
        if (isDocTs) {
            docTs.add(coverEnd)
            val r = timestamp(ctx, cms, signed?.let { sc -> { alg: String -> sc.digest(alg) } }, g, "docts", mat)
            val lta = dssRev != null && coverEnd >= dssRev
            g.km("l_sig_standard", Msg(if (lta) "v_std_lta_doc_ts" else "v_std_doc_ts"), key = "ETSI.RFC3161 / RFC 3161")
            summary += " · DocTimeStamp " + (r ?: "")
            return g.build() to summary
        }
        if (sig.subFilter == "adbe.x509.rsa_sha1") {
            g.km("l_sig_standard", Msg("v_std_x509_rsa"), key = "adbe.x509.rsa_sha1")
            (d.getDictionaryObject(COSName.CERT) as? COSString)?.bytes?.let { Pki.cert(it) }?.let { g.group(Pki.describe(it, "g_signer_cert", 0)) }
            return g.build() to summary
        }
        val cmsData = try { CMSSignedData(cms) } catch (e: Exception) { g.kv("l_error", "CMS: $e", level = Level.ERROR); return g.build() to summary }
        val certs = cmsData.certificates.getMatches(null).mapNotNull { h -> try { JcaX509CertificateConverter().setProvider(Pki.BC).getCertificate(h) } catch (_: Exception) { null } }
        val signer: SignerInformation = cmsData.signerInfos.signers.firstOrNull() ?: run { g.kv("l_error", "no SignerInfo", level = Level.ERROR); return g.build() to summary }
        val signerCert = cmsData.certificates.getMatches(sel(signer.sid)).firstOrNull()?.let { JcaX509CertificateConverter().setProvider(Pki.BC).getCertificate(it) }
        val sAttrs = signer.signedAttributes
        val uAttrs = signer.unsignedAttributes
        g.kv("l_sig_digest", Pki.oidName(signer.digestAlgOID), key = "digestAlgorithm")
        g.kv("l_sig_alg", Pki.oidName(signer.encryptionAlgOID), key = "signatureAlgorithm")

        // cryptographic verification
        var valid = false
        var verifyErr: String? = null
        try {
            if (signerCert != null) {
                val ver = JcaSimpleSignerInfoVerifierBuilder().setProvider(Pki.BC).build(signerCert)
                if (sig.subFilter == "adbe.pkcs7.sha1") {
                    // encapsulated content = SHA-1 of the signed bytes
                    val content = cmsData.signedContent?.content as? ByteArray
                    val sha1 = signed?.digest("SHA-1")
                    valid = signer.verify(ver) && content != null && sha1 != null && content.contentEquals(sha1)
                } else if (signed != null) {
                    val detached = CMSSignedData(signed, cms)
                    val s2 = detached.signerInfos.signers.first()
                    valid = s2.verify(ver)
                }
            }
        } catch (e: Exception) { verifyErr = e.message ?: e.toString() }
        g.km("l_sig_crypto", Msg(if (valid) "v_sig_valid" else "v_sig_invalid"), level = if (valid) Level.OK else Level.ERROR, extra = listOfNotNull(verifyErr?.let { Msg("m_raw", it) }))
        summary += if (valid) " · ✓" else " · ✗"

        // signed attributes
        val signingTime = sAttrs?.get(CMSAttributes.signingTime)?.let { a -> try { Time.getInstance(a.attrValues.getObjectAt(0)).date } catch (_: Exception) { null } }
        signingTime?.let { g.kv("l_sig_signing_time", Dates.utc(it.toInstant()), key = "signingTime (CMS)", raw = Dates.local(it.toInstant())) }
        val hasSigningCertV2 = sAttrs?.get(OID_SIGNING_CERT_V2) != null || sAttrs?.get(OID_SIGNING_CERT) != null
        val policy = sAttrs?.get(OID_SIG_POLICY) != null
        g.kv("l_sig_signed_attrs", sAttrs?.toASN1Structure()?.attributes?.joinToString(", ") { attrName(it.attrType.id) } ?: "—", mono = true)
        uAttrs?.toASN1Structure()?.attributes?.takeIf { it.isNotEmpty() }?.let { g.kv("l_sig_unsigned_attrs", it.joinToString(", ") { a -> attrName(a.attrType.id) }, mono = true) }

        // revocation info archival (Adobe)
        sAttrs?.get(OID_ADBE_REV)?.let { a -> readAdbeRevocation(a, mat) }

        // signature timestamp
        var tsTime: Date? = null
        val tstAttr: Attribute? = uAttrs?.get(OID_SIG_TST)
        if (tstAttr != null) {
            val tg = GroupBuilder(Msg("g_sig_timestamp"))
            val der = tstAttr.attrValues.getObjectAt(0).toASN1Primitive().encoded
            tsTime = timestampTime(der)
            val sigValue = signer.signature
            timestamp(ctx, der, { alg: String -> MessageDigest.getInstance(alg).digest(sigValue) }, tg, "sigts", mat)
            g.group(tg.build())
        }

        // PAdES level
        val dssCovers = signerCert != null && (mat.ocsps.isNotEmpty() || mat.crls.isNotEmpty())
        val hasDss = dssRev != null && dssRev > coverEnd
        val ltaTs = docTs.isNotEmpty() || ctx.doc.signatureDictionaries.any { (it.cosObject.getNameAsString(COSName.TYPE) == "DocTimeStamp" || it.subFilter == "ETSI.RFC3161") && (it.byteRange?.let { r -> r[2].toLong() + r[3] } ?: 0L) >= (dssRev ?: Long.MAX_VALUE) }
        val std = when (sig.subFilter) {
            "ETSI.CAdES.detached" -> when {
                hasDss && dssCovers && ltaTs -> "v_std_pades_lta"
                hasDss && dssCovers -> "v_std_pades_lt"
                tstAttr != null -> "v_std_pades_t"
                hasSigningCertV2 -> "v_std_pades_b"
                else -> "v_std_cades"
            }
            "adbe.pkcs7.detached" -> if (tstAttr != null) "v_std_pkcs7_ts" else "v_std_pkcs7"
            "adbe.pkcs7.sha1" -> "v_std_pkcs7_sha1"
            else -> "v_unknown"
        }
        g.km("l_sig_standard", Msg(std), key = sig.subFilter, level = Level.HIGHLIGHT,
            extra = listOfNotNull(if (hasSigningCertV2) Msg("m_cades_attr") else null, if (policy) Msg("m_sig_policy") else null))
        summary += " · " + std.removePrefix("v_std_").uppercase().replace('_', '-')

        // certificates, chain, trust, revocation
        if (signerCert != null) {
            val pool = certs + mat.certs
            val chain = Pki.buildChain(signerCert, pool, anchors(ctx))
            val at = tsTime ?: signingTime ?: sig.signDate?.time ?: Date()
            g.km("l_cert_valid_at_signing", Msg(if (Pki.validAt(signerCert, at)) "v_yes" else "v_no"), level = if (Pki.validAt(signerCert, at)) Level.OK else Level.WARN,
                extra = listOf(Msg("m_reference_time", Dates.utc(at.toInstant()))))
            g.km("l_trust", when (chain.trust) { Pki.Trust.TRUSTED -> Msg("v_trusted_list", chain.anchorList ?: ""); Pki.Trust.SELF_SIGNED -> Msg("v_self_signed"); else -> Msg("v_untrusted_offline") },
                level = if (chain.trust == Pki.Trust.TRUSTED) Level.OK else Level.WARN)
            // revocation (embedded only – offline)
            val issuer = chain.chain.getOrNull(1)
            val rev = revocation(signerCert, issuer, mat)
            if (rev.isEmpty()) {
                g.km("l_ocsp_status", Msg("v_rev_none_embedded"), level = Level.MUTED, extra = Pki.ocspUrls(signerCert).map { Msg("m_url_not_queried", it) })
                g.km("l_crl_status", Msg("v_rev_none_embedded"), level = Level.MUTED, extra = Pki.crlUrls(signerCert).map { Msg("m_url_not_queried", it) })
            } else rev.forEach { r -> g.kv(if (r.source == "OCSP") "l_ocsp_status" else "l_crl_status", "${r.status} · ${r.detail}", level = r.level) }
            val e = Pki.eidas(signerCert)
            g.km("l_eidas", when {
                e.qcCompliance && e.qscd -> Msg("v_eidas_qes_hint", eidasParts(e))
                e.qcCompliance -> Msg("v_eidas_qc_hint", eidasParts(e))
                e.any -> Msg("v_eidas_partial", eidasParts(e))
                else -> Msg("v_eidas_none")
            }, level = if (e.qcCompliance) Level.HIGHLIGHT else Level.INFO, extra = listOf(Msg("m_eidas_offline")))
            g.kv("l_cert_chain", chain.chain.joinToString("\n← ") { Pki.commonName(it) }, mono = true)
            chain.chain.forEachIndexed { i, c ->
                g.group(Pki.describe(c, if (i == 0) "g_signer_cert" else "g_chain_cert", i) {
                    if (i > 0 && !Pki.isSelfSigned(c)) revocation(c, chain.chain.getOrNull(i + 1), mat).forEach { r -> kv(if (r.source == "OCSP") "l_ocsp_status" else "l_crl_status", "${r.status} · ${r.detail}", level = r.level) }
                })
            }
            summary = Pki.commonName(signerCert) + " · " + summary
            // VRI for this signature
            // The key is the hash of /Contents; some programs hash it without the padding at the end
            listOf(contents, cms).map { Fmt.hex(MessageDigest.getInstance("SHA-1").digest(it)).uppercase() }.firstOrNull { it in mat.vri }?.let { key ->
                g.kv("l_vri", "/VRI/$key: " + mat.vri.getValue(key).keySet().joinToString(" ") { "/" + it.name }, key = "/VRI", mono = true, level = Level.HIGHLIGHT)
            }
        }
        return g.build() to summary
    }

    private fun changesAfter(ctx: Ctx, from: Long): List<Msg> {
        val tail = ByteArrayOutputStream()
        val max = 8L * 1024 * 1024
        ctx.src.feed(from, minOf(ctx.src.size, from + max)) { b, o, n -> tail.write(b, o, n) }
        val t = String(tail.toByteArray(), Charsets.ISO_8859_1)
        val r = ArrayList<Msg>()
        val markers = listOf("/DSS" to "DSS", "/DocTimeStamp" to "DocTimeStamp", "/Type /Sig" to "Sig", "/Type/Sig" to "Sig", "/Annot" to "Annotation", "/Widget" to "Widget",
            "/AcroForm" to "AcroForm", "/Metadata" to "Metadata", "/Info" to "Info", "/Page" to "Page", "/XObject" to "XObject", "/Font" to "Font", "/ObjStm" to "ObjStm")
        val found = markers.filter { t.contains(it.first) }.map { it.second }.distinct()
        val objs = Regex("(\\d+)\\s+(\\d+)\\s+obj").findAll(t).count()
        r.add(Msg("m_changes_after", objs, found.joinToString(", ").ifEmpty { "—" }))
        return r
    }

    private fun attrName(oid: String) = when (oid) {
        "1.2.840.113549.1.9.3" -> "contentType"; "1.2.840.113549.1.9.4" -> "messageDigest"; "1.2.840.113549.1.9.5" -> "signingTime"
        "1.2.840.113549.1.9.16.2.47" -> "signingCertificateV2"; "1.2.840.113549.1.9.16.2.12" -> "signingCertificate"
        "1.2.840.113583.1.1.8" -> "adbe-revocationInfoArchival"; "1.2.840.113549.1.9.16.2.15" -> "signaturePolicyIdentifier"
        "1.2.840.113549.1.9.16.2.14" -> "signatureTimeStampToken"; "1.2.840.113549.1.9.52" -> "cmsAlgorithmProtect"
        "1.2.840.113549.1.9.16.2.20" -> "contentTimeStamp"; "1.2.840.113549.1.9.16.2.21" -> "certificateRefs"
        "1.2.840.113549.1.9.16.2.22" -> "revocationRefs"; "1.2.840.113549.1.9.16.2.23" -> "certValues"; "1.2.840.113549.1.9.16.2.24" -> "revocationValues"
        "1.2.840.113549.1.9.16.2.25" -> "escTimeStamp"; "0.4.0.1733.2.4" -> "signerAttributesV2"; "0.4.0.1733.2.5" -> "claimedSAML"
        "1.2.840.113549.1.9.16.2.39" -> "signerAttributes"; "1.2.840.113549.1.9.16.2.16" -> "commitmentType"
        else -> oid
    }

    private fun readAdbeRevocation(a: Attribute, mat: Material) {
        try {
            val seq = ASN1Sequence.getInstance(a.attrValues.getObjectAt(0))
            for (e in seq) {
                val t = e as? ASN1TaggedObject ?: continue
                val inner = ASN1Sequence.getInstance(t.baseObject)
                when (t.tagNo) {
                    0 -> inner.forEach { c -> Pki.crl(c.toASN1Primitive().encoded)?.let(mat.crls::add) }
                    1 -> inner.forEach { o -> Pki.basicOcsp(o.toASN1Primitive().encoded)?.let(mat.ocsps::add) }
                }
            }
        } catch (_: Exception) {}
    }

    private fun revocation(cert: X509Certificate, issuer: X509Certificate?, mat: Material): List<Pki.RevStatus> {
        val r = ArrayList<Pki.RevStatus>()
        mat.ocsps.forEach { Pki.ocspStatus(it, cert, issuer)?.let(r::add) }
        mat.crls.forEach { Pki.crlStatus(it, cert, issuer)?.let(r::add) }
        return r.distinctBy { it.source + it.status + it.detail }
    }

    private fun timestampTime(der: ByteArray): Date? = try { TimeStampToken(CMSSignedData(der)).timeStampInfo.genTime } catch (_: Exception) { null }

    /** @param imprintOf hash (by algorithm name) of the data the message imprint must match (signature value or signed bytes). */
    private fun timestamp(ctx: Ctx, der: ByteArray, imprintOf: ((String) -> ByteArray)?, g: GroupBuilder, kind: String, mat: Material): String? {
        return try {
            val tok = TimeStampToken(CMSSignedData(der))
            val info = tok.timeStampInfo
            g.kv("l_ts_time", Dates.utc(info.genTime.toInstant()), raw = Dates.local(info.genTime.toInstant()), key = "genTime", level = Level.HIGHLIGHT)
            g.kv("l_ts_policy", info.policy.id, key = "policy")
            g.kv("l_ts_serial", Pki.bigHex(info.serialNumber), key = "serialNumber", mono = true)
            g.kv("l_ts_hash", Pki.digestName(info.messageImprintAlgOID.id), key = "messageImprint")
            info.tsa?.let { g.kv("l_ts_tsa", it.toString(), key = "tsa") }
            val imprintOk = imprintOf?.let { try { it(Pki.digestName(info.messageImprintAlgOID.id)).contentEquals(info.messageImprintDigest) } catch (_: Exception) { false } }
            val tsCert = tok.certificates.getMatches(sel(tok.sid)).firstOrNull()?.let { JcaX509CertificateConverter().setProvider(Pki.BC).getCertificate(it) }
                ?: mat.certs.firstOrNull { c -> tok.sid.match(X509CertificateHolder(c.encoded)) }
            val sigOk = tsCert?.let { try { tok.validate(JcaSimpleSignerInfoVerifierBuilder().setProvider(Pki.BC).build(it)); true } catch (_: Exception) { false } }
            g.km("l_ts_check", Msg(if (imprintOk == true && sigOk == true) "v_ts_valid" else "v_ts_partial", mark(imprintOk), mark(sigOk)),
                level = if (imprintOk == true && sigOk == true) Level.OK else Level.WARN, key = "RFC 3161")
            if (tsCert != null) {
                val pool = tok.certificates.getMatches(null).mapNotNull { h -> try { JcaX509CertificateConverter().setProvider(Pki.BC).getCertificate(h) } catch (_: Exception) { null } } + mat.certs
                val chain = Pki.buildChain(tsCert, pool, anchors(ctx))
                g.km("l_trust", when (chain.trust) { Pki.Trust.TRUSTED -> Msg("v_trusted_list", chain.anchorList ?: ""); Pki.Trust.SELF_SIGNED -> Msg("v_self_signed"); else -> Msg("v_untrusted_offline") },
                    level = if (chain.trust == Pki.Trust.TRUSTED) Level.OK else Level.WARN)
                g.group(Pki.describe(tsCert, "g_tsa_cert"))
            }
            Dates.utc(info.genTime.toInstant())
        } catch (e: Exception) {
            g.kv("l_error", "RFC 3161: $e", level = Level.ERROR); null
        }
    }

    private fun eidasParts(e: Pki.EidasHints) = listOfNotNull(if (e.qcCompliance) "QcCompliance" else null, if (e.qscd) "QSCD" else null,
        e.types.takeIf { it.isNotEmpty() }?.joinToString("/"), e.policies.takeIf { it.isNotEmpty() }?.joinToString("/")).joinToString(" · ")

    private fun mark(b: Boolean?) = when (b) { true -> "✓"; false -> "✗"; null -> "–" }

    private fun anchors(ctx: Ctx): Map<String, List<X509Certificate>> {
        val t = ctx.trust ?: return emptyMap()
        return linkedMapOf("Android" to t.anchors("system"), "C2PA TSA" to t.anchors("c2pa-tsa"))
    }

    private fun dssGroup(mat: Material): Group {
        val g = GroupBuilder(Msg("g_dss"))
        mat.certs.forEach { c -> g.rk("Cert", Pki.commonName(c) + " · " + Fmt.hex(Pki.sha256(c.encoded), 8), mono = true) }
        mat.ocsps.forEach { o -> g.rk("OCSP", "producedAt " + Dates.utcMillis(o.producedAt.time) + " · " + o.responses.size + " response(s)", mono = true) }
        mat.crls.forEach { c -> g.rk("CRL", c.issuerX500Principal.name + " · thisUpdate " + Dates.utcMillis(c.thisUpdate.time) + " · " + (c.revokedCertificates?.size ?: 0) + " revoked", mono = true) }
        mat.vri.forEach { (k, v) -> g.rk("VRI", "$k: " + v.keySet().joinToString(" ") { "/" + it.name } + (v.getDictionaryObject(COSName.getPDFName("TU"))?.let { " TU=" + InfoSection.cosToString(it) } ?: ""), mono = true) }
        return g.build()
    }

    /** The same for an object of indefinite length (BER), which ends with an end mark. */
    private fun berLength(b: ByteArray): Int = try {
        val source = b.inputStream()
        org.bouncycastle.asn1.ASN1InputStream(source).readObject()
        b.size - source.available()
    } catch (_: Exception) { b.size }

    /** Length of the DER object at the start of [b] (to strip /Contents zero padding). */
    fun derLength(b: ByteArray): Int {
        if (b.size < 2) return b.size
        var p = 1
        val first = b[p++].toInt() and 0xff
        if (first < 0x80) return minOf(b.size, 2 + first)
        val n = first and 0x7f
        if (n == 0) return berLength(b)
        if (n > 4 || p + n > b.size) return b.size
        var len = 0
        repeat(n) { len = (len shl 8) or (b[p++].toInt() and 0xff) }
        return minOf(b.size, p + len)
    }

    @Suppress("unused") private val unusedRefs = listOf(ASN1Primitive::class, OID_CMS_ALG_PROTECT)
}

@Suppress("UNCHECKED_CAST")
private fun sel(s: org.bouncycastle.cms.SignerId): org.bouncycastle.util.Selector<org.bouncycastle.cert.X509CertificateHolder> =
    s as org.bouncycastle.util.Selector<org.bouncycastle.cert.X509CertificateHolder>

/** Signed byte ranges streamed from the file (no full copy in memory). */
class RangeContent(private val src: app.pdfinspector.core.util.ByteSource, private val ranges: List<Pair<Long, Long>>) : org.bouncycastle.cms.CMSTypedData {
    override fun getContentType(): ASN1ObjectIdentifier = org.bouncycastle.asn1.cms.CMSObjectIdentifiers.data
    override fun write(out: java.io.OutputStream) { ranges.forEach { (a, b) -> src.feed(a, b) { buf, o, n -> out.write(buf, o, n) } } }
    override fun getContent(): Any? = null
    fun digest(alg: String): ByteArray {
        val md = MessageDigest.getInstance(alg)
        ranges.forEach { (a, b) -> src.feed(a, b) { buf, o, n -> md.update(buf, o, n) } }
        return md.digest()
    }
}
