package com.trickhook.il2cpp.unity

/**
 * A model of managed types just rich enough to apply Unity's serialization
 * rules. It is an interface so the generator can be tested with a hand-made
 * class model; [Il2CppScriptResolver] backs it with IL2CPP metadata.
 */
interface MonoBehaviourTypeResolver {
    /** The class a MonoScript names, or null when it is not in the metadata. */
    fun resolve(assemblyName: String, namespace: String, className: String): ManagedType?
}

interface ManagedType {
    val namespace: String
    val name: String
    val fullName: String get() = if (namespace.isEmpty()) name else "$namespace.$name"
    val isValueType: Boolean
    val isEnum: Boolean
    val isAbstract: Boolean
    val isInterface: Boolean
    /** `[Serializable]` (TYPE_ATTRIBUTE_SERIALIZABLE). */
    val isSerializable: Boolean
    val genericParameterCount: Int
    /** Base class with its generic arguments, null for System.Object. */
    val baseType: FieldType?
    /** Underlying primitive of an enum. */
    val enumUnderlying: FieldType?
    val fields: List<ManagedField>
}

class ManagedField(
    val name: String,
    val type: FieldType,
    val isStatic: Boolean = false,
    val isPublic: Boolean = true,
    val isInitOnly: Boolean = false,
    val isLiteral: Boolean = false,
    /** `[NonSerialized]` (FIELD_ATTRIBUTE_NOT_SERIALIZED). */
    val isNotSerialized: Boolean = false,
    val hasSerializeField: Boolean = false,
    val hasSerializeReference: Boolean = false
)

enum class PrimitiveKind(val unityType: String, val size: Int) {
    BOOL("bool", 1),
    CHAR("UInt16", 2),
    SBYTE("SInt8", 1),
    BYTE("UInt8", 1),
    INT16("SInt16", 2),
    UINT16("UInt16", 2),
    INT32("int", 4),
    UINT32("unsigned int", 4),
    INT64("SInt64", 8),
    UINT64("UInt64", 8),
    SINGLE("float", 4),
    DOUBLE("double", 8)
}

sealed class FieldType {
    data class Primitive(val kind: PrimitiveKind) : FieldType()
    object Str : FieldType()
    /** A class, struct or enum, with generic arguments when it is a generic instance. */
    class Named(val type: ManagedType, val args: List<FieldType> = emptyList()) : FieldType()
    class ArrayOf(val element: FieldType, val rank: Int = 1) : FieldType()
    /** `T` of the enclosing generic class. */
    data class GenericParam(val index: Int) : FieldType()
    /** object, pointers, method generic parameters, delegates' natives: never serialized. */
    data class Other(val what: String) : FieldType()
}

class LayoutException(message: String) : Exception(message)

/**
 * Builds the type tree Unity would have written for a MonoBehaviour (or
 * ScriptableObject) class, so the generic [TypeTreeReader] can read IL2CPP
 * builds whose files carry no type trees.
 *
 * Rules followed (Unity's serializer):
 *  - instance fields that are public or `[SerializeField]`, never static,
 *    const, readonly or `[NonSerialized]`; base class fields first;
 *  - primitives, string, enums (always a 32 bit int), references to
 *    UnityEngine.Object descendants (PPtr), `[Serializable]` classes and
 *    structs (inline, recursively), one-dimensional arrays and `List<T>` of
 *    those, and the built-in structs (Vector2/3/4, Quaternion, Color, Color32,
 *    Rect, Bounds, Matrix4x4, LayerMask, AnimationCurve, Gradient, ...);
 *  - fields of any other type are not serialized and are skipped;
 *  - bool, byte, sbyte, char, short and ushort fields, strings and arrays are
 *    followed by alignment to 4;
 *  - nesting deeper than [maxDepth] is not serialized.
 */
