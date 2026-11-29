package com.trickhook.il2cpp.unity

import java.io.File
import java.util.zip.ZipFile

enum class CandidateKind { BUNDLE, SERIALIZED, RESOURCE, UNSUPPORTED }

/** A Unity file found inside an APK/OBB, not yet parsed. */
class UnityCandidate(
    val archive: File,
    /** One entry, or the ordered `.splitN` parts. */
    val entries: List<String>,
    val kind: CandidateKind,
    val size: Long,
    /** Signature or SerializedFile version, or why it is unsupported. */
    val detail: String
) {
    val name: String get() = entries[0].substringAfterLast('/').let { if (entries.size > 1) it.substringBeforeLast(".split") else it }
    override fun toString(): String = "${archive.name}!${entries[0]}${if (entries.size > 1) " (+${entries.size - 1} partes)" else ""} [$kind $detail, $size bytes]"
}

/**
 * Finds the Unity files of an APK, split APK or OBB without extracting them:
 * everything under `assets/` (that covers `assets/bin/Data/` and Addressables
 * or AssetBundle folders) is sniffed from its first 64 bytes. `*.splitN`
 * parts are grouped. `.resS` / `.resource` streams are reported as resources.
 */
object UnityApkScanner {

    private val splitPattern = Regex("""^(.*)\.split(\d+)$""")
    private val skipExtensions = setOf(
        "png", "jpg", "jpeg", "webp", "ogg", "mp3", "wav", "mp4", "ttf", "otf", "json", "xml", "txt",
        "dex", "so", "dat", "html", "js", "css", "properties", "pb", "mp4", "webm"
    )

    fun scan(zip: ZipFile): List<UnityCandidate> = ZipIndex(File(zip.name)).use { scan(it) }

    fun scan(zips: List<ZipFile>): List<UnityCandidate> = zips.flatMap { scan(it) }

    fun scan(index: ZipIndex): List<UnityCandidate> {
        val out = ArrayList<UnityCandidate>()
        val splits = HashMap<String, MutableList<Pair<Int, ZipEntryInfo>>>()
        for (e in index.entries) {
            if (e.isDirectory || e.size <= 0) continue
            if (!e.name.startsWith("assets/")) continue
            val m = splitPattern.matchEntire(e.name)
            if (m != null) {
                splits.getOrPut(m.groupValues[1]) { ArrayList() } += m.groupValues[2].toInt() to e
                continue
            }
            classify(index, listOf(e))?.let { out += it }
        }
        for ((_, parts) in splits) {
            val ordered = parts.sortedBy { it.first }
            val contiguous = ordered.withIndex().all { (i, p) -> p.first == i }
            if (!contiguous) {
                out += UnityCandidate(index.file, ordered.map { it.second.name }, CandidateKind.UNSUPPORTED,
                    ordered.sumOf { it.second.size }, "partes .split faltando")
                continue
            }
            classify(index, ordered.map { it.second })?.let { out += it }
        }
        // globalgamemanagers / data.unity3d first: they carry the Unity version for stripped files.
        return out.sortedWith(compareBy({ rank(it) }, { it.entries[0] }))
    }

    private fun rank(c: UnityCandidate): Int = when {
        c.name == "globalgamemanagers" || c.name == "mainData" -> 0
        c.name == "data.unity3d" -> 1
        c.entries[0].startsWith("assets/bin/Data/") -> 2
        else -> 3
    }

    private fun classify(index: ZipIndex, parts: List<ZipEntryInfo>): UnityCandidate? {
        val first = parts[0]
        val total = parts.sumOf { it.size }
        val base = first.name.substringAfterLast('/').let { if (parts.size > 1) it.substringBeforeLast(".split") else it }
        val names = parts.map { it.name }
        if (base.endsWith(".resS") || base.endsWith(".resource")) {
            return UnityCandidate(index.file, names, CandidateKind.RESOURCE, total, "recurso")
        }
        val ext = base.substringAfterLast('.', "").lowercase()
        if (ext in skipExtensions && !first.name.startsWith("assets/bin/Data/")) return null
        val head = runCatching { index.head(first, 64) }.getOrNull() ?: return null
        UnityFsBundle.sniff(head)?.let { sig ->
            return if (sig == "UnityFS") UnityCandidate(index.file, names, CandidateKind.BUNDLE, total, sig)
            else UnityCandidate(index.file, names, CandidateKind.UNSUPPORTED, total, "$sig nao suportado")
        }
        val version = SerializedFile.sniff(head, total)
        if (version > 0) {
            return if (version in SerializedFile.MIN_VERSION..SerializedFile.MAX_VERSION)
                UnityCandidate(index.file, names, CandidateKind.SERIALIZED, total, "v$version")
            else UnityCandidate(index.file, names, CandidateKind.UNSUPPORTED, total, "SerializedFile v$version nao suportado")
        }
        return null
    }
}
