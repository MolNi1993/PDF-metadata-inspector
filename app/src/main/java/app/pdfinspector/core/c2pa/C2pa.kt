package app.pdfinspector.core.c2pa

import app.pdfinspector.core.crypto.Pki
import app.pdfinspector.core.crypto.TrustSource
import app.pdfinspector.core.model.Group
import app.pdfinspector.core.model.GroupBuilder
import app.pdfinspector.core.model.Level
import app.pdfinspector.core.model.Msg
import app.pdfinspector.core.util.ByteSource
import app.pdfinspector.core.util.Dates
import app.pdfinspector.core.util.Fmt
import org.bouncycastle.asn1.ASN1Integer
import org.bouncycastle.asn1.DERSequence
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cms.CMSSignedData
import org.bouncycastle.cms.jcajce.JcaSimpleSignerInfoVerifierBuilder
import org.bouncycastle.tsp.TimeStampToken
import java.security.MessageDigest
import java.security.Signature
import java.security.cert.X509Certificate
import java.security.spec.MGF1ParameterSpec
import java.security.spec.PSSParameterSpec
import java.util.Date

/** IPTC digital source types (value → label key). */
object DigitalSourceTypes {
    val KNOWN = linkedMapOf(
        "trainedAlgorithmicMedia" to "dst_trained", "compositeWithTrainedAlgorithmicMedia" to "dst_composite_trained",
        "algorithmicMedia" to "dst_algorithmic", "digitalCapture" to "dst_digital_capture", "humanEdits" to "dst_human_edits",
        "minorHumanEdits" to "dst_minor_human_edits", "digitalCreation" to "dst_digital_creation", "composite" to "dst_composite",
        "dataDrivenMedia" to "dst_data_driven", "softwareImage" to "dst_software_image", "computationalCapture" to "dst_computational_capture",
        "negativeFilm" to "dst_negative_film", "positiveFilm" to "dst_positive_film", "print" to "dst_print",
        "compositeCapture" to "dst_composite_capture", "algorithmicallyEnhanced" to "dst_algorithmically_enhanced",
        "digitalArt" to "dst_digital_art", "virtualRecording" to "dst_virtual_recording", "compositeSynthetic" to "dst_composite_synthetic",
        "screenCapture" to "dst_screen_capture", "trainedAlgorithmicData" to "dst_trained",
    )
    val AI = setOf("trainedAlgorithmicMedia", "compositeWithTrainedAlgorithmicMedia", "algorithmicMedia", "compositeSynthetic", "trainedAlgorithmicData")

    fun short(v: String): String = v.trimEnd('/').substringAfterLast('/').substringAfterLast('#').substringAfterLast(':')
    fun meaning(v: String): Msg = KNOWN[short(v)]?.let { Msg(it) } ?: Msg("dst_unknown")
    fun isAi(v: String) = short(v) in AI
}

/** Result of analysing one manifest store, plus facts for the summary. */
class C2paResult {
    val groups = ArrayList<Group>()
    var manifests = 0
    var stores = 0
    var activeGenerator: String? = null
    var activeSigner: String? = null
    var signatureValid: Boolean? = null
    var trusted: Boolean? = null
    val sourceTypes = LinkedHashSet<String>()
    val aiHints = LinkedHashSet<String>()
    var errors = 0
}

/**
 * Parses and validates a C2PA manifest store (JUMBF → CBOR claims/assertions,
 * COSE_Sign1 claim signatures, RFC 3161 timestamps, hard bindings).
 */
class C2paAnalyzer(private val trust: TrustSource?, private val log: (String) -> Unit = {}) {

    /**
     * @param asset bytes the store is bound to (whole PDF, raw JPEG stream …) for
     *              data-hash validation; null if not available.
     */
    fun analyze(found: Jumbf.Found, where: Msg, asset: ByteSource?, out: C2paResult) {
        out.stores++
        val store = found.store
        val g = GroupBuilder(Msg("g_c2pa_store"))
        g.km("l_c2pa_location", where)
        g.kv("l_c2pa_container", found.container + (found.note?.let { " ($it)" } ?: ""), key = "JUMBF")
        g.kv("l_c2pa_store_label", store.label ?: "—", key = "jumd label")
        g.kv("l_c2pa_store_uuid", uuidString(store.uuid), key = "JUMBF UUID", mono = true)
        g.kv("l_c2pa_store_size", Fmt.group3(store.length.toLong()) + " B")
        val manifests = store.supers()
        g.kv("l_c2pa_manifest_count", manifests.size.toString())
        // C2PA: the active manifest is the last one in the store.
        val active = manifests.lastOrNull()
        g.kv("l_c2pa_active", active?.label ?: "—", key = "Active Manifest")
        out.manifests += manifests.size

        for ((idx, m) in manifests.withIndex()) {
            try {
                g.group(manifest(m, store, m === active, idx + 1, if (m === active) asset else null, out))
            } catch (e: Exception) {
                log("C2PA manifest ${m.label}: $e")
                out.errors++
                g.group(GroupBuilder(Msg("g_c2pa_manifest", idx + 1, m.label ?: "?")).apply { kv("l_error", e.toString(), level = Level.ERROR) }.build())
            }
        }
        out.groups.add(g.build())
    }

