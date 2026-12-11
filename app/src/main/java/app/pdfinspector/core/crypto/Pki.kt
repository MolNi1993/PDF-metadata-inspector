package app.pdfinspector.core.crypto

import app.pdfinspector.core.model.GroupBuilder
import app.pdfinspector.core.model.Group
import app.pdfinspector.core.model.Level
import app.pdfinspector.core.model.Msg
import app.pdfinspector.core.util.Dates
import app.pdfinspector.core.util.Fmt
import org.bouncycastle.asn1.ASN1Encodable
import org.bouncycastle.asn1.ASN1ObjectIdentifier
import org.bouncycastle.asn1.ASN1OctetString
import org.bouncycastle.asn1.ASN1Primitive
import org.bouncycastle.asn1.ASN1Sequence
import org.bouncycastle.asn1.ASN1String
import org.bouncycastle.asn1.DEROctetString
import org.bouncycastle.asn1.ocsp.OCSPObjectIdentifiers
import org.bouncycastle.asn1.x500.RDN
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x500.style.BCStyle
import org.bouncycastle.asn1.x509.AuthorityInformationAccess
import org.bouncycastle.asn1.x509.BasicConstraints
import org.bouncycastle.asn1.x509.CRLDistPoint
import org.bouncycastle.asn1.x509.CertificatePolicies
import org.bouncycastle.asn1.x509.Extension
import org.bouncycastle.asn1.x509.GeneralName
import org.bouncycastle.asn1.x509.KeyPurposeId
import org.bouncycastle.asn1.x509.qualified.QCStatement
import org.bouncycastle.cert.X509CertificateHolder
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.ocsp.BasicOCSPResp
import org.bouncycastle.cert.ocsp.CertificateID
import org.bouncycastle.cert.ocsp.OCSPResp
import org.bouncycastle.cert.ocsp.RevokedStatus
import org.bouncycastle.cert.ocsp.UnknownStatus
import org.bouncycastle.jce.provider.BouncyCastleProvider
import org.bouncycastle.operator.jcajce.JcaContentVerifierProviderBuilder
import org.bouncycastle.operator.jcajce.JcaDigestCalculatorProviderBuilder
import java.math.BigInteger
import java.security.MessageDigest
import java.security.PublicKey
import java.security.cert.CertificateFactory
import java.security.cert.X509CRL
import java.security.cert.X509Certificate
import java.security.interfaces.ECPublicKey
import java.security.interfaces.RSAPublicKey
import java.util.Date

object Pki {
    val BC: BouncyCastleProvider by lazy { BouncyCastleProvider() }

    fun cert(der: ByteArray): X509Certificate? = try {
        JcaX509CertificateConverter().setProvider(BC).getCertificate(X509CertificateHolder(der))
    } catch (_: Exception) {
        try { CertificateFactory.getInstance("X.509").generateCertificate(der.inputStream()) as X509Certificate } catch (_: Exception) { null }
    }

    fun crl(der: ByteArray): X509CRL? = try {
        CertificateFactory.getInstance("X.509", BC).generateCRL(der.inputStream()) as X509CRL
    } catch (_: Exception) { null }

    fun pemCerts(text: String): List<X509Certificate> {
        val r = ArrayList<X509Certificate>()
        Regex("-----BEGIN CERTIFICATE-----([A-Za-z0-9+/=\\s]+)-----END CERTIFICATE-----").findAll(text).forEach { m ->
            try { cert(java.util.Base64.getMimeDecoder().decode(m.groupValues[1]))?.let(r::add) } catch (_: Exception) {}
        }
        return r
    }

    fun x500(c: X509Certificate, issuer: Boolean = false): X500Name =
        X500Name.getInstance((if (issuer) c.issuerX500Principal else c.subjectX500Principal).encoded)

    fun rdn(n: X500Name, oid: ASN1ObjectIdentifier): String? =
        n.getRDNs(oid).flatMap { r: RDN -> r.typesAndValues.map { (it.value as? ASN1String)?.string ?: it.value.toString() } }.joinToString(", ").ifEmpty { null }

