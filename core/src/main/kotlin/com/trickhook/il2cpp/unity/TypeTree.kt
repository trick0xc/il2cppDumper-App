package com.trickhook.il2cpp.unity

/**
 * One node of a Unity type tree, kept as a real tree (children nested) rather
 * than the flat level-tagged list the file stores.
 */
class TypeTreeNode(
    val type: String,
    val name: String,
    val byteSize: Int = -1,
    val typeFlags: Int = 0,
    val metaFlag: Int = 0,
    val version: Int = 1,
    val index: Int = -1,
    val children: MutableList<TypeTreeNode> = ArrayList()
) {
    val isAligned: Boolean get() = metaFlag and ALIGN_FLAG != 0
    val isArrayFlag: Boolean get() = typeFlags and 1 != 0

    fun child(name: String): TypeTreeNode? = children.firstOrNull { it.name == name }

    fun add(node: TypeTreeNode): TypeTreeNode {
        children += node
        return this
    }

    /** Flat list in pre-order with levels, the form Unity writes. */
    fun flatten(level: Int = 0, out: MutableList<Pair<Int, TypeTreeNode>> = ArrayList()): List<Pair<Int, TypeTreeNode>> {
        out += level to this
        for (c in children) c.flatten(level + 1, out)
        return out
    }

    fun dump(indent: String = "", out: StringBuilder = StringBuilder()): String {
        out.append(indent).append(type).append(' ').append(name)
        if (isAligned) out.append(" (align)")
        out.append('\n')
        for (c in children) c.dump("$indent  ", out)
        return out.toString()
    }

    override fun toString(): String = "$type $name"

    companion object {
        const val ALIGN_FLAG = 0x4000

        /** Rebuilds the tree from (level, node) pairs in pre-order. */
        fun fromFlat(flat: List<Pair<Int, TypeTreeNode>>): TypeTreeNode? {
            if (flat.isEmpty()) return null
            val stack = ArrayList<Pair<Int, TypeTreeNode>>()
            val root = flat[0].second
            stack += flat[0]
            for (i in 1 until flat.size) {
                val (level, node) = flat[i]
                while (stack.isNotEmpty() && stack.last().first >= level) stack.removeAt(stack.size - 1)
                if (stack.isEmpty()) break // a second root: malformed, keep the first
                stack.last().second.children += node
                stack += flat[i]
            }
            return root
        }
    }
}

/** Unity's shared string table for type tree blobs (offsets with the high bit set). */
object CommonStrings {
    private const val TABLE =
        "AABB\u0000AnimationClip\u0000AnimationCurve\u0000AnimationState\u0000Array\u0000Base\u0000BitField\u0000" +
            "bitset\u0000bool\u0000char\u0000ColorRGBA\u0000Component\u0000data\u0000deque\u0000double\u0000" +
            "dynamic_array\u0000FastPropertyName\u0000first\u0000float\u0000Font\u0000GameObject\u0000" +
            "Generic Mono\u0000GradientNEW\u0000GUID\u0000GUIStyle\u0000int\u0000list\u0000long long\u0000map\u0000" +
            "Matrix4x4f\u0000MdFour\u0000MonoBehaviour\u0000MonoScript\u0000m_ByteSize\u0000m_Curve\u0000" +
            "m_EditorClassIdentifier\u0000m_EditorHideFlags\u0000m_Enabled\u0000m_ExtensionPtr\u0000m_GameObject\u0000" +
            "m_Index\u0000m_IsArray\u0000m_IsStatic\u0000m_MetaFlag\u0000m_Name\u0000m_ObjectHideFlags\u0000" +
            "m_PrefabInternal\u0000m_PrefabParentObject\u0000m_Script\u0000m_StaticEditorFlags\u0000m_Type\u0000" +
            "m_Version\u0000Object\u0000pair\u0000PPtr<Component>\u0000PPtr<GameObject>\u0000PPtr<Material>\u0000" +
            "PPtr<MonoBehaviour>\u0000PPtr<MonoScript>\u0000PPtr<Object>\u0000PPtr<Prefab>\u0000PPtr<Sprite>\u0000" +
            "PPtr<TextAsset>\u0000PPtr<Texture>\u0000PPtr<Texture2D>\u0000PPtr<Transform>\u0000Prefab\u0000" +
            "Quaternionf\u0000Rectf\u0000RectInt\u0000RectOffset\u0000second\u0000set\u0000short\u0000size\u0000" +
            "SInt16\u0000SInt32\u0000SInt64\u0000SInt8\u0000staticvector\u0000string\u0000TextAsset\u0000TextMesh\u0000" +
            "Texture\u0000Texture2D\u0000Transform\u0000TypelessData\u0000UInt16\u0000UInt32\u0000UInt64\u0000UInt8\u0000" +
            "unsigned int\u0000unsigned long long\u0000unsigned short\u0000vector\u0000Vector2f\u0000Vector3f\u0000" +
            "Vector4f\u0000m_ScriptingClassIdentifier\u0000Gradient\u0000Type*\u0000int2_storage\u0000" +
            "int3_storage\u0000BoundsInt\u0000m_CorrespondingSourceObject\u0000m_PrefabInstance\u0000" +
            "m_PrefabAsset\u0000FileSize\u0000Hash128\u0000"

    private val byOffset: Map<Int, String> = HashMap<Int, String>().also { map ->
        var start = 0
        while (start < TABLE.length) {
            val end = TABLE.indexOf('\u0000', start)
            map[start] = TABLE.substring(start, end)
            start = end + 1
        }
    }

    private val byString: Map<String, Int> by lazy { byOffset.entries.associate { it.value to it.key } }

    fun get(offset: Int): String? = byOffset[offset]

    fun offsetOf(text: String): Int? = byString[text]
}
