package com.trickhook.il2cpp.unity

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SerializedFileTest {

    /** A made-up class exercising every reader path: alignment, arrays, map, PPtr, TypelessData. */
    private val sampleTree = node(
        "Sample", "Base", -1, false,
        stringNode("m_Name"),
        node("bool", "m_Flag", 1, align = true),
        node("int", "m_Count", 4),
        node("UInt8", "m_Small", 1),
        node("SInt16", "m_Short", 2, align = true),
        node("float", "m_Ratio", 4),
        arrayNode("m_Ints", node("int", "data", 4)),
        arrayNode("m_Bools", node("bool", "data", 1)),
        arrayNode("m_Names", stringNode("data")),
        node("map", "m_Map", -1, false,
            TypeTreeNode("Array", "Array", -1, typeFlags = 1, metaFlag = TypeTreeNode.ALIGN_FLAG)
                .add(TypeTreeNode("int", "size", 4))
                .add(node("pair", "data", -1, false, stringNode("first"), node("int", "second", 4)))
        ),
        node("PPtr<Texture2D>", "m_Texture", 12, false, node("int", "m_FileID", 4), node("SInt64", "m_PathID", 8)),
        node("TypelessData", "m_Blob", -1, true, node("int", "size", 4), node("UInt8", "data", 1)),
        node("SInt64", "m_Last", 8)
    )

    private fun sampleData(): ByteArray = Bytes()
        .alignedString("hello")
        .bool(true).align(4)
        .i32(42)
        .u8(7)
        .i16(-3).align(4)
        .f32(1.5f)
        .i32(3).i32(10).i32(20).i32(30)
        .i32(3).bool(true).bool(false).bool(true).align(4)
        .i32(2).alignedString("a").alignedString("bcd")
        .i32(2).alignedString("k1").i32(100).alignedString("k2").i32(200)
        .i32(1).i64(-77L)
        .i32(3).bytes(byteArrayOf(9, 8, 7)).align(4)
        .i64(0x0102030405060708L)
        .toByteArray()

    private fun textAssetTree() = node("TextAsset", "Base", -1, false, stringNode("m_Name"), stringNode("m_Script"))

    private fun textAssetData(name: String, script: String) = Bytes().alignedString(name).alignedString(script).toByteArray()

    @Test
    fun commonStringOffsetsMatchUnity() {
        assertEquals("AABB", CommonStrings.get(0))
        assertEquals("int", CommonStrings.get(222))
        assertEquals("string", CommonStrings.get(840))
        assertEquals("m_Name", CommonStrings.get(427))
        assertEquals("TypelessData", CommonStrings.get(894))
        assertEquals("FileSize", CommonStrings.get(1152))
        assertEquals("Hash128", CommonStrings.get(1161))
    }

    private fun parse(version: Int, unity: String = "2021.3.5f1"): SerializedFile {
        val bytes = SerializedFileWriter(
            version, unity,
            trees = mapOf(1000 to sampleTree, 49 to textAssetTree()),
            externals = listOf("archive:/CAB-other/CAB-other", "globalgamemanagers.assets")
        ).write(
            listOf(
                TestObject(1, 1000, sampleData()),
                TestObject(-5, 49, textAssetData("notes", "line1\nline2")),
                TestObject(Long.MAX_VALUE, 49, textAssetData("big", "x".repeat(5000)))
            )
        )
        assertEquals(version, SerializedFile.sniff(bytes.copyOf(48), bytes.size.toLong()))
        return SerializedFile(ArrayData(bytes), "test.assets")
    }

    private fun checkSample(sf: SerializedFile) {
        val obj = sf.objectById(1)!!
        assertEquals(1000, obj.classId)
        val v = TypeTreeReader().read(obj.type!!.tree!!, sf.reader(obj))
        assertEquals("hello", v["m_Name"])
        assertEquals(true, v["m_Flag"])
        assertEquals(42, v["m_Count"])
        assertEquals(7, v["m_Small"])
        assertEquals((-3).toShort(), v["m_Short"])
        assertEquals(1.5f, v["m_Ratio"])
        assertContentEquals(intArrayOf(10, 20, 30), v["m_Ints"] as IntArray)
        assertContentEquals(booleanArrayOf(true, false, true), v["m_Bools"] as BooleanArray)
        assertEquals(listOf("a", "bcd"), v["m_Names"])
        assertEquals(listOf(Pair("k1", 100), Pair("k2", 200)), v["m_Map"])
        assertEquals(mapOf<String, Any>("m_FileID" to 1, "m_PathID" to -77L), v["m_Texture"])
        assertContentEquals(byteArrayOf(9, 8, 7), v["m_Blob"] as ByteArray)
        assertEquals(0x0102030405060708L, v["m_Last"])
    }

    @Test
    fun version22WithTypeTrees() {
        val sf = parse(22)
        assertEquals(22, sf.version)
        assertEquals("2021.3.5f1", sf.unityVersionString)
        assertEquals(13, sf.targetPlatform)
        assertTrue(sf.enableTypeTree)
        assertEquals(3, sf.objects.size)
        assertEquals(listOf("CAB-other", "globalgamemanagers.assets"), sf.externals.map { it.fileName })
        assertEquals("CAB-other", sf.externalFor(1)?.fileName)
        assertNull(sf.externalFor(0))
        checkSample(sf)
        val big = sf.objectById(Long.MAX_VALUE)!!
        val m = TypeTreeReader().read(big.type!!.tree!!, sf.reader(big))
        assertEquals("big", m["m_Name"])
        assertEquals("x".repeat(5000), m["m_Script"])
        assertEquals("notes", ObjectReading.name(sf, sf.objectById(-5)!!))
    }

    @Test
    fun version17WithTypeTrees() {
        val sf = parse(17, "2017.4.40f1")
        assertEquals(17, sf.version)
        assertEquals(2017, sf.unityVersion.major)
        checkSample(sf)
        // the type tree round trips through the blob format, including the common string table
        val tree = sf.objectById(1)!!.type!!.tree!!
        assertEquals(sampleTree.dump(), tree.dump())
    }

    @Test
    fun largeStringsBecomeBlobRefs() {
        val sf = parse(22)
        val big = sf.objectById(Long.MAX_VALUE)!!
        val m = TypeTreeReader(inlineLimit = 100).read(big.type!!.tree!!, sf.reader(big))
        val ref = m["m_Script"] as BlobRef
        assertEquals(5000L, ref.length)
        assertEquals("x".repeat(5000), String(ref.load()))
    }

    @Test
    fun badObjectIsAnErrorNotACrash() {
        // array size larger than the object: must fail cleanly
        val tree = node("Bad", "Base", -1, false, arrayNode("m_Ints", node("int", "data", 4)))
        val data = Bytes().i32(1_000_000).i32(1).toByteArray()
        val bytes = SerializedFileWriter(22, trees = mapOf(1001 to tree)).write(listOf(TestObject(9, 1001, data)))
        val sf = SerializedFile(ArrayData(bytes), "bad.assets")
        val obj = sf.objectById(9)!!
        assertFailsWith<java.io.IOException> { TypeTreeReader().read(obj.type!!.tree!!, sf.reader(obj)) }
    }

    @Test
    fun withoutTypeTreesHandReadersWork() {
        val tex = Bytes()
            .alignedString("icon")
            .i32(0).bool(false).bool(false).align(4) // Texture: fallback format, downscale, alpha optional
            .i32(2).i32(2).i32(16) // width, height, complete size
            .i32(0) // mips stripped
            .i32(4) // RGBA32
            .i32(1) // mip count
            .bool(false).bool(false).bool(false).align(4) // readable, preprocessed, ignore limit (+align, 2022.2+)
            .alignedString("") // mipmap limit group
            .bool(false).align(4) // streaming mipmaps
            .i32(0) // streaming priority
            .i32(1).i32(2) // image count, dimension
            .i32(1).i32(1).f32(0f).i32(0).i32(0).i32(0) // texture settings
            .i32(0).i32(1) // lightmap format, color space
            .i32(0).align(4) // platform blob
            .i32(16).bytes(ByteArray(16) { it.toByte() })
            .toByteArray()
        val bytes = SerializedFileWriter(22, "2022.3.10f1").write(listOf(TestObject(3, 28, tex)))
        val sf = SerializedFile(ArrayData(bytes), "level0")
        assertTrue(!sf.enableTypeTree)
        val obj = sf.objectById(3)!!
        assertNull(obj.type!!.tree)
        val m = ObjectReading.read(sf, obj, null)
        assertEquals("icon", m["m_Name"])
        assertEquals(2, m["m_Width"])
        assertEquals(4, m["m_TextureFormat"])
        assertContentEquals(ByteArray(16) { it.toByte() }, m["image data"] as ByteArray)
        assertEquals("icon", ObjectReading.name(sf, obj))
    }

    @Test
    fun rejectsUnsupportedVersions() {
        val bytes = SerializedFileWriter(22).write(listOf(TestObject(1, 49, textAssetData("a", "b"))))
        bytes[8 + 3] = 30 // version 30
        assertFailsWith<UnsupportedFormatException> { SerializedFile(ArrayData(bytes), "x") }
        assertNotNull(UnityFsBundle.sniff("UnityWeb\u0000xxxx".toByteArray()))
    }
}
