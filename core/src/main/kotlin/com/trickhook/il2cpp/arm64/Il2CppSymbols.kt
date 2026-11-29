package com.trickhook.il2cpp.arm64

import com.trickhook.il2cpp.il2cpp.Il2CppExecutor
import com.trickhook.il2cpp.il2cpp.Il2CppType
import com.trickhook.il2cpp.il2cpp.Il2CppTypeEnum
import com.trickhook.il2cpp.metadata.Il2CppMetadataUsage

/**
 * Builds the [FunctionTable] and [SlotTable] of an IL2CPP image from an
 * [Il2CppExecutor].
 *
 * Both follow `ScriptWriter` exactly, so an address and a name here are the same
 * address and name `script.json` gives IDA: methods are enumerated image by
 * image, type by type, through `Il2CppBinary.getMethodPointer` and named
 * `Namespace.Type$$Method`; generic instances come from the method spec tables;
 * metadata usage slots are found by the same data segment scan (v27+) or replayed
 * from the metadata (v17-v24). ScriptWriter's helpers are private, so the
 * enumeration is restated here against the same public APIs rather than shared.
 */
object Il2CppSymbols {

    const val KIND_METHOD = 1
    const val KIND_GENERIC_METHOD = 2
    const val KIND_INVOKER = 3
    const val KIND_REVERSE_PINVOKE = 4
    const val KIND_UNRESOLVED_VIRTUAL_CALL = 5
    const val KIND_ATTRIBUTE_GENERATOR = 6
    const val KIND_ELF_SYMBOL = 7

    private const val METHOD_JOIN = "\$\$"
    private const val METHOD_PREFIX = "Method\$"
    private const val FIELD_PREFIX = "Field\$"
    private const val UNRESOLVED = "Il2CppUnresolved"
    private const val UINT_MAX = 0xFFFFFFFFL
    private val WRITABLE_FLAGS = setOf(2, 4, 6)
    private const val STT_FUNC = 2

    fun functions(executor: Il2CppExecutor, code: CodeImage): FunctionTable {
        val metadata = executor.metadata
        val binary = executor.binary
        val builder = FunctionTable.Builder(metadata.methodDefs.size + binary.genericMethodTable.size)
        fun add(pointer: Long, kind: Int, index: Int) {
            if (pointer > 0L && code.isCode(pointer)) builder.add(pointer, kind, index)
        }

        for (imageDef in metadata.imageDefs) {
            val imageName = metadata.getString(imageDef.nameIndex)
            for (typeIndex in imageDef.typeStart until imageDef.typeStart + imageDef.typeCount) {
                if (typeIndex !in metadata.typeDefs.indices) continue
                val typeDef = metadata.typeDefs[typeIndex]
                for (methodIndex in typeDef.methodStart until typeDef.methodStart + typeDef.methodCount) {
                    if (methodIndex !in metadata.methodDefs.indices) continue
                    add(binary.getMethodPointer(imageName, metadata.methodDefs[methodIndex], methodIndex), KIND_METHOD, methodIndex)
                }
            }
        }
        for (entry in binary.genericMethodTable) {
            val specIndex = entry.genericMethodIndex
            val spec = binary.methodSpecs.getOrNull(specIndex) ?: continue
            if (!binary.isUsableMethodSpec(spec)) continue
            add(binary.methodSpecGenericMethodPointers[spec] ?: 0L, KIND_GENERIC_METHOD, specIndex)
        }
        binary.invokerPointers.forEachIndexed { index, pointer -> add(pointer, KIND_INVOKER, index) }
        binary.reversePInvokeWrappers.forEachIndexed { index, pointer -> add(pointer, KIND_REVERSE_PINVOKE, index) }
        binary.unresolvedVirtualCallPointers.forEachIndexed { index, pointer ->
            add(pointer, KIND_UNRESOLVED_VIRTUAL_CALL, index)
        }
        binary.customAttributeGenerators.forEachIndexed { index, pointer ->
            add(pointer, KIND_ATTRIBUTE_GENERATOR, index)
        }
        val elf = binary.elf
        val bias = if (elf.isDumped) elf.imageBase else 0L
        elf.symbols.forEachIndexed { index, symbol ->
            if (symbol.info and 0xF == STT_FUNC && symbol.shndx != 0 && symbol.value != 0L && symbol.name.isNotEmpty()) {
                add(symbol.value + bias, KIND_ELF_SYMBOL, index)
            }
        }

        val typeNames = arrayOfNulls<String>(metadata.typeDefs.size)
        fun typeName(typeIndex: Int): String =
            typeNames[typeIndex] ?: executor.getTypeDefName(metadata.typeDefs[typeIndex], true, true)
                .also { typeNames[typeIndex] = it }

        return builder.build { kind, index ->
            when (kind) {
                KIND_METHOD -> {
                    val methodDef = metadata.methodDefs[index]
                    typeName(methodDef.declaringType) + METHOD_JOIN + metadata.getString(methodDef.nameIndex)
                }
                KIND_GENERIC_METHOD -> {
                    val (typeName, methodName) = executor.getMethodSpecName(binary.methodSpecs[index], true)
                    typeName + METHOD_JOIN + methodName
                }
                KIND_INVOKER -> "Invoker#$index"
                KIND_REVERSE_PINVOKE -> "ReversePInvokeWrapper#$index"
                KIND_UNRESOLVED_VIRTUAL_CALL -> "UnresolvedVirtualCall#$index"
                KIND_ATTRIBUTE_GENERATOR -> "CustomAttributesCacheGenerator#$index"
                KIND_ELF_SYMBOL -> elf.symbols[index].name
                else -> "?"
            }
        }
    }