    private fun uuidString(u: ByteArray): String {
        val h = Fmt.hex(u)
        if (h.length != 32) return h
        val ascii = String(u, 0, 4, Charsets.ISO_8859_1).filter { it in ' '..'~' }
        return "${h.substring(0, 8)}-${h.substring(8, 12)}-${h.substring(12, 16)}-${h.substring(16, 20)}-${h.substring(20)}" + if (ascii.length == 4) " (\"$ascii\")" else ""
    }

    private fun boxData(s: JSuper): Any? {
        val c = s.contentBoxes().firstOrNull() ?: return null
        return when (c.type) {
            "cbor" -> try { CborReader.decode(s.src, c.payloadStart, c.payloadEnd) } catch (e: Exception) { "CBOR-Fehler: $e" }
            "json" -> String(s.src, c.payloadStart, c.payloadEnd - c.payloadStart, Charsets.UTF_8)
            else -> null
        }
    }

    private fun hashName(alg: String?) = when (alg?.lowercase()) { null, "", "sha256" -> "SHA-256"; "sha384" -> "SHA-384"; "sha512" -> "SHA-512"; else -> alg.uppercase() }

    /** Resolve "self#jumbf=..." against the store / current manifest. */
    private fun resolve(url: String, store: JSuper, manifest: JSuper): JSuper? {
        val path = url.substringAfter("#jumbf=", url).trim()
        val parts = path.split('/').filter { it.isNotEmpty() }
        if (parts.isEmpty()) return null
        var node: JSuper? = if (path.startsWith("/")) {
            if (parts[0] != store.label) return null
            store
        } else manifest
        val rest = if (path.startsWith("/")) parts.drop(1) else parts
        for (p in rest) node = node?.child(p) ?: return null
        return node
    }

    private data class HashCheck(val ok: Boolean?, val note: String)

    private fun checkHashedUri(h: Map<Any?, Any?>?, defAlg: String?, store: JSuper, m: JSuper): HashCheck {
        if (h == null) return HashCheck(null, "–")
        val url = Cb.str(h["url"]) ?: return HashCheck(null, "–")
        val expected = Cb.bytes(h["hash"])
        val alg = hashName(Cb.str(h["alg"]) ?: defAlg)
        val target = resolve(url, store, m) ?: return HashCheck(false, "hashedURI.missing")
        if (expected == null) return HashCheck(null, "–")
        val md = MessageDigest.getInstance(alg)
        md.update(target.src, target.payloadStart, target.payloadEnd - target.payloadStart)
        val got = md.digest()
        return if (got.contentEquals(expected)) HashCheck(true, "match") else HashCheck(false, "mismatch")
    }

