package com.trickhook.il2cpp.unity

import java.io.File
import java.nio.file.Files
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * IL2CPP player build shape: no type trees anywhere, the MonoScript lives in
 * globalgamemanagers.assets and the MonoBehaviour in level0 points at it via
 * an external reference; the field layout comes from the resolver.
 */
class MonoBehaviourExportTest {

    private val tmp: File = Files.createTempDirectory("unitymb").toFile()

    private class Simple(
        override val namespace: String,
        override val name: String,
        override val baseType: FieldType?,
        override val fields: List<ManagedField> = emptyList()
    ) : ManagedType {
        override val isValueType = false
        override val isEnum = false
        override val isAbstract = false
        override val isInterface = false
        override val isSerializable = false
        override val genericParameterCount = 0
        override val enumUnderlying: FieldType? = null
    }

    private val uobj = Simple("UnityEngine", "Object", null)
    private val mono = Simple("UnityEngine", "MonoBehaviour", FieldType.Named(Simple("UnityEngine", "Behaviour", FieldType.Named(Simple("UnityEngine", "Component", FieldType.Named(uobj))))))
    private val settings = Simple(
        "Game", "Settings", FieldType.Named(mono),
        listOf(
            ManagedField("volume", FieldType.Primitive(PrimitiveKind.SINGLE)),
            ManagedField("muted", FieldType.Primitive(PrimitiveKind.BOOL)),
            ManagedField("tags", FieldType.ArrayOf(FieldType.Str)),
            ManagedField("secret", FieldType.Primitive(PrimitiveKind.INT32), isPublic = false)
        )
    )
    private val broken = Simple("Game", "Broken", FieldType.Named(mono), listOf(ManagedField("x", FieldType.Primitive(PrimitiveKind.INT64))))

    private val resolver = object : MonoBehaviourTypeResolver {
        override fun resolve(assemblyName: String, namespace: String, className: String): ManagedType? = when {
            assemblyName == "Assembly-CSharp.dll" && className == "Settings" -> settings
            className == "Broken" -> broken
            else -> null
        }
    }

    private fun monoScript(cls: String) = Bytes()
        .alignedString(cls).i32(0).bytes(ByteArray(16))
        .alignedString(cls).alignedString("Game").alignedString("Assembly-CSharp.dll").toByteArray()

    private fun header(scriptFileId: Int, scriptPathId: Long, name: String) = Bytes()
        .i32(0).i64(1) // m_GameObject
        .u8(1).align(4)
        .i32(scriptFileId).i64(scriptPathId)
        .alignedString(name)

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

    @Test
    fun generatedLayoutIsUsedAndFailuresFallBackToRawBytes() {
        val ggm = SerializedFileWriter(22, "2021.3.5f1").write(
            listOf(TestObject(100, 115, monoScript("Settings")), TestObject(101, 115, monoScript("Broken")), TestObject(102, 115, monoScript("Missing")))
        )
        val good = header(1, 100, "AudioSettings").f32(0.75f).bool(true).align(4)
            .i32(2).alignedString("music").alignedString("sfx").toByteArray()
        val bad = header(1, 101, "").i32(7).toByteArray() // layout says 8 bytes, only 4 present
        val missing = header(1, 102, "Orphan").i32(1).toByteArray()
        val level = SerializedFileWriter(22, "2021.3.5f1", externals = listOf("globalgamemanagers.assets"))
            .write(listOf(TestObject(5, 114, good), TestObject(6, 114, bad), TestObject(7, 114, missing)))
        val apk = File(tmp, "game.apk")
        ZipOutputStream(apk.outputStream()).use { z ->
            stored(z, "assets/bin/Data/globalgamemanagers.assets", ggm)
            stored(z, "assets/bin/Data/level0", level)
        }
        UnityAssetExtractor(File(tmp, "cache"), typeResolver = resolver).use { x ->
            val inv = x.listFromApks(listOf(apk))
            assertEquals("Game.Settings", inv.assets.first { it.pathId == 5L }.script)
            val out = File(tmp, "out")
            val summary = x.export(inv, setOf("MonoBehaviour"), out)
            assertEquals(3, summary.exported, summary.errors.toString())
            val json = File(out, "MonoBehaviour/AudioSettings.json").readText()
            assertTrue(json.contains("\"@script\": \"Game.Settings\""), json)
            assertTrue(json.contains("\"volume\": 0.75"), json)
            assertTrue(json.contains("\"muted\": true"), json)
            assertTrue(json.contains("\"music\""), json)
            assertTrue(!json.contains("secret"), json)
            // Broken has no name: named after its class, raw because the layout did not fit
            assertEquals(4 + 8 + 4 + 12 + 4 + 4, File(out, "MonoBehaviour/Broken.bin").length().toInt())
            assertTrue(File(out, "MonoBehaviour/Orphan.bin").exists())
            val manifest = File(out, "assets.json").readText()
            assertTrue(manifest.contains("\"note\":\"bytes brutos: leitura falhou"), manifest)
            assertTrue(manifest.contains("nao encontrada nos metadados"), manifest)
            assertTrue(manifest.contains("\"status\":\"filtrado\""), manifest)
        }
    }
}