    fun commonName(c: X509Certificate, issuer: Boolean = false): String {
        val n = x500(c, issuer)
        return rdn(n, BCStyle.CN) ?: rdn(n, BCStyle.O) ?: n.toString()
    }

    fun sha256(b: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(b)
    fun sha1(b: ByteArray): ByteArray = MessageDigest.getInstance("SHA-1").digest(b)

    fun keyDesc(k: PublicKey): String = when (k) {
        is RSAPublicKey -> "RSA ${k.modulus.bitLength()} Bit"
        is ECPublicKey -> {
            val bits = k.params.order.bitLength()
            val curve = try {
                val oid = org.bouncycastle.asn1.x509.SubjectPublicKeyInfo.getInstance(k.encoded).algorithm.parameters as? ASN1ObjectIdentifier
                oid?.let { org.bouncycastle.asn1.x9.ECNamedCurveTable.getName(it) ?: it.id }
            } catch (_: Exception) { null }
            "EC ${curve ?: ""} $bits Bit".replace("  ", " ")
        }
        else -> when (k.algorithm) {
            "Ed25519", "EdDSA" -> "Ed25519 (EdDSA) 256 Bit"
            "Ed448" -> "Ed448 (EdDSA) 456 Bit"
            else -> k.algorithm
        }
    }

    private val EKU_NAMES = mapOf(
        KeyPurposeId.id_kp_serverAuth.id to "serverAuth", KeyPurposeId.id_kp_clientAuth.id to "clientAuth",
        KeyPurposeId.id_kp_codeSigning.id to "codeSigning", KeyPurposeId.id_kp_emailProtection.id to "emailProtection",
        KeyPurposeId.id_kp_timeStamping.id to "timeStamping", KeyPurposeId.id_kp_OCSPSigning.id to "OCSPSigning",
        "1.3.6.1.5.5.7.3.36" to "documentSigning", "1.2.840.113583.1.1.5" to "Adobe Authentic Documents Trust",
        "1.3.6.1.4.1.311.10.3.12" to "Microsoft Document Signing", "1.3.6.1.4.1.62558.2.1" to "C2PA claim signing",
        "2.5.29.37.0" to "anyExtendedKeyUsage",
    )

    private val KU_NAMES = listOf("digitalSignature", "nonRepudiation/contentCommitment", "keyEncipherment", "dataEncipherment", "keyAgreement", "keyCertSign", "cRLSign", "encipherOnly", "decipherOnly")

    fun ext(c: X509Certificate, oid: String): ASN1Primitive? = try {
        c.getExtensionValue(oid)?.let { ASN1Primitive.fromByteArray(ASN1OctetString.getInstance(it).octets) }
    } catch (_: Exception) { null }

    data class EidasHints(val qcCompliance: Boolean, val qscd: Boolean, val types: List<String>, val policies: List<String>, val semantics: List<String>, val pds: Boolean) {
        val any get() = qcCompliance || qscd || types.isNotEmpty() || policies.isNotEmpty()
    }

    private val QC_TYPES = mapOf("0.4.0.1862.1.6.1" to "esign", "0.4.0.1862.1.6.2" to "eseal", "0.4.0.1862.1.6.3" to "web")
    private val QCP = mapOf(
        "0.4.0.194112.1.0" to "QCP-n", "0.4.0.194112.1.1" to "QCP-l", "0.4.0.194112.1.2" to "QCP-n-qscd",
        "0.4.0.194112.1.3" to "QCP-l-qscd", "0.4.0.194112.1.4" to "QCP-w", "0.4.0.194112.1.5" to "QNCP-w-gen",
        "0.4.0.2042.1.1" to "NCP", "0.4.0.2042.1.2" to "NCP+", "0.4.0.2042.1.3" to "LCP", "0.4.0.2042.1.4" to "EVCP",
        "0.4.0.2042.1.7" to "OVCP", "0.4.0.2042.1.6" to "DVCP", "0.4.0.2042.1.5" to "IVCP",
    )

    fun eidas(c: X509Certificate): EidasHints {
        var compliance = false; var qscd = false; var pds = false
        val types = ArrayList<String>(); val sem = ArrayList<String>()
        try {
            (ext(c, Extension.qCStatements.id) as? ASN1Sequence)?.forEach { st ->
                val q = QCStatement.getInstance(st)
                when (q.statementId.id) {
                    "0.4.0.1862.1.1" -> compliance = true
                    "0.4.0.1862.1.4" -> qscd = true
                    "0.4.0.1862.1.5" -> pds = true
                    "0.4.0.1862.1.6" -> (q.statementInfo as? ASN1Sequence)?.forEach { t -> types.add(QC_TYPES[t.toString()] ?: t.toString()) }
                    "0.4.0.194121.1.1" -> sem.add("natural person")
                    "0.4.0.194121.1.2" -> sem.add("legal person")
                    "0.4.0.194121.1.3" -> sem.add("eIDAS natural person")
                    "0.4.0.194121.1.4" -> sem.add("eIDAS legal person")
                }
            }
        } catch (_: Exception) {}
        val policies = ArrayList<String>()
        try {
            ext(c, Extension.certificatePolicies.id)?.let { CertificatePolicies.getInstance(it).policyInformation.forEach { pi -> QCP[pi.policyIdentifier.id]?.let(policies::add) } }
        } catch (_: Exception) {}
        return EidasHints(compliance, qscd, types, policies, sem, pds)
    }

    fun ocspUrls(c: X509Certificate): List<String> = try {
        ext(c, Extension.authorityInfoAccess.id)?.let { AuthorityInformationAccess.getInstance(it).accessDescriptions.filter { d -> d.accessMethod == org.bouncycastle.asn1.x509.AccessDescription.id_ad_ocsp }.map { d -> d.accessLocation.name.toString() } } ?: emptyList()
    } catch (_: Exception) { emptyList() }

    fun crlUrls(c: X509Certificate): List<String> = try {
        ext(c, Extension.cRLDistributionPoints.id)?.let { CRLDistPoint.getInstance(it).distributionPoints.flatMap { dp -> (dp.distributionPoint?.name as? org.bouncycastle.asn1.x509.GeneralNames)?.names?.filter { n -> n.tagNo == GeneralName.uniformResourceIdentifier }?.map { n -> n.name.toString() } ?: emptyList() } } ?: emptyList()
    } catch (_: Exception) { emptyList() }

    fun isSelfSigned(c: X509Certificate): Boolean = c.subjectX500Principal == c.issuerX500Principal && verifies(c, c.publicKey)

    fun verifies(c: X509Certificate, key: PublicKey): Boolean = try { c.verify(key, BC); true } catch (_: Exception) { try { c.verify(key); true } catch (_: Exception) { false } }

    /** Detailed description of one certificate. */
    fun describe(c: X509Certificate, titleKey: String, vararg args: Any?, extra: GroupBuilder.() -> Unit = {}): Group {
        val g = GroupBuilder(Msg(titleKey, *args))
        val s = x500(c); val i = x500(c, true)
        g.kv("l_cert_subject", s.toString(), mono = true)
        rdn(s, BCStyle.CN)?.let { g.kv("l_cert_cn", it, key = "CN") }
        rdn(s, BCStyle.O)?.let { g.kv("l_cert_o", it, key = "O") }
        rdn(s, BCStyle.OU)?.let { g.kv("l_cert_ou", it, key = "OU") }
        rdn(s, BCStyle.C)?.let { g.kv("l_cert_c", it, key = "C") }
        rdn(s, BCStyle.L)?.let { g.kv("l_cert_l", it, key = "L") }
        rdn(s, BCStyle.ST)?.let { g.kv("l_cert_st", it, key = "ST") }
        (rdn(s, BCStyle.EmailAddress) ?: altEmails(c))?.let { g.kv("l_cert_email", it, key = "E") }
        rdn(s, BCStyle.SERIALNUMBER)?.let { g.kv("l_cert_subject_serial", it, key = "serialNumber") }
        g.kv("l_cert_issuer", i.toString(), mono = true)
        g.kv("l_cert_serial", "0x" + c.serialNumber.toString(16).uppercase() + " (" + c.serialNumber + ")", mono = true)
        g.kv("l_cert_not_before", Dates.utcMillis(c.notBefore.time), raw = Dates.localMillis(c.notBefore.time))
        g.kv("l_cert_not_after", Dates.utcMillis(c.notAfter.time), raw = Dates.localMillis(c.notAfter.time),
            level = if (c.notAfter.before(Date())) Level.WARN else Level.INFO)
        g.kv("l_cert_key", keyDesc(c.publicKey))
        g.kv("l_cert_pubkey", Fmt.hex(c.publicKey.encoded, 48), mono = true)
        g.kv("l_cert_sigalg", c.sigAlgName + " (" + c.sigAlgOID + ")")
        g.kv("l_cert_fp256", Fmt.hexColon(sha256(c.encoded)), mono = true)
        g.kv("l_cert_fp1", Fmt.hexColon(sha1(c.encoded)), mono = true)
        c.keyUsage?.let { ku -> g.kv("l_cert_ku", ku.indices.filter { i -> ku[i] }.joinToString(", ") { i -> KU_NAMES.getOrElse(i) { "bit$i" } }, key = "KeyUsage") }
        try { c.extendedKeyUsage?.let { g.kv("l_cert_eku", it.joinToString(", ") { o -> EKU_NAMES[o]?.let { n -> "$n ($o)" } ?: o }, key = "ExtendedKeyUsage") } } catch (_: Exception) {}
        if (c.basicConstraints >= 0) g.kv("l_cert_ca", "CA (pathLen ${if (c.basicConstraints == Int.MAX_VALUE) "∞" else c.basicConstraints})", key = "BasicConstraints")
        ocspUrls(c).takeIf { it.isNotEmpty() }?.let { g.kv("l_cert_ocsp_url", it.joinToString(", "), key = "AIA/OCSP", mono = true) }
        crlUrls(c).takeIf { it.isNotEmpty() }?.let { g.kv("l_cert_crl_url", it.joinToString(", "), key = "CRLDistributionPoints", mono = true) }
        val e = eidas(c)
        if (e.any) {
            val parts = ArrayList<String>()
            if (e.qcCompliance) parts.add("QcCompliance")
            if (e.qscd) parts.add("QcSSCD/QSCD")
            if (e.types.isNotEmpty()) parts.add("QcType: " + e.types.joinToString("/"))
            if (e.policies.isNotEmpty()) parts.add("Policy: " + e.policies.joinToString("/"))
            if (e.semantics.isNotEmpty()) parts.add(e.semantics.joinToString("/"))
            if (e.pds) parts.add("QcPDS")
            g.km("l_cert_eidas", Msg(if (e.qcCompliance && e.qscd) "v_eidas_qes_hint" else if (e.qcCompliance) "v_eidas_qc_hint" else "v_eidas_partial", parts.joinToString(" · ")),
                level = if (e.qcCompliance) Level.HIGHLIGHT else Level.INFO)
        }
        if (isSelfSigned(c)) g.km("l_cert_selfsigned", Msg("v_yes"))
        g.extra()
        return g.build()
    }

    private fun altEmails(c: X509Certificate): String? = try {
        c.subjectAlternativeNames?.filter { it[0] == 1 }?.joinToString(", ") { it[1].toString() }?.ifEmpty { null }
    } catch (_: Exception) { null }

    // ------------------------------------------------------------------ chains & trust

    enum class Trust { TRUSTED, UNTRUSTED, SELF_SIGNED, NO_CERT }

    data class ChainResult(val chain: List<X509Certificate>, val trust: Trust, val anchorList: String?, val complete: Boolean)

    /** Build leaf→root from [pool], then look for an anchor in [anchors] (name → certs). */
    fun buildChain(leaf: X509Certificate, pool: Collection<X509Certificate>, anchors: Map<String, List<X509Certificate>>): ChainResult {
        val chain = arrayListOf(leaf)
        var cur = leaf
        val all = pool.toMutableList()
        anchors.values.forEach { all.addAll(it) }
        var guard = 0
        while (guard++ < 12) {
            if (cur.subjectX500Principal == cur.issuerX500Principal && verifies(cur, cur.publicKey)) break
            val issuer = all.firstOrNull { it.subjectX500Principal == cur.issuerX500Principal && it != cur && verifies(cur, it.publicKey) } ?: break
            if (chain.any { it == issuer }) break
            chain.add(issuer); cur = issuer
        }
        val complete = cur.subjectX500Principal == cur.issuerX500Principal
        for ((name, list) in anchors) {
            for (c in chain) {
                if (list.any { a -> a == c || (a.subjectX500Principal == c.subjectX500Principal && a.publicKey == c.publicKey) }) return ChainResult(chain, Trust.TRUSTED, name, complete)
                // anchor may be the issuer of the last certificate even if not in pool
            }
            val last = chain.last()
            if (list.any { a -> a.subjectX500Principal == last.issuerX500Principal && verifies(last, a.publicKey) }) return ChainResult(chain, Trust.TRUSTED, name, complete)
        }
        val self = chain.size == 1 && isSelfSigned(leaf)
        return ChainResult(chain, if (self) Trust.SELF_SIGNED else Trust.UNTRUSTED, null, complete)
    }

    fun validAt(c: X509Certificate, t: Date): Boolean = !t.before(c.notBefore) && !t.after(c.notAfter)

    // ------------------------------------------------------------------ revocation (offline, from embedded data)

    data class RevStatus(val source: String, val status: String, val level: Level, val at: Date?, val detail: String?)

    fun basicOcsp(der: ByteArray): BasicOCSPResp? = try {
        val r = OCSPResp(der); r.responseObject as? BasicOCSPResp
    } catch (_: Exception) {
        try { BasicOCSPResp(org.bouncycastle.asn1.ocsp.BasicOCSPResponse.getInstance(der)) } catch (_: Exception) { null }
    }

    fun ocspStatus(resp: BasicOCSPResp, cert: X509Certificate, issuer: X509Certificate?): RevStatus? {
        try {
            val dc = JcaDigestCalculatorProviderBuilder().setProvider(BC).build()
            for (single in resp.responses) {
                val id = single.certID
                if (id.serialNumber != cert.serialNumber) continue
                if (issuer != null && !id.matchesIssuer(X509CertificateHolder(issuer.encoded), dc)) continue
                val sigOk = try {
                    val signer = resp.certs.firstOrNull()?.let { JcaX509CertificateConverter().setProvider(BC).getCertificate(it) } ?: issuer
                    signer != null && resp.isSignatureValid(JcaContentVerifierProviderBuilder().setProvider(BC).build(signer.publicKey))
                } catch (_: Exception) { false }
                val st = single.certStatus
                val produced = resp.producedAt
                val detail = "producedAt ${Dates.utcMillis(produced.time)}, thisUpdate ${Dates.utcMillis(single.thisUpdate.time)}" +
                    (single.nextUpdate?.let { ", nextUpdate ${Dates.utcMillis(it.time)}" } ?: "") + if (sigOk) "" else " · OCSP signature not verified"
                return when (st) {
                    null -> RevStatus("OCSP", "good", Level.OK, produced, detail)
                    is RevokedStatus -> RevStatus("OCSP", "revoked", Level.ERROR, st.revocationTime, detail + (if (st.hasRevocationReason()) ", reason ${st.revocationReason}" else ""))
                    is UnknownStatus -> RevStatus("OCSP", "unknown", Level.WARN, produced, detail)
                    else -> RevStatus("OCSP", st.toString(), Level.WARN, produced, detail)
                }
            }
        } catch (_: Exception) {}
        return null
    }

    fun crlStatus(crl: X509CRL, cert: X509Certificate, issuer: X509Certificate?): RevStatus? {
        if (crl.issuerX500Principal != cert.issuerX500Principal) return null
        val sigOk = issuer?.let { try { crl.verify(it.publicKey, BC); true } catch (_: Exception) { false } } ?: false
        val e = crl.getRevokedCertificate(cert.serialNumber)
        val detail = "thisUpdate ${Dates.utcMillis(crl.thisUpdate.time)}" + (crl.nextUpdate?.let { ", nextUpdate ${Dates.utcMillis(it.time)}" } ?: "") + if (sigOk) "" else " · CRL signature not verified"
        return if (e != null) RevStatus("CRL", "revoked", Level.ERROR, e.revocationDate, detail + (e.revocationReason?.let { ", reason $it" } ?: ""))
        else RevStatus("CRL", "good", Level.OK, crl.thisUpdate, detail)
    }

    fun oidName(oid: String): String = OIDS[oid]?.let { "$it ($oid)" } ?: oid

    private val OIDS = mapOf(
        "2.16.840.1.101.3.4.2.1" to "SHA-256", "2.16.840.1.101.3.4.2.2" to "SHA-384", "2.16.840.1.101.3.4.2.3" to "SHA-512",
        "1.3.14.3.2.26" to "SHA-1", "1.2.840.113549.2.5" to "MD5", "2.16.840.1.101.3.4.2.4" to "SHA-224",
        "2.16.840.1.101.3.4.2.8" to "SHA3-256", "2.16.840.1.101.3.4.2.9" to "SHA3-384", "2.16.840.1.101.3.4.2.10" to "SHA3-512",
        "1.2.840.113549.1.1.1" to "RSA", "1.2.840.113549.1.1.11" to "SHA256withRSA", "1.2.840.113549.1.1.12" to "SHA384withRSA",
        "1.2.840.113549.1.1.13" to "SHA512withRSA", "1.2.840.113549.1.1.5" to "SHA1withRSA", "1.2.840.113549.1.1.10" to "RSASSA-PSS",
        "1.2.840.10045.4.3.2" to "SHA256withECDSA", "1.2.840.10045.4.3.3" to "SHA384withECDSA", "1.2.840.10045.4.3.4" to "SHA512withECDSA",
        "1.2.840.10045.2.1" to "EC", "1.3.101.112" to "Ed25519", "1.3.101.113" to "Ed448",
    )

    fun digestName(oid: String): String = when (oid) {
        "2.16.840.1.101.3.4.2.1" -> "SHA-256"; "2.16.840.1.101.3.4.2.2" -> "SHA-384"; "2.16.840.1.101.3.4.2.3" -> "SHA-512"
        "1.3.14.3.2.26" -> "SHA-1"; "1.2.840.113549.2.5" -> "MD5"; "2.16.840.1.101.3.4.2.4" -> "SHA-224"
        "2.16.840.1.101.3.4.2.8" -> "SHA3-256"; "2.16.840.1.101.3.4.2.9" -> "SHA3-384"; "2.16.840.1.101.3.4.2.10" -> "SHA3-512"
        else -> oid
    }

    fun bigHex(v: BigInteger) = "0x" + v.toString(16).uppercase()

    @Suppress("unused") private fun unused(a: ASN1Encodable?, b: DEROctetString?, c: BasicConstraints?) = OCSPObjectIdentifiers.id_pkix_ocsp_basic
}

/** Source of trust anchors (C2PA lists from assets, Android system store …). */
fun interface TrustSource {
    /** kind: "c2pa", "c2pa-tsa", "system" */
    fun anchors(kind: String): List<X509Certificate>
}
