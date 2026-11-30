package com.trickhook.il2cpp.unity

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The hand readers (used when a player build strips type trees) against
 * objects laid out with Unity's real type trees for 5.6 to 6000.0. The
 * fixtures in resources/unity/layouts were written by UnityPy 1.25.4
 * (`write_typetree` with the class trees of its bundled TPK database); see
 * index.tsv for the expected values.
 */
class HandReaderLayoutTest {

    private fun resource(name: String): ByteArray =
        javaClass.getResourceAsStream("/unity/layouts/$name")!!.use { it.readBytes() }

    @Test
    fun handReadersMatchRealLayouts() {
        val index = String(resource("index.tsv")).lines().filter { it.isNotBlank() }
        assertEquals(54, index.size)
        val failures = ArrayList<String>()
        for (line in index) {
            val (file, version, classIdText, expectText) = line.split('\t')
            val classId = classIdText.toInt()
            val expect = expectText.split(';').associate { it.substringBefore('=') to it.substringAfter('=') }
            val serializedVersion = if (UnityVersion.parse(version).major >= 2020) 22 else 17
            val bytes = SerializedFileWriter(serializedVersion, version).write(listOf(TestObject(1, classId, resource(file))))
            val sf = SerializedFile(ArrayData(bytes), "layout.assets")
            val obj = sf.objectById(1)!!
            try {
                val m = ObjectReading.read(sf, obj, null)
                for ((k, v) in expect) {
                    when (k) {
                        "image" -> assertEquals(v.toInt(), (m["image data"] as ByteArray).size, k)
                        "stream" -> {
                            @Suppress("UNCHECKED_CAST")
                            val s = m["m_StreamData"] as Map<String, Any?>
                            assertEquals(v, "${s["path"]},${s["offset"]},${s["size"]}", k)
                        }
                        "script" -> if (classId == ClassIds.TEXT_ASSET) {
                            assertEquals(v, String(m["m_Script"] as ByteArray), k)
                        } else {
                            @Suppress("UNCHECKED_CAST")
                            val p = m["m_Script"] as Map<String, Any?>
                            assertEquals(v, "${p["m_FileID"]},${p["m_PathID"]}", k)
                        }
                        "resource" -> {
                            @Suppress("UNCHECKED_CAST")
                            val r = m["m_Resource"] as Map<String, Any?>
                            assertEquals(v, "${r["m_Source"]},${r["m_Offset"]},${r["m_Size"]}", k)
                        }
                        else -> assertEquals(v, m[k].toString(), k)
                    }
                }
                if (classId == ClassIds.MONO_BEHAVIOUR) {
                    // the header must end exactly where the script's own fields would start
                    val r = sf.reader(obj)
                    HandReaders.monoBehaviourHeader(r, sf)
                    assertEquals(obj.byteStart + obj.byteSize, r.position, "fim do cabecalho")
                }
            } catch (e: Throwable) {
                failures += "$file: ${e.message}"
            }
        }
        assertTrue(failures.isEmpty(), failures.joinToString("\n"))
    }
}