    fun slots(executor: Il2CppExecutor): SlotTable {
        val metadata = executor.metadata
        val binary = executor.binary
        val elf = binary.elf
        val version = binary.version
        val builder = SlotTable.Builder(4096)

        fun accept(usage: Int, index: Int, address: Long) {
            val inRange = when (usage) {
                SlotTable.USAGE_TYPE_INFO, SlotTable.USAGE_IL2CPP_TYPE -> index < binary.types.size
                SlotTable.USAGE_METHOD_DEF -> index < metadata.methodDefs.size
                SlotTable.USAGE_FIELD_INFO -> index < metadata.fieldRefs.size
                SlotTable.USAGE_STRING_LITERAL -> index < metadata.stringLiterals.size
                SlotTable.USAGE_METHOD_REF -> index < binary.methodSpecs.size
                else -> false
            }
            if (inRange && index >= 0) builder.add(address, usage, index)
        }

        if (version >= 27.0) {
            val reader = elf.reader()
            val pointerSize = elf.pointerSize.toLong()
            val length = elf.source.size
            for (segment in elf.segments) {
                if (segment.memSize == 0L || segment.flags !in WRITABLE_FLAGS) continue
                var position = segment.offset
                val end = minOf(segment.offset + segment.fileSize, length) - pointerSize
                while (position < end) {
                    val value = reader.pointerAt(position)
                    if (value in 0L until UINT_MAX) {
                        val usage = metadata.encodedIndexType(value)
                        if (usage in SlotTable.USAGE_TYPE_INFO..SlotTable.USAGE_METHOD_REF) {
                            val decoded = metadata.decodeMethodIndex(value)
                            if (value == ((usage.toLong() shl 29) or (decoded shl 1)) + 1L) {
                                val address = offsetToAddress(executor, position)
                                if (address > 0L) accept(usage, decoded.toInt(), address)
                            }
                        }
                    }
                    position += pointerSize
                }
            }
        } else if (version > 16.0) {
            for (kind in Il2CppMetadataUsage.entries) {
                val usage = kind.ordinal
                if (usage !in SlotTable.USAGE_TYPE_INFO..SlotTable.USAGE_METHOD_REF) continue
                val recorded = metadata.metadataUsages[kind] ?: continue
                for ((slot, index) in recorded) {
                    val position = slot.toInt()
                    if (position in binary.metadataUsages.indices) {
                        accept(usage, index.toInt(), binary.metadataUsages[position])
                    }
                }
            }
        }

        return builder.build(object : SlotTable.SlotDescriber {
            override fun describe(usage: Int, index: Int): String = when (usage) {
                SlotTable.USAGE_TYPE_INFO -> executor.getTypeName(binary.types[index], true, false) + "_TypeInfo"
                SlotTable.USAGE_IL2CPP_TYPE -> executor.getTypeName(binary.types[index], true, false) + "_var"
                SlotTable.USAGE_METHOD_DEF -> {
                    val methodDef = metadata.methodDefs[index]
                    val typeDef = metadata.typeDefs[methodDef.declaringType]
                    METHOD_PREFIX + executor.getTypeDefName(typeDef, true, true) + "." +
                        metadata.getString(methodDef.nameIndex) + "()"
                }
                SlotTable.USAGE_FIELD_INFO -> fieldName(executor, index)
                SlotTable.USAGE_STRING_LITERAL -> SlotTable.quote(metadata.getStringLiteral(index))
                SlotTable.USAGE_METHOD_REF -> {
                    val (typeName, methodName) = executor.getMethodSpecName(binary.methodSpecs[index], true)
                    "$METHOD_PREFIX$typeName.$methodName()"
                }
                else -> "?"
            }

            override fun literal(usage: Int, index: Int): String? =
                if (usage == SlotTable.USAGE_STRING_LITERAL) metadata.getStringLiteral(index) else null
        })
    }

    /** Same segment walk as ScriptWriter's `mapOffsetToAddress` (note the inclusive end). */
    private fun offsetToAddress(executor: Il2CppExecutor, offset: Long): Long {
        for (segment in executor.binary.elf.segments) {
            if (offset >= segment.offset && offset <= segment.offset + segment.fileSize) {
                return offset - segment.offset + segment.vaddr
            }
        }
        return 0L
    }

    /** ScriptWriter's `Field$Type.name`, with the same guards for unreadable types. */
    private fun fieldName(executor: Il2CppExecutor, index: Int): String {
        val metadata = executor.metadata
        val binary = executor.binary
        val fieldRef = metadata.fieldRefs.getOrNull(index)
        val type = fieldRef?.let { binary.types.getOrNull(it.typeIndex) }
        val typeDef = type?.let { declaringTypeIndex(executor, it) }?.let { metadata.typeDefs.getOrNull(it) }
        val fieldDef = if (typeDef != null && typeDef.fieldStart >= 0) {
            metadata.fieldDefs.getOrNull(typeDef.fieldStart + fieldRef.fieldIndex)
        } else {
            null
        }
        return if (type == null || fieldDef == null) {
            FIELD_PREFIX + UNRESOLVED
        } else {
            FIELD_PREFIX + executor.getTypeName(type, true, false) + "." + metadata.getString(fieldDef.nameIndex)
        }
    }

    private fun declaringTypeIndex(executor: Il2CppExecutor, type: Il2CppType): Int? {
        if (type.type != Il2CppTypeEnum.IL2CPP_TYPE_GENERICINST) return type.klassIndex
        val binary = executor.binary
        val genericClass = binary.genericClassAt(type.genericClass) ?: return null
        return if (binary.version >= 27.0) {
            val address = genericClass.type
            (binary.typeByAddress[address] ?: binary.readType(address)).klassIndex
        } else {
            genericClass.typeDefinitionIndex.toInt()
        }
    }
}
