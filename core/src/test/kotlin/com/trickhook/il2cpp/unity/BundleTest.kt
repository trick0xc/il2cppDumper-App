package com.trickhook.il2cpp.unity

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class BundleTest {

    private val tmp: File = Files.createTempDirectory("unitybundle").toFile()

    private fun textAssetTree() = node("TextAsset", "Base", -1, false, stringNode("m_Name"), stringNode("m_Script"))

    private fun serialized(version: Int = 22): ByteArray = SerializedFileWriter(version, trees = mapOf(49 to textAssetTree())).write(
        listOf(
            TestObject(1, 49, Bytes().alignedString("readme").alignedString("hello bundle").toByteArray()),
            TestObject(2, 49, Bytes().alignedString("blob").alignedString("A".repeat(400_000)).toByteArray()),
            // binary TextAsset: m_Script is a "string" holding bytes that are not UTF-8
            TestObject(3, 49, Bytes().alignedString("binary").i32(256).bytes(ByteArray(256) { it.toByte() }).toByteArray())
        )
    )

    private fun roundTrip(bytes: ByteArray, cache: File = tmp): UnityFsBundle {
        val b = UnityFsBundle.open(ArrayData(bytes), "test.bundle", cache)
        val node = b.nodes.first { it.path == "CAB-0001" }
        assertTrue(node.isSerializedFile)
        val sf = SerializedFile(b.nodeData(node), node.path, b.versionEngine)
        val obj = sf.objectById(2)!!
        val m = TypeTreeReader().read(obj.type!!.tree!!, sf.reader(obj))
        assertEquals("A".repeat(400_000), m["m_Script"])
        val res = b.nodes.first { it.path == "CAB-0001.resS" }
        assertContentEquals(ByteArray(1000) { (it * 7).toByte() }, b.nodeData(res).bytes(0, 1000))
        return b
    }

    private fun files() = listOf(
        BundleFileSpec("CAB-0001", serialized()),
        BundleFileSpec("CAB-0001.resS", ByteArray(1000) { (it * 7).toByte() }, flags = 0)
    )

    @Test
    fun uncompressedBundle() {
        val b = roundTrip(BundleWriter.write(files()))
        assertEquals(7, b.format)
        assertEquals("nenhuma", b.compressionSummary)
    }

    @Test
    fun lz4BlocksAndLz4BlockInfo() {
        val bytes = BundleWriter.write(files(), infoCompression = 2, blockCompression = 2, blockSize = 1 shl 14)
        val b = roundTrip(bytes)
        assertTrue(b.blocks.size > 10)
        assertEquals("LZ4", b.compressionSummary)
    }

    @Test
    fun lzmaBundleSpillsToCacheAndCleansUp() {
        val cache = File(tmp, "cache").apply { mkdirs() }
        val big = listOf(
            BundleFileSpec("CAB-0001", serialized() + ByteArray(9 shl 20)), // > 8 MB: one LZMA block on disk
            BundleFileSpec("CAB-0001.resS", ByteArray(1000) { (it * 7).toByte() }, flags = 0)
        )
        val b = roundTrip(BundleWriter.write(big, blockCompression = 1, infoCompression = 1), cache)
        assertEquals("LZMA", b.compressionSummary)
        assertEquals(1, cache.listFiles()!!.size)
        b.close()
        assertEquals(0, cache.listFiles()!!.size)
    }

    @Test
    fun blockInfoAtEndAndPaddingFlag() {
        roundTrip(BundleWriter.write(files(), format = 8, engine = "2022.3.1f1", infoAtEnd = true, blockCompression = 2))
        roundTrip(BundleWriter.write(files(), format = 8, engine = "2022.3.1f1", padAfterInfo = true, infoCompression = 2))
        // before 2020.3.34 the same bit means UnityCN encryption: reported, never misparsed
        val old = BundleWriter.write(files(), engine = "2019.4.1f1", padAfterInfo = true)
        assertFailsWith<UnsupportedFormatException> { UnityFsBundle.open(ArrayData(old), "old", tmp) }
    }

    @Test
    fun legacyWebFormatsAreReported() {
        val web = Bytes(bigEndian = true).cstr("UnityWeb").i32(3).cstr("3.x.x").cstr("4.7.2f1").bytes(ByteArray(64)).toByteArray()
        val e = assertFailsWith<UnsupportedFormatException> { UnityFsBundle.open(ArrayData(web), "old.unity3d", tmp) }
        assertTrue(e.message!!.contains("nao suportado"))
    }

    // ------------------------------------------------------------------ APK end to end

    private fun stored(zip: ZipOutputStream, name: String, data: ByteArray) {
        val e = ZipEntry(name)
        e.method = ZipEntry.STORED
        e.size = data.size.toLong()
        e.compressedSize = data.size.toLong()
        e.crc = CRC32().apply { update(data) }.value
        zip.putNextEntry(e)
        zip.write(data)
        zip.closeEntry()
    }

    private fun deflated(zip: ZipOutputStream, name: String, data: ByteArray) {
        zip.putNextEntry(ZipEntry(name))
        zip.write(data)
        zip.closeEntry()
    }

    /** A Texture2D (no type tree, data in .resS) and a TextAsset in raw APK files, and a bundle with an LZ4 TextAsset. */
    private fun makeApk(): File {
        val pixels = ByteArray(2 * 2 * 4) { (it * 16).toByte() } // RGBA32, bottom row first
        val resS = ByteArray(64) + pixels
        val tex = Bytes()
            .alignedString("tex")
            .i32(0).bool(false).bool(false).align(4)
            .i32(2).i32(2).i32(16).i32(0).i32(4).i32(1)
            .bool(false).bool(false).bool(false).bool(false).align(4) // readable, preprocessed, ignore limit, streaming
            .i32(0) // streaming priority
            .i32(1).i32(2)
            .i32(1).i32(1).f32(0f).i32(0).i32(0).i32(0)
            .i32(0).i32(1)
            .i32(0).align(4)
            .i32(0) // image data size 0: streamed
            .i64(64).i32(16).alignedString("sharedassets0.assets.resS")
            .toByteArray()
        val text = Bytes().alignedString("config").i32(5).bytes("a=1\n\n".toByteArray()).align(4).toByteArray()
        val shared = SerializedFileWriter(22, "2021.3.5f1").write(listOf(TestObject(10, 28, tex), TestObject(11, 49, text)))
        val bundle = BundleWriter.write(files(), blockCompression = 2, infoCompression = 2, blockSize = 1 shl 15)
        val apk = File(tmp, "base.apk")
        ZipOutputStream(apk.outputStream()).use { z ->
            deflated(z, "classes.dex", ByteArray(100))
            stored(z, "assets/bin/Data/sharedassets0.assets", shared)
            stored(z, "assets/bin/Data/sharedassets0.assets.resS", resS)
            deflated(z, "assets/aa/Android/ui.bundle", bundle)
            // split parts are concatenated
            val split = serialized(17)
            stored(z, "assets/bin/Data/level1.split0", split.copyOfRange(0, 100))
            stored(z, "assets/bin/Data/level1.split1", split.copyOfRange(100, split.size))
            stored(z, "assets/bin/Data/old.unity3d", Bytes(bigEndian = true).cstr("UnityWeb").i32(3).bytes(ByteArray(40)).toByteArray())
        }
        return apk
    }

    @Test
    fun apkInventoryAndExport() {
        val apk = makeApk()
        val candidates = java.util.zip.ZipFile(apk).use { UnityApkScanner.scan(it) }
        assertEquals(
            setOf("sharedassets0.assets", "sharedassets0.assets.resS", "ui.bundle", "level1", "old.unity3d"),
            candidates.map { it.name }.toSet()
        )
        val log = ArrayList<String>()
        UnityAssetExtractor(File(tmp, "cache"), onLog = { log += it }).use { x ->
            val inv = x.listFromApks(listOf(apk))
            assertTrue(inv.problems.any { it.contains("UnityWeb") && it.contains("nao suportado") }, inv.problems.toString())
            assertEquals("2021.3.5f1", inv.unityVersion)
            val names = inv.assets.map { it.name }.toSet()
            assertTrue(names.containsAll(listOf("tex", "config", "readme", "blob")), names.toString())
            assertEquals(2 + 3 + 3, inv.assets.size)

            val out = File(tmp, "out")
            val summary = x.export(inv, emptySet(), out)
            assertEquals(8, summary.exported, summary.toString() + summary.errors)
            assertEquals(0, summary.failed)
            assertEquals("a=1\n\n", File(out, "TextAsset/config.txt").readText())
            assertEquals("hello bundle", File(out, "TextAsset/readme.txt").readText())
            val png = File(out, "Texture2D/tex.png")
            assertTrue(png.length() > 50)
            val decoded = PngTestUtil.decode(png.readBytes())
            assertEquals(2, decoded.width)
            // flipped: PNG row 0 is the file's last row (bytes 8..15)
            val pixels = ByteArray(16) { (it * 16).toByte() }
            assertContentEquals(pixels.copyOfRange(8, 16) + pixels.copyOfRange(0, 8), decoded.rgba)
            val manifest = File(out, "assets.json").readText()
            assertTrue(manifest.contains("\"status\":\"exportado\""))
            assertTrue(File(out, "summary.txt").readText().contains("exportados: 8"))
            assertContentEquals(ByteArray(256) { it.toByte() }, File(out, "TextAsset/binary.bytes").readBytes())
        }
    }

    @Test
    fun cancellationStopsTheExport() {
        val apk = makeApk()
        var allow = true
        UnityAssetExtractor(File(tmp, "cache2"), checkCancelled = { if (!allow) throw IOException("cancelado") }).use { x ->
            val inv = x.listFromApks(listOf(apk))
            allow = false
            assertFailsWith<IOException> { x.export(inv, emptySet(), File(tmp, "out2")) }
        }
    }

    @Test
    fun plainBundleFileIsAccepted() {
        val f = File(tmp, "x.bundle").apply { writeBytes(BundleWriter.write(files(), blockCompression = 2)) }
        UnityAssetExtractor(File(tmp, "cache3")).use { x ->
            val inv = x.listFromApks(listOf(f))
            assertEquals(3, inv.assets.size)
            assertNotNull(inv.files.firstOrNull { it.name == "CAB-0001.resS" })
        }
    }
}
