package com.trickhook.il2cpp.unity

import com.trickhook.il2cpp.il2cpp.Il2CppExecutor
import com.trickhook.il2cpp.il2cpp.Il2CppType
import com.trickhook.il2cpp.il2cpp.Il2CppTypeEnum
import com.trickhook.il2cpp.metadata.Il2CppImageDefinition
import com.trickhook.il2cpp.metadata.Il2CppTypeDefinition
import java.util.IdentityHashMap

/**
 * [MonoBehaviourTypeResolver] over the project's IL2CPP [Il2CppExecutor]:
 * MonoScript (assembly, namespace, class) → type definition → [ManagedType].
 * Uses only the public Metadata / Il2CppBinary / Il2CppExecutor API.
 */
class Il2CppScriptResolver(private val executor: Il2CppExecutor) : MonoBehaviourTypeResolver {

    private val metadata = executor.metadata
    private val binary = executor.binary
    private val version = binary.version

    private val indexOf = IdentityHashMap<Il2CppTypeDefinition, Int>().also { map ->
        metadata.typeDefs.forEachIndexed { i, t -> map[t] = i }
    }

    /** "Assembly-CSharp" (no .dll) → (namespace + "." + name) → type index. */
    private val byImage: Map<String, Map<String, Int>> by lazy {
        val out = HashMap<String, HashMap<String, Int>>()
        for (image in metadata.imageDefs) {
            val imageName = normalizeAssembly(metadata.getString(image.nameIndex))
            val types = out.getOrPut(imageName) { HashMap() }
            for (i in image.typeStart until image.typeStart + image.typeCount) {
                val t = metadata.typeDefs.getOrNull(i) ?: continue
                if (t.declaringTypeIndex != -1) continue
                types.putIfAbsent(key(metadata.getString(t.namespaceIndex), metadata.getString(t.nameIndex)), i)
            }
        }
        out
    }

    private val cache = HashMap<Int, ManagedType>()

    override fun resolve(assemblyName: String, namespace: String, className: String): ManagedType? {
        val k = key(namespace, className)
        val index = byImage[normalizeAssembly(assemblyName)]?.get(k)
            ?: byImage.values.firstNotNullOfOrNull { it[k] }
            ?: return null
        return typeAt(index)
    }

    private fun key(namespace: String, name: String) = if (namespace.isEmpty()) name else "$namespace.$name"

    private fun normalizeAssembly(name: String): String = name.removeSuffix(".dll").removeSuffix(".DLL")

    private fun typeAt(index: Int): ManagedType = cache.getOrPut(index) { Il2CppManagedType(index) }

    private fun imageOf(index: Int): Il2CppImageDefinition? =
        metadata.imageDefs.firstOrNull { index >= it.typeStart && index < it.typeStart + it.typeCount }

    private fun pointedType(address: Long): Il2CppType = binary.typeByAddress[address] ?: binary.readType(address)

    private fun defOf(type: Il2CppType): Int? = runCatching {
        indexOf[executor.getTypeDefinitionFromIl2CppType(type)]
    }.getOrNull()

