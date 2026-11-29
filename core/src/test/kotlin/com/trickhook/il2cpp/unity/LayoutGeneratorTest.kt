package com.trickhook.il2cpp.unity

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A hand-made class model, standing in for IL2CPP metadata. */
private class FakeType(
    override val namespace: String,
    override val name: String,
    override val baseType: FieldType? = null,
    override val isValueType: Boolean = false,
    override val isEnum: Boolean = false,
    override val isAbstract: Boolean = false,
    override val isInterface: Boolean = false,
    override val isSerializable: Boolean = false,
    override val genericParameterCount: Int = 0,
    override val enumUnderlying: FieldType? = null
) : ManagedType {
    override val fields = ArrayList<ManagedField>()
    fun field(name: String, type: FieldType, public: Boolean = true, static: Boolean = false, readonly: Boolean = false,
              const: Boolean = false, nonSerialized: Boolean = false, serializeField: Boolean = false) = apply {
        fields += ManagedField(name, type, static, public, readonly, const, nonSerialized, serializeField)
    }
}

class LayoutGeneratorTest {

    private val int = FieldType.Primitive(PrimitiveKind.INT32)
    private val float = FieldType.Primitive(PrimitiveKind.SINGLE)
    private val bool = FieldType.Primitive(PrimitiveKind.BOOL)
    private val byte = FieldType.Primitive(PrimitiveKind.BYTE)

    private val obj = FakeType("System", "Object")
    private val uobj = FakeType("UnityEngine", "Object", FieldType.Named(obj))
    private val component = FakeType("UnityEngine", "Component", FieldType.Named(uobj))
    private val behaviour = FakeType("UnityEngine", "Behaviour", FieldType.Named(component))
    private val mono = FakeType("UnityEngine", "MonoBehaviour", FieldType.Named(behaviour)).field("m_CancellationTokenSource", FieldType.Other("x"), public = false)
    private val texture = FakeType("UnityEngine", "Texture", FieldType.Named(uobj))
    private val texture2d = FakeType("UnityEngine", "Texture2D", FieldType.Named(texture))
    private val vector3 = FakeType("UnityEngine", "Vector3", FieldType.Named(FakeType("System", "ValueType")), isValueType = true)
    private val list = FakeType("System.Collections.Generic", "List`1", FieldType.Named(obj), genericParameterCount = 1)
    private val dict = FakeType("System.Collections.Generic", "Dictionary`2", FieldType.Named(obj), genericParameterCount = 2, isSerializable = true)
    private val mode = FakeType("Game", "Mode", isValueType = true, isEnum = true, enumUnderlying = byte)

    private val stats = FakeType("Game", "Stats", FieldType.Named(obj), isSerializable = true)
        .field("hp", int)
        .field("hidden", int, public = false)
        .field("alive", bool, public = false, serializeField = true)
        .field("speed", float)
    private val notSerializable = FakeType("Game", "Plain", FieldType.Named(obj)).field("x", int)
    private val box = FakeType("Game", "Box`1", FieldType.Named(obj), isSerializable = true, genericParameterCount = 1)
        .field("value", FieldType.GenericParam(0))
        .field("items", FieldType.ArrayOf(FieldType.GenericParam(0)))

    private val playerBase = FakeType("Game", "PlayerBase", FieldType.Named(mono)).field("baseField", int)
    private val player = FakeType("Game", "Player", FieldType.Named(playerBase))
        .field("level", int)
        .field("title", FieldType.Str)
        .field("flag", bool)
        .field("small", byte)
        .field("counter", int, static = true)
        .field("MAX", int, const = true)
        .field("fixedId", int, readonly = true)
        .field("cache", int, nonSerialized = true)
        .field("secret", int, public = false)
        .field("pos", FieldType.Named(vector3))
        .field("icon", FieldType.Named(texture2d))
        .field("stats", FieldType.Named(stats))
        .field("plain", FieldType.Named(notSerializable))
        .field("party", FieldType.Named(list, listOf(FieldType.Named(stats))))
        .field("bytes", FieldType.ArrayOf(byte))
        .field("table", FieldType.Named(dict, listOf(FieldType.Str, int)))
        .field("mode", FieldType.Named(mode))
        .field("anything", FieldType.Other("object"))
        .field("nested", FieldType.Named(list, listOf(FieldType.Named(list, listOf(int)))))
        .field("grid", FieldType.ArrayOf(int, rank = 2))
        .field("box", FieldType.Named(box, listOf(FieldType.Str)))

    @Test
    fun followsUnitySerializationRules() {
        val tree = MonoBehaviourLayoutGenerator(22, UnityVersion.parse("2021.3.5f1")).generate(player)
        val names = tree.children.map { it.name }
        assertEquals(
            listOf(
                "m_GameObject", "m_Enabled", "m_Script", "m_Name",
                "baseField", "level", "title", "flag", "small", "pos", "icon", "stats", "party", "bytes", "mode", "box"
            ),
            names
        )
        assertEquals("PPtr<Texture2D>", tree.child("icon")!!.type)
        assertEquals("Vector3f", tree.child("pos")!!.type)
        assertEquals(listOf("hp", "alive", "speed"), tree.child("stats")!!.children.map { it.name })
        assertTrue(tree.child("flag")!!.isAligned)
        assertTrue(tree.child("small")!!.isAligned)
        assertTrue(!tree.child("level")!!.isAligned)
        assertEquals("SInt32", tree.child("mode")!!.type)
        // array of bytes: elements packed, the array aligned
        val bytesArray = tree.child("bytes")!!.children[0]
        assertTrue(bytesArray.isAligned)
        assertTrue(!bytesArray.children[1].isAligned)
        // generic serializable class: T replaced by string
        assertEquals(listOf("value", "items"), tree.child("box")!!.children.map { it.name })
        assertEquals("string", tree.child("box")!!.child("value")!!.type)
        assertNull(tree.child("table"))
    }

