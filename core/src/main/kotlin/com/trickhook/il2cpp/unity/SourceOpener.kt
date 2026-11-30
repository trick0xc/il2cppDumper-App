package com.trickhook.il2cpp.unity

import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/**
 * Opens [SourceRef]s: ZIP entries in place when stored, deflated ones copied
 * once into the cache directory (small ones kept in memory), split parts
 * concatenated, and UnityFS bundles kept in a small LRU so a texture and its
 * `.resS` in the same bundle do not decompress twice.
 */
internal class SourceOpener(private val cacheDir: File, private val onLog: (String) -> Unit) : AutoCloseable {

    private val zips = HashMap<String, ZipIndex>()
    private val extracted = HashMap<String, RandomData>()
    private val bundles = object : LinkedHashMap<String, UnityFsBundle>(8, 0.75f, true) {}
    private val pinned = HashSet<String>()

    fun zip(archive: File): ZipIndex = zips.getOrPut(archive.path) { ZipIndex(archive) }

    /** The raw bytes of the archive entries (before any bundle decoding). */
    fun raw(source: SourceRef): RandomData {
        if (source.entries.isEmpty()) {
            val key = "plain:" + source.archive.path
            return extracted.getOrPut(key) { FileData(source.archive) }
        }
        if (source.entries.size == 1) return entry(source.archive, source.entries[0])
        val key = source.containerKey
        extracted[key]?.let { return it }
        val parts = source.entries.map { entry(source.archive, it) }
        return ConcatData(parts.map { NonClosing(it) }, source.entries[0].substringBeforeLast(".split")).also { extracted[key] = it }
    }

    private fun entry(archive: File, name: String): RandomData {
        val key = archive.path + "!" + name
        extracted[key]?.let { return it }
        val z = zip(archive)
        val e = z[name] ?: throw IOException("${archive.name}: entrada $name nao encontrada")
        val data = z.openStored(e) ?: run {
            if (e.size <= IN_MEMORY_ENTRY) {
                val bytes = z.inputStream(e).use { it.readBytes() }
                remember(key, bytes.size.toLong())
                ArrayData(bytes, name = name)
            } else {
                cacheDir.mkdirs()
                val tmp = File.createTempFile("entrada", ".bin", cacheDir)
                try {
                    z.inputStream(e).use { input ->
                        BufferedOutputStream(FileOutputStream(tmp), 1 shl 16).use { input.copyTo(it, 1 shl 16) }
                    }
                } catch (t: Throwable) {
                    tmp.delete()
                    throw t
                }
                onLog("${archive.name}: $name comprimido no APK, copiado para o cache (${e.size} bytes)")
                FileData(tmp, name, deleteOnClose = true)
            }
        }
        extracted[key] = data
        return data
    }

    private val inMemory = LinkedHashMap<String, Long>()
    private var inMemoryBytes = 0L

    /**
     * Deflated entries kept on the heap are bounded: the oldest are dropped
     * from the cache (whoever still holds one keeps it alive until done).
     */
    private fun remember(key: String, size: Long) {
        inMemory[key] = size
        inMemoryBytes += size
        val it = inMemory.entries.iterator()
        while (inMemoryBytes > IN_MEMORY_BUDGET && it.hasNext()) {
            val e = it.next()
            if (e.key == key) continue
            extracted.remove(e.key)
            inMemoryBytes -= e.value
            it.remove()
        }
    }

    /** The bundle at [source] (ignoring its node), opened once and cached. */
    fun bundle(source: SourceRef): UnityFsBundle {
        val key = source.containerKey
        bundles[key]?.let { return it }
        val b = UnityFsBundle.open(raw(source), SourceRef(source.archive, source.entries).display, cacheDir, onLog)
        bundles[key] = b
        trimBundles(key)
        return b
    }

    /** The bytes of a file: the bundle node when there is one, otherwise the raw entry. */
    fun data(source: SourceRef): RandomData {
        val node = source.bundleNode ?: return raw(source)
        val b = bundle(source)
        val n = b.nodes.firstOrNull { it.path == node } ?: throw IOException("${source.display}: arquivo interno nao encontrado")
        return b.nodeData(n)
    }

    fun pin(source: SourceRef) {
        pinned.clear()
        if (source.bundleNode != null) pinned += source.containerKey
    }

    private fun trimBundles(keep: String) {
        val it = bundles.entries.iterator()
        while (bundles.size > MAX_OPEN_BUNDLES && it.hasNext()) {
            val e = it.next()
            if (e.key == keep || e.key in pinned) continue
            runCatching { e.value.close() }
            it.remove()
        }
    }

    /** Closes cached bundles (their temp files go too) but keeps ZIP handles. */
    fun releaseBundles() {
        bundles.values.forEach { runCatching { it.close() } }
        bundles.clear()
    }

    override fun close() {
        releaseBundles()
        extracted.values.forEach { runCatching { it.close() } }
        extracted.clear()
        zips.values.forEach { runCatching { it.close() } }
        zips.clear()
    }

    private class NonClosing(private val d: RandomData) : RandomData by d {
        override fun close() {}
    }

    companion object {
        const val IN_MEMORY_ENTRY = 8L shl 20
        const val IN_MEMORY_BUDGET = 48L shl 20
        const val MAX_OPEN_BUNDLES = 4
    }
}