    private fun manifest(m: JSuper, store: JSuper, isActive: Boolean, n: Int, asset: ByteSource?, out: C2paResult): Group {
        val g = GroupBuilder(Msg("g_c2pa_manifest", n, m.label ?: "?"))
        if (isActive) g.level = Level.HIGHLIGHT
        g.kv("l_c2pa_manifest_label", m.label ?: "—", key = "label", mono = true)
        g.km("l_c2pa_manifest_type", Msg(when (m.uuidTag) { "c2ma" -> "v_c2pa_standard"; "c2um" -> "v_c2pa_update"; else -> "v_unknown" }), raw = uuidString(m.uuid))
        g.km("l_c2pa_is_active", Msg(if (isActive) "v_yes" else "v_no"), key = "Active Manifest")

        val status = ArrayList<Pair<String, Level>>()
        // ---- claim
        val claimBox = m.supers().firstOrNull { it.label == "c2pa.claim.v2" || it.label == "c2pa.claim" }
        val claimContent = claimBox?.firstContent("cbor")
        val claim = claimContent?.let { try { Cb.map(CborReader.decode(m.src, it.payloadStart, it.payloadEnd)) } catch (_: Exception) { null } }
        val claimBytes = claimContent?.let { m.src.copyOfRange(it.payloadStart, it.payloadEnd) }
        if (claimBox == null) status.add("claim.missing" to Level.ERROR)
        else if (claim == null) status.add("claim.malformed" to Level.ERROR)
        val claimVersion = if (claimBox?.label == "c2pa.claim.v2") 2 else 1
        val defAlg = Cb.str(claim?.get("alg"))

        val cg = GroupBuilder(Msg("g_c2pa_claim"))
        cg.kv("l_c2pa_claim_label", claimBox?.label ?: "—", key = "Claim")
        cg.kv("l_c2pa_manifest_version", "Claim v$claimVersion · " + (if (claimVersion == 2) "C2PA ≥ 2.0" else "C2PA 1.x"), key = "Manifest-Version")
        Cb.str(claim?.get("claim_generator"))?.let { cg.kv("l_c2pa_claim_generator", it, key = "claim_generator") }
        val gi = claim?.get("claim_generator_info")
        val genInfos = (Cb.list(gi) ?: listOfNotNull(Cb.map(gi))).mapNotNull { Cb.map(it) }
        genInfos.forEach { info ->
            val name = Cb.str(info["name"]) ?: "?"; val ver = Cb.str(info["version"])
            cg.kv("l_c2pa_claim_generator_info", name + (ver?.let { " $it" } ?: ""), key = "claim_generator_info")
            info.filterKeys { it != "name" && it != "version" && it != "icon" }.forEach { (k, v) -> cg.rk("claim_generator_info.$k", Cb.render(v), key = "claim_generator_info") }
        }
        val generator = Cb.str(claim?.get("claim_generator")) ?: genInfos.firstOrNull()?.let { (Cb.str(it["name"]) ?: "") + (Cb.str(it["version"])?.let { v -> " $v" } ?: "") }
        Cb.str(claim?.get("dc:title"))?.let { cg.kv("l_c2pa_title", it, key = "dc:title") }
        Cb.str(claim?.get("dc:format"))?.let { cg.kv("l_c2pa_format", it, key = "dc:format") }
        Cb.str(claim?.get("instanceID"))?.let { cg.kv("l_c2pa_instance_id", it, key = "instanceID", mono = true) }
        cg.kv("l_c2pa_alg", hashName(defAlg), key = "alg")
        Cb.str(claim?.get("signature"))?.let { cg.kv("l_c2pa_sig_ref", it, key = "signature", mono = true) }
        Cb.list(claim?.get("redacted_assertions"))?.let { r ->
            cg.kv("l_c2pa_redacted", if (r.isEmpty()) "—" else r.joinToString("\n") { Cb.str(it) ?: Cb.render(it) }, key = "redacted_assertions", mono = true,
                level = if (r.isNotEmpty()) Level.HIGHLIGHT else Level.INFO)
        }
        if (claim != null) claim.filterKeys { it !in setOf("claim_generator", "claim_generator_info", "dc:title", "dc:format", "instanceID", "alg", "signature", "assertions", "created_assertions", "gathered_assertions", "redacted_assertions") }
            .forEach { (k, v) -> cg.rk(k.toString(), Fmt.oneLine(Cb.render(v), 2000), key = k.toString(), mono = true) }
        g.group(cg.build())

        // ---- assertions referenced by the claim
        data class Ref(val kind: String, val h: Map<Any?, Any?>)
        val refs = ArrayList<Ref>()
        Cb.list(claim?.get("assertions"))?.forEach { Cb.map(it)?.let { h -> refs.add(Ref("assertions", h)) } }
        Cb.list(claim?.get("created_assertions"))?.forEach { Cb.map(it)?.let { h -> refs.add(Ref("created", h)) } }
        Cb.list(claim?.get("gathered_assertions"))?.forEach { Cb.map(it)?.let { h -> refs.add(Ref("gathered", h)) } }
        val referenced = HashSet<String>()

        val assertionStore = m.child("c2pa.assertions")
        val ag = GroupBuilder(Msg("g_c2pa_assertions", assertionStore?.supers()?.size ?: 0))
        var hashMismatch = 0
        for (r in refs) {
            val url = Cb.str(r.h["url"]) ?: continue
            val label = url.substringAfterLast('/')
            referenced.add(label)
            val hc = checkHashedUri(r.h, defAlg, store, m)
            val lvl = when (hc.ok) { true -> Level.OK; false -> Level.ERROR; null -> Level.INFO }
            if (hc.ok == false) { hashMismatch++; status.add(("assertion.hashedURI." + if (hc.note == "hashedURI.missing") "missing" else "mismatch") + " ($label)" to Level.ERROR) }
            ag.rk(label, "${r.kind} · hash ${hc.note}", key = url, level = lvl, mono = true)
        }
        if (hashMismatch == 0 && refs.isNotEmpty()) status.add("assertion.hashedURI.match (${refs.size})" to Level.OK)
        assertionStore?.supers()?.filter { it.label !in referenced }?.forEach { a -> ag.rk(a.label ?: "?", "—", extra = listOf(Msg("m_not_referenced")), level = Level.WARN) }
        g.group(ag.build())

        // ---- decode individual assertions
        val ingredients = ArrayList<Pair<String, Map<Any?, Any?>>>()
        assertionStore?.supers()?.forEach { a ->
            val label = a.label ?: "?"
            val data = boxData(a)
            val base = label.substringBefore("__").replace(Regex("\\.v\\d+$"), "")
            val ag2 = GroupBuilder(rawTitle = label)
            ag2.kv("l_c2pa_assertion_kind", a.contentBoxes().joinToString { it.type } + " · " + Fmt.group3(a.length.toLong()) + " B")
            when {
                base == "c2pa.actions" -> actions(Cb.map(data), ag2, out)
                base == "c2pa.ingredient" -> { Cb.map(data)?.let { ingredients.add(label to it); ingredient(it, store, m, ag2, status) } }
                base == "c2pa.hash.data" -> dataHash(Cb.map(data), asset, ag2, status)
                base.startsWith("c2pa.hash.") -> { ag2.rk("hash", Fmt.oneLine(Cb.render(data), 3000), mono = true); status.add("$base: not checked (format-specific binding)" to Level.INFO) }
                base.startsWith("c2pa.thumbnail") -> ag2.kv("l_c2pa_thumbnail", (a.contentBoxes().firstOrNull { it.type == "bidb" }?.let { Fmt.group3((it.payloadEnd - it.payloadStart).toLong()) + " B" } ?: "—") + " · " + (a.contentBoxes().firstOrNull { it.type == "bfdb" }?.let { String(a.src, it.payloadStart + 1, it.payloadEnd - it.payloadStart - 1, Charsets.UTF_8).trim('\u0000') } ?: ""))
                data is String -> { ag2.rk("json", Fmt.oneLine(data, 6000), mono = true); scanAi(data, label, out); jsonFacts(data, ag2) }
                else -> { ag2.rk("cbor", Fmt.oneLine(Cb.render(data), 6000), mono = true) }
            }
            if (data != null && data !is String) scanAiCbor(data, label, ag2, out)
            g.group(ag2.build())
        }
        if (assertionStore != null && assertionStore.supers().none { it.label?.startsWith("c2pa.hash.") == true }) status.add("claim.hardBindings.missing" to Level.WARN)

        // ---- signature
        val sigBox = m.child("c2pa.signature")
        val sigGroup = GroupBuilder(Msg("g_c2pa_signature"))
        if (sigBox == null || claimBytes == null) { status.add("claimSignature.missing" to Level.ERROR); sigGroup.km("l_c2pa_sig_status", Msg("v_missing"), level = Level.ERROR) }
        else signature(sigBox, claimBytes, sigGroup, status, out, isActive)
        g.group(sigGroup.build())

        // ---- credentials / databoxes
        m.child("c2pa.credentials")?.let { c -> g.group(GroupBuilder(rawTitle = "c2pa.credentials").apply { rk("data", Fmt.oneLine(Cb.render(boxData(c)), 4000), mono = true) }.build()) }

        // ---- validation status
        val vg = GroupBuilder(Msg("g_c2pa_validation"))
        status.forEach { (s, l) -> vg.rk(s.substringBefore(" ("), s.substringAfter(" (", "").removeSuffix(")").ifEmpty { null }, level = l, mono = true) }
        val errs = status.count { it.second == Level.ERROR }
        vg.km("l_c2pa_validation_result", Msg(if (errs == 0) "v_c2pa_valid" else "v_c2pa_invalid", errs), level = if (errs == 0) Level.OK else Level.ERROR)
        if (errs > 0) vg.level = Level.ERROR
        g.groups.add(0, vg.build())

        if (isActive) {
            out.activeGenerator = generator
        }
        if (errs > 0) out.errors += errs
        return g.build()
    }