    @Test
    fun generatedLayoutReadsWhatUnityWrites() {
        val tree = MonoBehaviourLayoutGenerator(22, UnityVersion.parse("2021.3.5f1")).generate(player)
        val data = Bytes()
            .i32(0).i64(5) // m_GameObject
            .u8(1).align(4) // m_Enabled
            .i32(1).i64(77) // m_Script
            .alignedString("Hero")
            .i32(9) // baseField
            .i32(12) // level
            .alignedString("Sir")
            .bool(true).align(4)
            .u8(200).align(4)
            .f32(1f).f32(2f).f32(3f)
            .i32(2).i64(1234) // icon
            .i32(100).bool(true).align(4).f32(4.5f) // stats
            .i32(2).i32(1).bool(false).align(4).f32(1f).i32(2).bool(true).align(4).f32(2f) // party
            .i32(3).u8(1).u8(2).u8(3).align(4) // bytes
            .i32(2) // mode (enums are 32 bit)
            .alignedString("boxed").i32(2).alignedString("p").alignedString("q") // box<string>
            .toByteArray()
        val reader = UnityReader(ArrayData(data))
        val v = TypeTreeReader().read(tree, reader)
        assertEquals(data.size.toLong(), reader.position, "todo o objeto foi consumido")
        assertEquals("Hero", v["m_Name"])
        assertEquals(12, v["level"])
        assertEquals("Sir", v["title"])
        assertEquals(true, v["flag"])
        assertEquals(200, v["small"])
        assertEquals(mapOf("x" to 1f, "y" to 2f, "z" to 3f), v["pos"])
        assertEquals(mapOf<String, Any>("m_FileID" to 2, "m_PathID" to 1234L), v["icon"])
        assertEquals(mapOf("hp" to 100, "alive" to true, "speed" to 4.5f), v["stats"])
        assertEquals(2, (v["party"] as List<*>).size)
        assertContentEquals(byteArrayOf(1, 2, 3), v["bytes"] as ByteArray)
        assertEquals(2, v["mode"])
        assertEquals(mapOf("value" to "boxed", "items" to listOf("p", "q")), v["box"])
    }

    @Test
    fun recursionIsCappedAndOldPPtrsAre32Bit() {
        val node = FakeType("Game", "Node", FieldType.Named(obj), isSerializable = true)
        node.field("value", int)
        node.field("child", FieldType.Named(node))
        val holder = FakeType("Game", "Holder", FieldType.Named(mono)).field("root", FieldType.Named(node))
        val tree = MonoBehaviourLayoutGenerator(13, UnityVersion.parse("5.6.0f1"), maxDepth = 3).generate(holder)
        var depth = 0
        var n: TypeTreeNode? = tree.child("root")
        while (n != null) {
            depth++
            n = n.child("child")
        }
        assertEquals(3, depth)
        assertEquals("int", tree.child("m_Script")!!.child("m_PathID")!!.type)
    }

    @Test
    fun hiddenBaseFieldsAndDelegatesAreSkipped() {
        val multicast = FakeType("System", "MulticastDelegate", FieldType.Named(obj), isSerializable = true)
        val callback = FakeType("Game", "Callback", FieldType.Named(multicast), isSerializable = true)
        val base = FakeType("Game", "Base", FieldType.Named(mono)).field("speed", int).field("id", int)
        val derived = FakeType("Game", "Derived", FieldType.Named(base))
            .field("speed", float)
            .field("onDone", FieldType.Named(callback))
        val tree = MonoBehaviourLayoutGenerator(22, UnityVersion.parse("2021.3.5f1")).generate(derived)
        assertEquals(listOf("id", "speed"), tree.children.drop(4).map { it.name })
        assertEquals("float", tree.child("speed")!!.type)
    }

    @Test
    fun builtinStructs() {
        val ue = { n: String -> FakeType("UnityEngine", n, isValueType = true) }
        val t = FakeType("Game", "Look", FieldType.Named(mono))
            .field("c", FieldType.Named(ue("Color")))
            .field("c32", FieldType.Named(ue("Color32")))
            .field("r", FieldType.Named(ue("Rect")))
            .field("b", FieldType.Named(ue("Bounds")))
            .field("m", FieldType.Named(ue("Matrix4x4")))
            .field("mask", FieldType.Named(ue("LayerMask")))
            .field("curve", FieldType.Named(FakeType("UnityEngine", "AnimationCurve", isSerializable = true)))
        val tree = MonoBehaviourLayoutGenerator(22, UnityVersion.parse("2021.3.5f1")).generate(t)
        assertEquals(16, tree.child("m")!!.children.size)
        assertEquals("e00", tree.child("m")!!.children[0].name)
        assertEquals(listOf("m_Center", "m_Extent"), tree.child("b")!!.children.map { it.name })
        assertEquals(listOf("m_Curve", "m_PreInfinity", "m_PostInfinity", "m_RotationOrder"), tree.child("curve")!!.children.map { it.name })
        assertEquals("unsigned int", tree.child("mask")!!.children[0].type)
    }
}
