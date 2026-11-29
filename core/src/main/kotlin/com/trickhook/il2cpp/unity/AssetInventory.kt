package com.trickhook.il2cpp.unity

import java.io.File

/** Where the bytes of a Unity file come from, so it can be reopened later. */
class SourceRef(
    /** The APK / OBB, or the plain file itself when it was not inside a ZIP. */
    val archive: File,
    /** ZIP entry names; several for `.split0..N` parts; empty for a plain file. */
    val entries: List<String>,
    /** Node path inside a UnityFS bundle, when the bytes above are a bundle. */
    val bundleNode: String? = null
) {
    val containerKey: String get() = archive.path + "!" + entries.joinToString("+")
    val display: String
        get() = buildString {
            append(archive.name)
            if (entries.isNotEmpty()) append('!').append(if (entries.size == 1) entries[0] else entries[0].substringBeforeLast(".split") + ".split*")
            if (bundleNode != null) append('!').append(bundleNode)
        }
}

enum class UnityFileKind { SERIALIZED, RESOURCE }

class InventoryFile(
    val index: Int,
    val source: SourceRef,
    /** Base name used to resolve externals and StreamingInfo paths ("CAB-…", "sharedassets0.assets", "x.resS"). */
    val name: String,
    val kind: UnityFileKind,
    val size: Long,
    val unityVersion: String?,
    val serializedVersion: Int,
    val hasTypeTrees: Boolean,
    /** Assets of this file are `assets[assetStart until assetEnd]`. */
    val assetStart: Int,
    val assetEnd: Int
) {
    val displayPath: String get() = source.display
    val objectCount: Int get() = assetEnd - assetStart
}

class InventoryAsset(
    val fileIndex: Int,
    val pathId: Long,
    val classId: Int,
    val name: String?,
    val size: Long,
    /** For MonoBehaviours: the script's "Namespace.Class", when it could be resolved while listing. */
    val script: String? = null
) {
    val className: String get() = ClassIds.name(classId)
}

class MonoScriptInfo(val className: String, val namespace: String, val assemblyName: String) {
    val fullName: String get() = if (namespace.isEmpty()) className else "$namespace.$className"
}

/** What [UnityAssetExtractor.listFromApks] found. Plain data; safe to keep while the extractor is open. */
class AssetInventory(
    val files: List<InventoryFile>,
    val assets: List<InventoryAsset>,
    /** Containers that were skipped or failed (unsupported formats, corrupt files), with the reason. */
    val problems: List<String>,
    val unityVersion: String?,
    internal val scripts: Map<String, MonoScriptInfo>
) {
    val serializedFiles: List<InventoryFile> get() = files.filter { it.kind == UnityFileKind.SERIALIZED }

    /** Class name → number of objects, most frequent first. */
    val classCounts: Map<String, Int>
        get() = assets.groupingBy { it.className }.eachCount().entries.sortedByDescending { it.value }
            .associate { it.key to it.value }

    fun assetsOf(file: InventoryFile): List<InventoryAsset> = assets.subList(file.assetStart, file.assetEnd)

    internal fun scriptKey(fileName: String, pathId: Long) = fileName.lowercase() + "#" + pathId
}

class ExportSummary(
    val outputDir: File,
    val exported: Int,
    val failed: Int,
    val skipped: Int,
    val exportedByClass: Map<String, Int>,
    val failedByClass: Map<String, Int>,
    /** The first errors, for display. */
    val errors: List<String>,
    val bytesWritten: Long
) {
    override fun toString(): String = buildString {
        append("exportados: ").append(exported).append(", falhas: ").append(failed).append(", ignorados: ").append(skipped)
        for ((k, v) in exportedByClass) append("\n  ").append(k).append(": ").append(v)
        if (failedByClass.isNotEmpty()) {
            append("\nfalhas por classe:")
            for ((k, v) in failedByClass) append("\n  ").append(k).append(": ").append(v)
        }
    }
}