    private fun agent(v: Any?): String? = when (val m = Cb.map(v)) {
        null -> Cb.str(v)
        else -> listOfNotNull(Cb.str(m["name"]), Cb.str(m["version"])).joinToString(" ").ifEmpty { Cb.render(m) }
    }

    private fun actions(d: Map<Any?, Any?>?, g: GroupBuilder, out: C2paResult) {
        val list = Cb.list(d?.get("actions")) ?: return
        list.forEachIndexed { i, x ->
            val a = Cb.map(x) ?: return@forEachIndexed
            val sub = GroupBuilder(Msg("g_c2pa_action", i + 1, Cb.str(a["action"]) ?: "?"))
            sub.kv("l_c2pa_action", Cb.str(a["action"]) ?: "?", key = "action")
            Cb.str(a["when"])?.let { w -> val p = Dates.parseIso(w); sub.kv("l_c2pa_action_date", p?.let { Dates.utc(it.instant) } ?: w, key = "when", raw = w + (p?.let { " · " + Dates.local(it.instant) } ?: "")) }
            agent(a["softwareAgent"])?.let { sub.kv("l_c2pa_software_agent", it, key = "softwareAgent") }
            Cb.str(a["digitalSourceType"])?.let { dst ->
                out.sourceTypes.add(dst)
                if (DigitalSourceTypes.isAi(dst)) out.aiHints.add("digitalSourceType: " + DigitalSourceTypes.short(dst))
                sub.km("l_c2pa_dst", DigitalSourceTypes.meaning(dst), key = "digitalSourceType", raw = dst, level = if (DigitalSourceTypes.isAi(dst)) Level.HIGHLIGHT else Level.INFO)
            }
            Cb.str(a["description"])?.let { sub.kv("l_description", it, key = "description") }
            Cb.str(a["reason"])?.let { sub.rk("reason", it, key = "reason") }
            a["parameters"]?.let { sub.rk("parameters", Fmt.oneLine(Cb.render(it), 3000), key = "parameters", mono = true) }
            a["changes"]?.let { sub.rk("changes", Fmt.oneLine(Cb.render(it), 2000), key = "changes", mono = true) }
            a["related"]?.let { sub.rk("related", Fmt.oneLine(Cb.render(it), 2000), key = "related", mono = true) }
            g.group(sub.build())
        }
        Cb.list(d?.get("templates"))?.let { g.rk("templates", Fmt.oneLine(Cb.render(it), 3000), mono = true) }
        d?.get("softwareAgents")?.let { g.rk("softwareAgents", Fmt.oneLine(Cb.render(it), 2000), mono = true) }
        d?.get("metadata")?.let { g.rk("metadata", Fmt.oneLine(Cb.render(it), 2000), mono = true) }
    }