class MonoBehaviourLayoutGenerator(
    /** SerializedFile format version: PPtr path ids are 32 bit before 14. */
    private val serializedVersion: Int,
    private val unityVersion: UnityVersion,
    private val maxDepth: Int = 10
) {
    private val align = TypeTreeNode.ALIGN_FLAG

    fun generate(type: ManagedType): TypeTreeNode {
        val root = TypeTreeNode("MonoBehaviour", "Base")
        root.add(pptr("GameObject", "m_GameObject"))
        root.add(TypeTreeNode("UInt8", "m_Enabled", 1, metaFlag = align))
        root.add(pptr("MonoScript", "m_Script"))
        root.add(stringNode("m_Name"))
        val state = State()
        addFields(root, type, emptyList(), 0, state)
        if (state.usesReferences) root.add(TypeTreeNode("ManagedReferencesRegistry", "references"))
        return root
    }

    private class State {
        var usesReferences = false
    }

    private fun pptr(target: String, name: String): TypeTreeNode {
        val node = TypeTreeNode("PPtr<$target>", name, 12)
        node.add(TypeTreeNode("int", "m_FileID", 4))
        node.add(if (serializedVersion < 14) TypeTreeNode("int", "m_PathID", 4) else TypeTreeNode("SInt64", "m_PathID", 8))
        return node
    }

    private fun stringNode(name: String): TypeTreeNode {
        val node = TypeTreeNode("string", name, -1, metaFlag = align)
        val array = TypeTreeNode("Array", "Array", -1, typeFlags = 1, metaFlag = align)
        array.add(TypeTreeNode("int", "size", 4))
        array.add(TypeTreeNode("char", "data", 1))
        node.add(array)
        return node
    }

    private fun arrayNode(name: String, element: TypeTreeNode): TypeTreeNode {
        val node = TypeTreeNode("vector", name, -1, metaFlag = align)
        val array = TypeTreeNode("Array", "Array", -1, typeFlags = 1, metaFlag = align)
        array.add(TypeTreeNode("int", "size", 4))
        array.add(element.renamed("data"))
        node.add(array)
        return node
    }

    private fun TypeTreeNode.renamed(newName: String): TypeTreeNode =
        TypeTreeNode(type, newName, byteSize, typeFlags, metaFlag, version, index, children)

    private fun TypeTreeNode.withoutAlign(): TypeTreeNode =
        TypeTreeNode(type, name, byteSize, typeFlags, metaFlag and align.inv(), version, index, children)

    /** Appends the serialized fields of [type] (base classes first) to [parent]. */
    private fun addFields(parent: TypeTreeNode, type: ManagedType, args: List<FieldType>, depth: Int, state: State) {
        val chain = ArrayList<Pair<ManagedType, List<FieldType>>>()
        var current: Pair<ManagedType, List<FieldType>>? = type to args
        var guard = 0
        while (current != null && guard++ < 32) {
            val (t, a) = current
            if (t.fullName in STOP_TYPES) break
            chain += current
            current = (t.baseType as? FieldType.Named)?.let { base ->
                base.type to base.args.map { substitute(it, a) }
            }
        }
        val reversed = chain.asReversed()
        for ((level, entry) in reversed.withIndex()) {
            val (t, a) = entry
            // a field re-declared further down the hierarchy hides the base one
            val hidden = reversed.drop(level + 1).flatMapTo(HashSet()) { d -> d.first.fields.map { it.name } }
            for (field in t.fields) {
                if (!isSerializedField(field)) continue
                if (field.name in hidden) continue
                if (field.hasSerializeReference) {
                    state.usesReferences = true
                    parent.add(referenceNode(field.name))
                    continue
                }
                val node = nodeFor(field.name, substitute(field.type, a), depth, state) ?: continue
                parent.add(node)
            }
        }
    }

    private fun referenceNode(name: String): TypeTreeNode {
        val node = TypeTreeNode("managedReference", name, -1)
        if (unityVersion.atLeast(2021, 2)) node.add(TypeTreeNode("SInt64", "rid", 8))
        else node.add(TypeTreeNode("int", "id", 4))
        return node
    }

    private fun isSerializedField(f: ManagedField): Boolean {
        if (f.isStatic || f.isLiteral || f.isInitOnly || f.isNotSerialized) return false
        return f.isPublic || f.hasSerializeField || f.hasSerializeReference
    }

    private fun substitute(t: FieldType, args: List<FieldType>): FieldType = when (t) {
        is FieldType.GenericParam -> args.getOrNull(t.index) ?: t
        is FieldType.ArrayOf -> FieldType.ArrayOf(substitute(t.element, args), t.rank)
        is FieldType.Named -> if (t.args.isEmpty()) t else FieldType.Named(t.type, t.args.map { substitute(it, args) })
        else -> t
    }

    /** The node for one value of type [t], or null when Unity would not serialize it. */
    private fun nodeFor(name: String, t: FieldType, depth: Int, state: State): TypeTreeNode? {
        when (t) {
            is FieldType.Primitive -> return primitive(name, t.kind)
            FieldType.Str -> return stringNode(name)
            is FieldType.ArrayOf -> {
                if (t.rank != 1) return null
                return arrayOf(name, t.element, depth, state)
            }
            is FieldType.Named -> {
                val type = t.type
                if (type.fullName == "System.Collections.Generic.List`1" || (type.fullName.startsWith("System.Collections.Generic.List") && type.genericParameterCount == 1)) {
                    val element = t.args.singleOrNull() ?: return null
                    return arrayOf(name, element, depth, state)
                }
                if (type.isEnum) {
                    // Unity writes every enum as a 32 bit int, whatever its underlying type (as AssetStudio models it)
                    return TypeTreeNode("SInt32", name, 4)
                }
                builtin(name, type)?.let { return it }
                if (isUnityObject(type)) return pptr(type.name.substringBefore('`'), name)
                if (type.isInterface || type.isAbstract) return null
                if (isDelegate(type)) return null
                if (!type.isSerializable) return null
                if (type.namespace == "System" || type.namespace.startsWith("System.")) return null
                if (type.genericParameterCount > 0 && t.args.size != type.genericParameterCount) return null
                if (type.genericParameterCount > 0 && !unityVersion.atLeast(2020, 1)) return null
                if (depth + 1 > maxDepth) return null
                val node = TypeTreeNode(type.name.substringBefore('`'), name, -1)
                addFields(node, type, t.args, depth + 1, state)
                return node
            }
            is FieldType.GenericParam, is FieldType.Other -> return null
        }
    }

    private fun arrayOf(name: String, element: FieldType, depth: Int, state: State): TypeTreeNode? {
        // Unity does not serialize nested collections.
        if (element is FieldType.ArrayOf) return null
        if (element is FieldType.Named && element.type.fullName.startsWith("System.Collections.Generic.List")) return null
        val inner = nodeFor("data", element, depth, state) ?: return null
        // Elements are packed; only the array as a whole is aligned.
        return arrayNode(name, if (inner.type == "string") inner else inner.withoutAlign())
    }

    private fun primitive(name: String, kind: PrimitiveKind): TypeTreeNode =
        TypeTreeNode(kind.unityType, name, kind.size, metaFlag = if (kind.size < 4) align else 0)

    private fun isUnityObject(type: ManagedType): Boolean {
        var t: ManagedType? = type
        var guard = 0
        while (t != null && guard++ < 64) {
            if (t.fullName == "UnityEngine.Object") return true
            t = (t.baseType as? FieldType.Named)?.type
        }
        return false
    }

    private fun isDelegate(type: ManagedType): Boolean {
        var t: ManagedType? = type
        var guard = 0
        while (t != null && guard++ < 64) {
            if (t.fullName == "System.MulticastDelegate" || t.fullName == "System.Delegate") return true
            t = (t.baseType as? FieldType.Named)?.type
        }
        return false
    }

    private fun floats(type: String, name: String, vararg fields: String): TypeTreeNode {
        val node = TypeTreeNode(type, name, 4 * fields.size)
        for (f in fields) node.add(TypeTreeNode("float", f, 4))
        return node
    }

    private fun ints(type: String, name: String, vararg fields: String): TypeTreeNode {
        val node = TypeTreeNode(type, name, 4 * fields.size)
        for (f in fields) node.add(TypeTreeNode("int", f, 4))
        return node
    }

    /** Unity's native structs, laid out as the engine serializes them. */
    private fun builtin(name: String, type: ManagedType): TypeTreeNode? = when (type.fullName) {
        "UnityEngine.Vector2" -> floats("Vector2f", name, "x", "y")
        "UnityEngine.Vector3" -> floats("Vector3f", name, "x", "y", "z")
        "UnityEngine.Vector4" -> floats("Vector4f", name, "x", "y", "z", "w")
        "UnityEngine.Quaternion" -> floats("Quaternionf", name, "x", "y", "z", "w")
        "UnityEngine.Color" -> floats("ColorRGBA", name, "r", "g", "b", "a")
        "UnityEngine.Rect" -> floats("Rectf", name, "x", "y", "width", "height")
        "UnityEngine.Vector2Int" -> ints("int2_storage", name, "x", "y")
        "UnityEngine.Vector3Int" -> ints("int3_storage", name, "x", "y", "z")
        "UnityEngine.RectInt" -> ints("RectInt", name, "x", "y", "width", "height")
        "UnityEngine.RectOffset" -> ints("RectOffset", name, "m_Left", "m_Right", "m_Top", "m_Bottom")
        "UnityEngine.Color32" -> TypeTreeNode("ColorRGBA", name, 4).add(TypeTreeNode("unsigned int", "rgba", 4))
        "UnityEngine.LayerMask" -> TypeTreeNode("BitField", name, 4).add(TypeTreeNode("unsigned int", "m_Bits", 4))
        "UnityEngine.Bounds" -> TypeTreeNode("AABB", name, 24)
            .add(floats("Vector3f", "m_Center", "x", "y", "z"))
            .add(floats("Vector3f", "m_Extent", "x", "y", "z"))
        "UnityEngine.BoundsInt" -> TypeTreeNode("BoundsInt", name, 24)
            .add(ints("int3_storage", "m_Position", "x", "y", "z"))
            .add(ints("int3_storage", "m_Size", "x", "y", "z"))
        "UnityEngine.Matrix4x4" -> {
            val node = TypeTreeNode("Matrix4x4f", name, 64)
            for (r in 0..3) for (c in 0..3) node.add(TypeTreeNode("float", "e$r$c", 4))
            node
        }
        "UnityEngine.AnimationCurve" -> animationCurve(name)
        "UnityEngine.Gradient" -> gradient(name)
        "UnityEngine.GUIStyle" -> guiStyle(name)
        "UnityEngine.PropertyName" -> TypeTreeNode("PropertyName", name, -1).add(stringNode("id"))
        "UnityEngine.Rendering.SphericalHarmonicsL2" -> {
            val node = TypeTreeNode("SphericalHarmonicsL2", name, 108)
            for (i in 0 until 27) node.add(TypeTreeNode("float", "sh[%2d]".format(i), 4))
            node
        }
        "UnityEngine.Hash128" -> {
            val node = TypeTreeNode("Hash128", name, 16)
            for (i in 0 until 16) node.add(TypeTreeNode("UInt8", "bytes[$i]", 1))
            node
        }
        else -> null
    }

    private fun animationCurve(name: String): TypeTreeNode {
        val key = TypeTreeNode("Keyframe", "data", -1)
        key.add(TypeTreeNode("float", "time", 4))
        key.add(TypeTreeNode("float", "value", 4))
        key.add(TypeTreeNode("float", "inSlope", 4))
        key.add(TypeTreeNode("float", "outSlope", 4))
        if (unityVersion.atLeast(2018, 1)) {
            key.add(TypeTreeNode("int", "weightedMode", 4))
            key.add(TypeTreeNode("float", "inWeight", 4))
            key.add(TypeTreeNode("float", "outWeight", 4))
        }
        val node = TypeTreeNode("AnimationCurve", name, -1)
        node.add(arrayNode("m_Curve", key))
        node.add(TypeTreeNode("int", "m_PreInfinity", 4))
        node.add(TypeTreeNode("int", "m_PostInfinity", 4))
        if (unityVersion.atLeast(5, 3)) node.add(TypeTreeNode("int", "m_RotationOrder", 4))
        return node
    }

    private fun gradient(name: String): TypeTreeNode {
        val node = TypeTreeNode("Gradient", name, -1)
        for (i in 0..7) {
            if (unityVersion.atLeast(5, 6)) node.add(floats("ColorRGBA", "key$i", "r", "g", "b", "a"))
            else node.add(TypeTreeNode("ColorRGBA", "key$i", 4).add(TypeTreeNode("unsigned int", "rgba", 4)))
        }
        for (i in 0..7) node.add(TypeTreeNode("UInt16", "ctime$i", 2))
        for (i in 0..7) node.add(TypeTreeNode("UInt16", "atime$i", 2))
        // layouts checked against the engine type trees (LineRenderer.colorGradient) for 5.6 to 6000.0
        if (unityVersion.atLeast(2022, 2)) {
            node.add(TypeTreeNode("UInt8", "m_Mode", 1))
            node.add(TypeTreeNode("SInt8", "m_ColorSpace", 1))
        } else if (unityVersion.atLeast(5, 5)) {
            node.add(TypeTreeNode("int", "m_Mode", 4))
        }
        node.add(TypeTreeNode("UInt8", "m_NumColorKeys", 1))
        node.add(TypeTreeNode("UInt8", "m_NumAlphaKeys", 1, metaFlag = align))
        return node
    }

    /** GUIStyle as Unity 4+ serializes it (AssetStudio's SerializedTypeHelper layout). */
    private fun guiStyle(name: String): TypeTreeNode {
        val node = TypeTreeNode("GUIStyle", name, -1)
        node.add(stringNode("m_Name"))
        for (state in listOf("m_Normal", "m_Hover", "m_Active", "m_Focused", "m_OnNormal", "m_OnHover", "m_OnActive", "m_OnFocused")) {
            node.add(TypeTreeNode("GUIStyleState", state, -1).add(pptr("Texture2D", "m_Background")).add(floats("ColorRGBA", "m_TextColor", "r", "g", "b", "a")))
        }
        for (r in listOf("m_Border", "m_Margin", "m_Padding", "m_Overflow")) node.add(ints("RectOffset", r, "m_Left", "m_Right", "m_Top", "m_Bottom"))
        node.add(pptr("Font", "m_Font"))
        node.add(TypeTreeNode("int", "m_FontSize", 4))
        node.add(TypeTreeNode("int", "m_FontStyle", 4))
        node.add(TypeTreeNode("int", "m_Alignment", 4))
        node.add(TypeTreeNode("bool", "m_WordWrap", 1))
        node.add(TypeTreeNode("bool", "m_RichText", 1, metaFlag = align))
        node.add(TypeTreeNode("int", "m_TextClipping", 4))
        node.add(TypeTreeNode("int", "m_ImagePosition", 4))
        node.add(floats("Vector2f", "m_ContentOffset", "x", "y"))
        node.add(TypeTreeNode("float", "m_FixedWidth", 4))
        node.add(TypeTreeNode("float", "m_FixedHeight", 4))
        node.add(TypeTreeNode("bool", "m_StretchWidth", 1))
        node.add(TypeTreeNode("bool", "m_StretchHeight", 1, metaFlag = align))
        return node
    }

    companion object {
        /** Base classes whose fields are native and already in the MonoBehaviour header. */
        val STOP_TYPES = setOf(
            "System.Object", "UnityEngine.Object", "UnityEngine.Component", "UnityEngine.Behaviour",
            "UnityEngine.MonoBehaviour", "UnityEngine.ScriptableObject"
        )
    }
}