    /** Converts an IL2CPP type reference to the generator's [FieldType]. */
    fun fieldType(type: Il2CppType, depth: Int = 0): FieldType {
        if (depth > 16) return FieldType.Other("profundo demais")
        return when (type.type) {
            Il2CppTypeEnum.IL2CPP_TYPE_BOOLEAN -> FieldType.Primitive(PrimitiveKind.BOOL)
            Il2CppTypeEnum.IL2CPP_TYPE_CHAR -> FieldType.Primitive(PrimitiveKind.CHAR)
            Il2CppTypeEnum.IL2CPP_TYPE_I1 -> FieldType.Primitive(PrimitiveKind.SBYTE)
            Il2CppTypeEnum.IL2CPP_TYPE_U1 -> FieldType.Primitive(PrimitiveKind.BYTE)
            Il2CppTypeEnum.IL2CPP_TYPE_I2 -> FieldType.Primitive(PrimitiveKind.INT16)
            Il2CppTypeEnum.IL2CPP_TYPE_U2 -> FieldType.Primitive(PrimitiveKind.UINT16)
            Il2CppTypeEnum.IL2CPP_TYPE_I4 -> FieldType.Primitive(PrimitiveKind.INT32)
            Il2CppTypeEnum.IL2CPP_TYPE_U4 -> FieldType.Primitive(PrimitiveKind.UINT32)
            Il2CppTypeEnum.IL2CPP_TYPE_I8 -> FieldType.Primitive(PrimitiveKind.INT64)
            Il2CppTypeEnum.IL2CPP_TYPE_U8 -> FieldType.Primitive(PrimitiveKind.UINT64)
            Il2CppTypeEnum.IL2CPP_TYPE_R4 -> FieldType.Primitive(PrimitiveKind.SINGLE)
            Il2CppTypeEnum.IL2CPP_TYPE_R8 -> FieldType.Primitive(PrimitiveKind.DOUBLE)
            Il2CppTypeEnum.IL2CPP_TYPE_STRING -> FieldType.Str
            Il2CppTypeEnum.IL2CPP_TYPE_CLASS, Il2CppTypeEnum.IL2CPP_TYPE_VALUETYPE ->
                defOf(type)?.let { FieldType.Named(typeAt(it)) } ?: FieldType.Other("tipo nao resolvido")
            Il2CppTypeEnum.IL2CPP_TYPE_SZARRAY ->
                FieldType.ArrayOf(fieldType(pointedType(type.elementType), depth + 1))
            Il2CppTypeEnum.IL2CPP_TYPE_ARRAY -> {
                val array = binary.arrayTypeAt(type.arrayType)
                if (array == null) FieldType.Other("array") else FieldType.ArrayOf(fieldType(pointedType(array.etype), depth + 1), array.rank)
            }
            Il2CppTypeEnum.IL2CPP_TYPE_GENERICINST -> genericInstance(type, depth)
            Il2CppTypeEnum.IL2CPP_TYPE_VAR -> runCatching {
                FieldType.GenericParam(executor.getGenericParameterFromIl2CppType(type).num)
            }.getOrElse { FieldType.Other("VAR") }
            else -> FieldType.Other(type.type?.name ?: "0x" + type.typeCode.toString(16))
        }
    }

    private fun genericInstance(type: Il2CppType, depth: Int): FieldType {
        val generic = binary.genericClassAt(type.genericClass) ?: return FieldType.Other("generic")
        val defIndex = if (version >= 27.0) defOf(pointedType(generic.type))
        else generic.typeDefinitionIndex.toInt().takeIf { it >= 0 && it < metadata.typeDefs.size }
        defIndex ?: return FieldType.Other("generic")
        val inst = binary.genericInstAt(generic.context.classInst) ?: return FieldType.Other("generic")
        val args = runCatching { executor.getGenericInstTypes(inst) }.getOrNull() ?: return FieldType.Other("generic")
        return FieldType.Named(typeAt(defIndex), args.map { fieldType(it, depth + 1) })
    }