    private fun ingredient(d: Map<Any?, Any?>, store: JSuper, m: JSuper, g: GroupBuilder, status: MutableList<Pair<String, Level>>) {
        Cb.str(d["dc:title"])?.let { g.kv("l_c2pa_asset_title", it, key = "dc:title") }
        Cb.str(d["dc:format"])?.let { g.kv("l_c2pa_asset_type", it, key = "dc:format") }
        Cb.str(d["documentID"])?.let { g.kv("l_c2pa_asset_docid", it, key = "documentID", mono = true) }
        Cb.str(d["instanceID"])?.let { g.kv("l_c2pa_asset_id", it, key = "instanceID", mono = true) }
        Cb.str(d["relationship"])?.let { g.kv("l_c2pa_relationship", it, key = "relationship") }
        Cb.str(d["informational_URI"])?.let { g.rk("informational_URI", it, mono = true) }
        val ref = Cb.map(d["c2pa_manifest"]) ?: Cb.map(d["activeManifest"])
        if (ref != null) {
            val hc = checkHashedUri(ref, null, store, m)
            g.kv("l_c2pa_ingredient_manifest", (Cb.str(ref["url"]) ?: "?") + " · " + hc.note, mono = true, level = when (hc.ok) { true -> Level.OK; false -> Level.WARN; null -> Level.INFO })
            when (hc.ok) {
                true -> status.add("ingredient.manifest.validated" to Level.OK)
                false -> status.add("ingredient.manifest.${if (hc.note.contains("missing")) "missing" else "mismatch"}" to Level.WARN)
                else -> {}
            }
        }
        Cb.map(d["thumbnail"])?.let { g.rk("thumbnail", Cb.str(it["url"]) ?: "?", mono = true) }
        d["validationStatus"]?.let { g.rk("validationStatus", Fmt.oneLine(Cb.render(it), 2000), mono = true) }
        d["validationResults"]?.let { g.rk("validationResults", Fmt.oneLine(Cb.render(it), 3000), mono = true) }
        d["metadata"]?.let { g.rk("metadata", Fmt.oneLine(Cb.render(it), 2000), mono = true) }
    }

    private fun dataHash(d: Map<Any?, Any?>?, asset: ByteSource?, g: GroupBuilder, status: MutableList<Pair<String, Level>>) {
        if (d == null) { status.add("assertion.dataHash.malformed" to Level.ERROR); return }
        val alg = hashName(Cb.str(d["alg"]))
        val expected = Cb.bytes(d["hash"])
        val excl = Cb.list(d["exclusions"])?.mapNotNull { Cb.map(it) }?.map { (Cb.long(it["start"]) ?: 0L) to (Cb.long(it["length"]) ?: 0L) } ?: emptyList()
        Cb.str(d["name"])?.let { g.rk("name", it) }
        g.kv("l_c2pa_alg", alg, key = "alg")
        g.kv("l_c2pa_hash", Fmt.hex(expected), key = "hash", mono = true)
        g.kv("l_c2pa_exclusions", excl.joinToString(", ") { "${it.first}+${it.second}" }.ifEmpty { "—" }, key = "exclusions", mono = true)
        if (asset == null || expected == null) { g.km("l_c2pa_binding", Msg("v_c2pa_binding_not_checked")); status.add("assertion.dataHash: not checked (bound asset is an earlier version or not identifiable)" to Level.INFO); return }
        val md = MessageDigest.getInstance(alg)
        var pos = 0L
        for ((st, l) in excl.sortedBy { it.first }) {
            if (st > pos) asset.feed(pos, minOf(st, asset.size)) { b, o, n -> md.update(b, o, n) }
            pos = maxOf(pos, st + l)
        }
        if (pos < asset.size) asset.feed(pos, asset.size) { b, o, n -> md.update(b, o, n) }
        val ok = md.digest().contentEquals(expected)
        g.km("l_c2pa_binding", Msg(if (ok) "v_c2pa_hash_match" else "v_c2pa_hash_mismatch"), level = if (ok) Level.OK else Level.ERROR)
        status.add((if (ok) "assertion.dataHash.match" else "assertion.dataHash.mismatch") to (if (ok) Level.OK else Level.ERROR))
    }

