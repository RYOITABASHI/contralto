package dev.contralto.core.collect

import dev.contralto.core.ScreenSnapshot
import dev.contralto.core.UiNode
import dev.contralto.core.brain.BrainConfig
import dev.contralto.core.brain.BrainPrompt
import dev.contralto.core.brain.Centres
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.security.MessageDigest

/**
 * One line of the screen collector's JSONL (filesDir/collect/screens-YYYYMMDD.jsonl), training input for a small
 * on-device brain. [nodes] are the exact node lines the brain prompt carries ([BrainPrompt.promptNodes] +
 * [BrainPrompt.line], with node ids) under the [fmt] settings; [raw] are the same nodes as structured [UiNode]s so the
 * lines can be re-rendered with other settings. Editable fields are already redacted ([ScreenRecord.redact]).
 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class CollectRecord(
    @EncodeDefault val v: Int = ScreenRecord.VERSION,
    val ts: Long,
    val pkg: String,
    val activity: String? = null,
    val w: Int,
    val h: Int,
    /** "portrait" | "landscape" | null when unknown. */
    val orientation: String? = null,
    /** Smallest screen width in dp (Fold6: ~ 360 folded, ~ 600+ unfolded); 0 when unknown. */
    val sw: Int = 0,
    val fmt: Fmt,
    val nodes: List<String>,
    val raw: List<UiNode>,
    /** [ScreenRecord.structuralHash] of the recorded screen (dedupe key). */
    val hash: String,
) {
    @Serializable
    data class Fmt(val maxNodes: Int, val normalized: Boolean, val centres: String)
}

object ScreenRecord {
    const val VERSION = 1
    /** What an editable field's text becomes. */
    const val INPUT = "<input>"

    private val json = Json { encodeDefaults = false; explicitNulls = false }

    /**
     * Editable fields' text (and a description that repeats it) → [INPUT]. Browser screens ([BrowserPolicy]): the
     * address bar keeps its URL without query / fragment (scheme + host + path), and every URL in any node's text or
     * description loses its query / fragment too.
     */
    fun redact(s: ScreenSnapshot): ScreenSnapshot {
        val browser = BrowserPolicy.isBrowser(s.packageName)
        val urlId = if (browser) BrowserPolicy.urlNode(s)?.id else null
        return s.copy(nodes = s.nodes.map { n ->
            val r = when {
                n.id == urlId -> n
                !n.editable -> n
                else -> n.copy(
                    text = n.text?.let { INPUT },
                    contentDescription = n.contentDescription?.let { d -> if (d == n.text) INPUT else d },
                )
            }
            if (!browser) r else r.copy(
                text = r.text?.let(BrowserPolicy::stripQuery),
                contentDescription = r.contentDescription?.let(BrowserPolicy::stripQuery),
            )
        })
    }

    /**
     * Hash of what makes a screen distinct for training: every prompt node's id, class, resource id and texts
     * (after redaction, so typing does not make a new sample). Hex, 16 chars.
     */
    fun structuralHash(s: ScreenSnapshot, maxNodes: Int = PromptFmt.DEFAULT.maxNodes): String {
        val md = MessageDigest.getInstance("SHA-256")
        md.update(s.packageName.toByteArray())
        for (p in BrainPrompt.promptNodes(s, maxNodes)) {
            val n = p.node
            md.update("\u0001${n.id}\u0002${n.className}\u0002${n.resourceId}\u0002${n.text}\u0002${n.contentDescription}\u0002${p.label}".toByteArray())
        }
        return md.digest().take(8).joinToString("") { "%02x".format(it) }
    }

    /** Builds the record of an already redacted snapshot. */
    fun build(
        s: ScreenSnapshot,
        ts: Long,
        orientation: String? = null,
        sw: Int = 0,
        cfg: PromptFmt = PromptFmt.DEFAULT,
    ): CollectRecord {
        val prompt = BrainPrompt.promptNodes(s, cfg.maxNodes)
        return CollectRecord(
            ts = ts, pkg = s.packageName, activity = s.activityName, w = s.screenWidth, h = s.screenHeight,
            orientation = orientation, sw = sw,
            fmt = CollectRecord.Fmt(cfg.maxNodes, cfg.normalized, cfg.centres.name),
            nodes = prompt.map { BrainPrompt.line(it, s.screenWidth, s.screenHeight, cfg.normalized, cfg.centres) },
            raw = prompt.map { it.node },
            hash = structuralHash(s, cfg.maxNodes),
        )
    }

    /** One JSONL line (no newline). */
    fun encode(r: CollectRecord): String = json.encodeToString(r)

    fun decode(line: String): CollectRecord = json.decodeFromString(line)

    /** Prompt settings the node lines are rendered with. [DEFAULT]: the app's (BrainSettings.MAX_NODES, [BrainConfig] defaults). */
    data class PromptFmt(val maxNodes: Int, val normalized: Boolean, val centres: Centres) {
        companion object {
            val DEFAULT = BrainConfig("", "").let { PromptFmt(80, it.normalizedCoords, it.centres) }
        }
    }
}