    private fun attributeNames(image: Il2CppImageDefinition?, customAttributeIndex: Int, token: Int): List<String> {
        if (image == null || version < 21.0) return emptyList()
        return runCatching {
            val index = executor.getCustomAttributeIndex(image, customAttributeIndex, token.toLong())
            if (index < 0) return emptyList()
            if (version < 29.0) {
                val range = metadata.attributeTypeRanges[index]
                (0 until range.count).mapNotNull { i ->
                    val t = binary.types[metadata.attributeTypes[range.start + i]]
                    defOf(t)?.let { metadata.getString(metadata.typeDefs[it].nameIndex) }
                }
            } else {
                // Only the constructors are needed: count, then one method index per attribute.
                val start = metadata.header.attributeDataOffset + metadata.attributeDataRanges[index].startOffset
                val end = metadata.header.attributeDataOffset + metadata.attributeDataRanges[index + 1].startOffset
                val raw = metadata.raw
                var p = start
                fun u8(): Int = raw.uint8At(p++)
                val first = u8()
                val count = when {
                    first and 0x80 == 0 -> first
                    first and 0xC0 == 0x80 -> ((first and 0x7F) shl 8) or u8()
                    first and 0xE0 == 0xC0 -> ((first and 0x3F) shl 24) or (u8() shl 16) or (u8() shl 8) or u8()
                    else -> 0
                }
                (0 until count).mapNotNull { i ->
                    val at = p + 4L * i
                    if (at + 4 > end) return@mapNotNull null
                    val ctor = raw.int32At(at)
                    val method = metadata.methodDefs.getOrNull(ctor) ?: return@mapNotNull null
                    metadata.typeDefs.getOrNull(method.declaringType)?.let { metadata.getString(it.nameIndex) }
                }
            }
        }.getOrDefault(emptyList())
    }

    private inner class Il2CppManagedType(val index: Int) : ManagedType {
        private val def = metadata.typeDefs[index]
        override val namespace: String = metadata.getString(def.namespaceIndex)
        override val name: String = metadata.getString(def.nameIndex)
        override val isValueType: Boolean get() = def.isValueType
        override val isEnum: Boolean get() = def.isEnum
        override val isAbstract: Boolean get() = def.flags and TYPE_ABSTRACT != 0
        override val isInterface: Boolean get() = def.flags and TYPE_INTERFACE != 0
        override val isSerializable: Boolean get() = def.flags and TYPE_SERIALIZABLE != 0
        override val genericParameterCount: Int by lazy {
            if (def.genericContainerIndex < 0) 0
            else metadata.genericContainers.getOrNull(def.genericContainerIndex)?.typeArgc ?: 0
        }
        override val baseType: FieldType? by lazy {
            if (def.parentIndex < 0) null else binary.types.getOrNull(def.parentIndex)?.let { fieldType(it) }
        }
        override val enumUnderlying: FieldType? by lazy {
            if (!def.isEnum) null else binary.types.getOrNull(def.elementTypeIndex)?.let { fieldType(it) }
        }
        override val fields: List<ManagedField> by lazy {
            val image = imageOf(index)
            (0 until def.fieldCount).mapNotNull { i ->
                val field = metadata.fieldDefs.getOrNull(def.fieldStart + i) ?: return@mapNotNull null
                val type = binary.types.getOrNull(field.typeIndex) ?: return@mapNotNull null
                val attrs = type.attrs
                val attributeNames = attributeNames(image, field.customAttributeIndex, field.token)
                ManagedField(
                    name = metadata.getString(field.nameIndex),
                    type = runCatching { fieldType(type) }.getOrElse { FieldType.Other("erro") },
                    isStatic = attrs and FIELD_STATIC != 0,
                    isPublic = attrs and FIELD_ACCESS_MASK == FIELD_PUBLIC,
                    isInitOnly = attrs and FIELD_INIT_ONLY != 0,
                    isLiteral = attrs and FIELD_LITERAL != 0,
                    isNotSerialized = attrs and FIELD_NOT_SERIALIZED != 0,
                    hasSerializeField = "SerializeField" in attributeNames,
                    hasSerializeReference = "SerializeReference" in attributeNames
                )
            }
        }
    }

    private companion object {
        const val FIELD_ACCESS_MASK = 0x0007
        const val FIELD_PUBLIC = 0x0006
        const val FIELD_STATIC = 0x0010
        const val FIELD_INIT_ONLY = 0x0020
        const val FIELD_LITERAL = 0x0040
        const val FIELD_NOT_SERIALIZED = 0x0080
        const val TYPE_INTERFACE = 0x0020
        const val TYPE_ABSTRACT = 0x0080
        const val TYPE_SERIALIZABLE = 0x2000
    }
}