    private val aiKey = Regex("(?i)(^|[._\\-])(ai|genai|model|model_?name|model_?version|modelversion|provider|prompt|negative_?prompt|seed|llm|generator|trained|inference)([._\\-]|$)")

    private fun scanAiCbor(data: Any?, label: String, g: GroupBuilder, out: C2paResult) {
        val hits = ArrayList<Pair<String, String>>()
        Cb.walk(data, "") { path, leaf ->
            val last = path.substringAfterLast('.').substringBefore('[')
            if (aiKey.containsMatchIn(last) && leaf != null && leaf !is ByteArray) hits.add(path to Cb.render(leaf))
            if (leaf is String && leaf.contains("digitalsourcetype", true)) { out.sourceTypes.add(leaf); if (DigitalSourceTypes.isAi(leaf)) out.aiHints.add("$label: ${DigitalSourceTypes.short(leaf)}") }
        }
        if (hits.isNotEmpty()) {
            val sub = GroupBuilder(Msg("g_c2pa_ai"))
            sub.level = Level.HIGHLIGHT
            hits.take(40).forEach { (p, v) ->
                val k = p.substringAfterLast('.').lowercase()
                val labelKey = when {
                    k.contains("prompt") -> "l_c2pa_prompt"
                    k.contains("provider") -> "l_c2pa_ai_provider"
                    k.contains("version") -> "l_c2pa_model_version"
                    k.contains("model") -> "l_c2pa_ai_model"
                    else -> null
                }
                if (labelKey != null) sub.kv(labelKey, Fmt.oneLine(v, 2000), key = p, level = Level.HIGHLIGHT) else sub.rk(p, Fmt.oneLine(v, 2000), key = p)
                if (labelKey != null) out.aiHints.add("$label: $p")
            }
            g.group(sub.build())
        }
    }

    private fun scanAi(json: String, label: String, out: C2paResult) {
        Regex("digitalsourcetype/([A-Za-z]+)").findAll(json).forEach { val v = it.groupValues[1]; out.sourceTypes.add(v); if (v in DigitalSourceTypes.AI) out.aiHints.add("$label: $v") }
    }

    private fun jsonFacts(json: String, g: GroupBuilder) {
        // schema.org CreativeWork: author names
        Regex("\"name\"\\s*:\\s*\"([^\"]{1,200})\"").findAll(json).map { it.groupValues[1] }.distinct().take(10).toList()
            .takeIf { it.isNotEmpty() }?.let { g.kv("l_c2pa_names", it.joinToString(", ")) }
    }

    // ----------------------------------------------------------------------------- COSE

    private fun alg(v: Any?): String = when (Cb.long(v)) {
        -7L -> "ES256"; -35L -> "ES384"; -36L -> "ES512"; -37L -> "PS256"; -38L -> "PS384"; -39L -> "PS512"; -8L -> "EdDSA (Ed25519)"
        -257L -> "RS256"; -258L -> "RS384"; -259L -> "RS512"; null -> Cb.str(v) ?: "?"; else -> "COSE ${Cb.long(v)}"
    }

    private fun certsFrom(v: Any?): List<ByteArray> = when (v) {
        is ByteArray -> listOf(v)
        is List<*> -> v.mapNotNull { it as? ByteArray }
        else -> emptyList()
    }

    private fun rawToDer(sig: ByteArray): ByteArray {
        val half = sig.size / 2
        val r = java.math.BigInteger(1, sig.copyOfRange(0, half)); val s = java.math.BigInteger(1, sig.copyOfRange(half, sig.size))
        return DERSequence(arrayOf(ASN1Integer(r), ASN1Integer(s))).encoded
    }

    private fun verifyCose(algName: String, cert: X509Certificate, tbs: ByteArray, sig: ByteArray): Boolean {
        val bc = Pki.BC
        return try {
            when {
                algName.startsWith("ES") -> {
                    val h = algName.substring(2)
                    Signature.getInstance("SHA${h}withECDSA", bc).run { initVerify(cert.publicKey); update(tbs); verify(rawToDer(sig)) }
                }
                algName.startsWith("PS") -> {
                    val bits = algName.substring(2).toInt(); val hn = "SHA-$bits"
                    Signature.getInstance("RSASSA-PSS", bc).run {
                        setParameter(PSSParameterSpec(hn, "MGF1", MGF1ParameterSpec(hn), bits / 8, 1))
                        initVerify(cert.publicKey); update(tbs); verify(sig)
                    }
                }
                algName.startsWith("RS") -> Signature.getInstance("SHA${algName.substring(2)}withRSA", bc).run { initVerify(cert.publicKey); update(tbs); verify(sig) }
                algName.startsWith("EdDSA") -> Signature.getInstance("Ed25519", bc).run { initVerify(cert.publicKey); update(tbs); verify(sig) }
                else -> false
            }
        } catch (e: Exception) { log("COSE verify: $e"); false }
    }

    private fun signature(sigBox: JSuper, claimBytes: ByteArray, g: GroupBuilder, status: MutableList<Pair<String, Level>>, out: C2paResult, isActive: Boolean) {
        val c = sigBox.firstContent("cbor") ?: run { status.add("claimSignature.missing" to Level.ERROR); return }
        val cose = try { Cb.list(CborReader.decode(sigBox.src, c.payloadStart, c.payloadEnd)) } catch (_: Exception) { null }
        if (cose == null || cose.size < 4) { status.add("claimSignature.malformed" to Level.ERROR); g.km("l_c2pa_sig_status", Msg("v_malformed"), level = Level.ERROR); return }
        val protBytes = Cb.bytes(cose[0]) ?: ByteArray(0)
        val prot = if (protBytes.isEmpty()) emptyMap() else Cb.map(try { CborReader.decode(protBytes) } catch (_: Exception) { null }) ?: emptyMap()
        val unprot = Cb.map(cose[1]) ?: emptyMap()
        val sig = Cb.bytes(cose[3]) ?: ByteArray(0)
        val algName = alg(prot[1L] ?: unprot[1L])
        g.kv("l_c2pa_sig_alg", algName, key = "alg (COSE)")
        val certDers = certsFrom(prot[33L] ?: unprot[33L] ?: prot["x5chain"] ?: unprot["x5chain"])
        val certs = certDers.mapNotNull { Pki.cert(it) }
        val leaf = certs.firstOrNull()
        g.kv("l_c2pa_sig_format", "COSE_Sign1 (RFC 9052) · ${Fmt.group3(sig.size.toLong())} B", key = "COSE")
        if (leaf == null) { status.add("signingCredential.missing" to Level.ERROR); g.km("l_c2pa_signer", Msg("v_missing"), level = Level.ERROR); return }

        val tbs = CborWriter().array(4).text("Signature1").bytes(protBytes).bytes(ByteArray(0)).bytes(claimBytes).toByteArray()
        val ok = verifyCose(algName, leaf, tbs, sig)
        status.add((if (ok) "claimSignature.validated" else "claimSignature.mismatch") to (if (ok) Level.OK else Level.ERROR))
        g.km("l_c2pa_sig_status", Msg(if (ok) "v_sig_valid" else "v_sig_invalid"), level = if (ok) Level.OK else Level.ERROR)
        g.kv("l_c2pa_signer", Pki.commonName(leaf) + (Pki.rdn(Pki.x500(leaf), org.bouncycastle.asn1.x500.style.BCStyle.O)?.let { " · $it" } ?: ""), key = "Signer", level = Level.HIGHLIGHT)
        g.kv("l_c2pa_issuer", Pki.commonName(leaf, true), key = "Issuer")

        // timestamp
        var signingTime: Date? = null
        for (k in listOf("sigTst2", "sigTst")) {
            val tst = Cb.map(unprot[k]) ?: continue
            val tokens = Cb.list(tst["tstTokens"]) ?: continue
            for (tk in tokens) {
                val der = Cb.bytes(Cb.map(tk)?.get("val")) ?: continue
                try {
                    val token = parseTst(der)
                    val info = token.timeStampInfo
                    signingTime = info.genTime
                    val data = if (k == "sigTst") claimBytes else CborWriter().bytes(sig).toByteArray()
                    val cs = CborWriter().array(4).text("CounterSignature").bytes(protBytes).bytes(ByteArray(0)).bytes(data).toByteArray()
                    val dn = Pki.digestName(info.messageImprintAlgOID.id)
                    val imprintOk = try { MessageDigest.getInstance(dn).digest(cs).contentEquals(info.messageImprintDigest) } catch (_: Exception) { false }
                    val tsaCert = token.certificates.getMatches(sel(token.sid)).firstOrNull()?.let { JcaX509CertificateConverter().setProvider(Pki.BC).getCertificate(it) }
                    val tsSigOk = tsaCert?.let { try { token.validate(JcaSimpleSignerInfoVerifierBuilder().setProvider(Pki.BC).build(it)); true } catch (_: Exception) { false } } ?: false
                    g.kv("l_c2pa_timestamp", Dates.utc(info.genTime.toInstant()), key = k, raw = Dates.local(info.genTime.toInstant()), level = Level.HIGHLIGHT)
                    g.kv("l_c2pa_tsa", (tsaCert?.let { Pki.commonName(it) } ?: info.tsa?.toString() ?: "?") + " · Policy ${info.policy}", key = "TSA")
                    g.km("l_c2pa_ts_check", Msg(if (imprintOk && tsSigOk) "v_ts_valid" else "v_ts_partial", if (imprintOk) "✓" else "✗", if (tsSigOk) "✓" else "✗"),
                        level = if (imprintOk && tsSigOk) Level.OK else Level.WARN)
                    status.add((if (imprintOk && tsSigOk) "timeStamp.validated" else "timeStamp.mismatch") to (if (imprintOk && tsSigOk) Level.OK else Level.WARN))
                    tsaCert?.let { tc ->
                        val tr = Pki.buildChain(tc, token.certificates.getMatches(null).mapNotNull { h -> try { JcaX509CertificateConverter().setProvider(Pki.BC).getCertificate(h) } catch (_: Exception) { null } },
                            anchorsFor("c2pa-tsa"))
                        status.add((if (tr.trust == Pki.Trust.TRUSTED) "timeStamp.trusted" else "timeStamp.untrusted") to (if (tr.trust == Pki.Trust.TRUSTED) Level.OK else Level.INFO))
                        g.group(Pki.describe(tc, "g_tsa_cert"))
                    }
                } catch (e: Exception) {
                    status.add("timeStamp.malformed" to Level.WARN)
                    g.kv("l_c2pa_timestamp", e.toString(), key = k, level = Level.WARN)
                }
            }
        }
        if (signingTime == null) g.km("l_c2pa_timestamp", Msg("v_none"), key = "sigTst")

        // revocation values (OCSP) carried in rVals
        Cb.list(Cb.map(unprot["rVals"])?.get("ocspVals"))?.forEach { ov ->
            Cb.bytes(ov)?.let { der -> Pki.basicOcsp(der)?.let { r -> Pki.ocspStatus(r, leaf, certs.getOrNull(1))?.let { st -> g.kv("l_ocsp_status", "${st.status} · ${st.detail}", key = "rVals/ocspVals", level = st.level) } } }
        }

        // chain & trust
        val chain = Pki.buildChain(leaf, certs, anchorsFor("c2pa"))
        val at = signingTime ?: Date()
        val valid = Pki.validAt(leaf, at)
        g.km("l_cert_valid_at_signing", Msg(if (valid) "v_yes" else "v_no"), level = if (valid) Level.OK else Level.WARN)
        val trustMsg = when (chain.trust) {
            Pki.Trust.TRUSTED -> Msg("v_trusted_list", chain.anchorList ?: "")
            Pki.Trust.SELF_SIGNED -> Msg("v_self_signed")
            else -> Msg("v_untrusted")
        }
        g.km("l_c2pa_trust", trustMsg, key = "Trust", level = if (chain.trust == Pki.Trust.TRUSTED) Level.OK else Level.WARN)
        status.add((if (chain.trust == Pki.Trust.TRUSTED) "signingCredential.trusted" else "signingCredential.untrusted") to (if (chain.trust == Pki.Trust.TRUSTED) Level.OK else Level.WARN))
        g.kv("l_cert_chain", chain.chain.joinToString("\n← ") { Pki.commonName(it) }, mono = true)
        chain.chain.forEachIndexed { i, cc -> g.group(Pki.describe(cc, if (i == 0) "g_signer_cert" else "g_chain_cert", i)) }
        if (isActive) {
            out.activeSigner = Pki.commonName(leaf)
            out.signatureValid = ok
            out.trusted = chain.trust == Pki.Trust.TRUSTED
        }
        unprot.filterKeys { it !in setOf("sigTst", "sigTst2", "rVals", "pad", 33L, "x5chain") }.forEach { (k, v) -> g.rk("unprotected.$k", Fmt.oneLine(Cb.render(v), 1000), mono = true) }
    }

    /** sigTst2 carries a TimeStampToken, sigTst (v1) may carry a whole TimeStampResp. */
    private fun parseTst(der: ByteArray): TimeStampToken = try { TimeStampToken(CMSSignedData(der)) } catch (e: Exception) {
        org.bouncycastle.tsp.TimeStampResponse(der).timeStampToken ?: throw e
    }

    private val anchorCache = HashMap<String, Map<String, List<X509Certificate>>>()

    private fun anchorsFor(kind: String): Map<String, List<X509Certificate>> = anchorCache.getOrPut(kind) {
        val m = LinkedHashMap<String, List<X509Certificate>>()
        trust?.let { t ->
            when (kind) {
                "c2pa" -> m["C2PA Trust List"] = t.anchors("c2pa")
                "c2pa-tsa" -> { m["C2PA TSA Trust List"] = t.anchors("c2pa-tsa"); m["Android"] = t.anchors("system") }
            }
        }
        m
    }
}

@Suppress("UNCHECKED_CAST")
private fun sel(s: org.bouncycastle.cms.SignerId): org.bouncycastle.util.Selector<org.bouncycastle.cert.X509CertificateHolder> =
    s as org.bouncycastle.util.Selector<org.bouncycastle.cert.X509CertificateHolder>
