package com.dhg0x.il2cpp.standoff

import com.dhg0x.il2cpp.elf.ElfImage
import com.dhg0x.il2cpp.il2cpp.BinaryDialect
import com.dhg0x.il2cpp.il2cpp.Il2CppArrayType
import com.dhg0x.il2cpp.il2cpp.Il2CppCodeGenModule
import com.dhg0x.il2cpp.il2cpp.Il2CppCodeRegistration
import com.dhg0x.il2cpp.il2cpp.Il2CppGenericClass
import com.dhg0x.il2cpp.il2cpp.Il2CppGenericContext
import com.dhg0x.il2cpp.il2cpp.Il2CppGenericInst
import com.dhg0x.il2cpp.il2cpp.Il2CppGenericMethodFunctionsDefinitions
import com.dhg0x.il2cpp.il2cpp.Il2CppGenericMethodIndices
import com.dhg0x.il2cpp.il2cpp.Il2CppMetadataRegistration
import com.dhg0x.il2cpp.il2cpp.Il2CppType
import com.dhg0x.il2cpp.il2cpp.Il2CppTypeDefinitionSizes
import com.dhg0x.il2cpp.io.BinaryReader
import com.dhg0x.il2cpp.metadata.Metadata

/**
 * As structs do IL2CPP no libunity.so do Standoff 2, que tambem foram
 * reordenadas. Tudo sai no formato padrao para o resto do dumper.
 *
 *  - Il2CppCodeRegistration (0x70) e Il2CppMetadataRegistration (0x70, logo
 *    depois) com os campos trocados e as contagens em int32 aos pares;
 *  - Il2CppType: pinned no bit 0, tipo nos bits 1-8, byref no 9, attrs nos
 *    10-25, valuetype no 26, num_mods nos 27-31;
 *  - Il2CppGenericInst {argv, argc}; Il2CppGenericClass {cached, classInst,
 *    methodInst, type}; Il2CppTypeDefinitionSizes {native, threadStatic,
 *    instance, static}; Il2CppArrayType com rank em +32;
 *  - Il2CppCodeGenModule de 0x80 com nome em +0x20 e ponteiros de metodo em +0x60.
 */
object StandoffBinary : BinaryDialect {

    override val name: String = "Standoff 2"

    const val CODE_REGISTRATION_SIZE = 0x70L
    private const val MODULE_NAME_OFFSET = 0x20L
    private const val CODEGEN_MODULES_OFFSET = 0x20L

    override fun codeRegistration(reader: BinaryReader, version: Double): Il2CppCodeRegistration {
        val base = reader.position
        fun q(at: Int) = reader.int64At(base + at)
        fun lo(at: Int) = reader.int32At(base + at).toLong() and 0xFFFFFFFFL
        fun hi(at: Int) = reader.int32At(base + at + 4).toLong() and 0xFFFFFFFFL
        return Il2CppCodeRegistration(
            reversePInvokeWrapperCount = lo(0x58),
            reversePInvokeWrappers = q(0x00),
            genericMethodPointersCount = lo(0x18),
            genericMethodPointers = q(0x10),
            genericAdjustorThunks = q(0x50),
            invokerPointersCount = hi(0x58),
            invokerPointers = q(0x08),
            unresolvedVirtualCallCount = hi(0x60),
            unresolvedVirtualCallPointers = q(0x48),
            unresolvedInstanceCallPointers = q(0x28),
            unresolvedStaticCallPointers = q(0x38),
            interopDataCount = lo(0x60),
            interopData = q(0x30),
            windowsRuntimeFactoryCount = lo(0x68),
            windowsRuntimeFactoryTable = q(0x40),
            codeGenModulesCount = hi(0x68),
            codeGenModules = q(0x20)
        )
    }

    override fun metadataRegistration(reader: BinaryReader, version: Double): Il2CppMetadataRegistration {
        val base = reader.position
        fun q(at: Int) = reader.int64At(base + at)
        fun d(at: Int) = reader.int32At(base + at).toLong() and 0xFFFFFFFFL
        return Il2CppMetadataRegistration(
            genericClassesCount = d(0x20),
            genericClasses = q(0x58),
            genericInstsCount = d(0x24),
            genericInsts = q(0x18),
            genericMethodTableCount = d(0x68),
            genericMethodTable = q(0x60),
            typesCount = d(0x14),
            types = q(0x08),
            methodSpecsCount = d(0x10),
            methodSpecs = q(0x50),
            fieldOffsetsCount = d(0x00),
            fieldOffsets = q(0x30),
            typeDefinitionsSizesCount = d(0x40),
            typeDefinitionsSizes = q(0x28),
            metadataUsagesCount = q(0x38),
            metadataUsages = q(0x48)
        )
    }

    override fun type(reader: BinaryReader, version: Double): Il2CppType {
        val base = reader.position
        val raw = reader.int32At(base)
        val data = reader.int64At(base + 8)
        val pinned = raw and 1
        val type = (raw ushr 1) and 0xFF
        val byref = (raw ushr 9) and 1
        val attrs = (raw ushr 10) and 0xFFFF
        val valueType = (raw ushr 26) and 1
        val numMods = (raw ushr 27) and 0x1F
        // Layout padrao (v27.2+): attrs:16 type:8 num_mods:5 byref:1 pinned:1 valuetype:1.
        val bits = attrs or (type shl 16) or (numMods shl 24) or (byref shl 29) or (pinned shl 30) or (valueType shl 31)
        return Il2CppType(data, bits, version)
    }

    override fun genericClass(reader: BinaryReader, version: Double): Il2CppGenericClass {
        val base = reader.position
        return Il2CppGenericClass(
            typeDefinitionIndex = 0L,
            type = reader.int64At(base + 0x18),
            context = Il2CppGenericContext(reader.int64At(base + 0x08), reader.int64At(base + 0x10)),
            cachedClass = reader.int64At(base)
        )
    }

    override fun genericInst(reader: BinaryReader): Il2CppGenericInst {
        val base = reader.position
        return Il2CppGenericInst(
            typeArgc = reader.int32At(base + 8).toLong() and 0xFFFFFFFFL,
            typeArgv = reader.int64At(base)
        )
    }

    override fun arrayType(reader: BinaryReader, pointerSize: Int): Il2CppArrayType {
        val base = reader.position
        return Il2CppArrayType(
            etype = reader.int64At(base),
            rank = reader.uint8At(base + 32),
            numSizes = reader.uint8At(base + 33),
            numLoBounds = reader.uint8At(base + 34),
            sizes = reader.int64At(base + 8),
            loBounds = reader.int64At(base + 16)
        )
    }

    override fun genericMethodFunctionsStride(version: Double): Int = 16

    override fun genericMethodFunctions(reader: BinaryReader, version: Double): Il2CppGenericMethodFunctionsDefinitions {
        val genericMethodIndex = reader.readInt32()
        val invokerIndex = reader.readInt32()
        val methodIndex = reader.readInt32()
        val adjustorThunk = reader.readInt32()
        return Il2CppGenericMethodFunctionsDefinitions(
            genericMethodIndex,
            Il2CppGenericMethodIndices(methodIndex, invokerIndex, adjustorThunk)
        )
    }

    override fun codeGenModule(reader: BinaryReader, version: Double): Il2CppCodeGenModule {
        val base = reader.position
        fun q(at: Int) = reader.int64At(base + at)
        return Il2CppCodeGenModule(
            moduleName = q(0x20),
            methodPointerCount = reader.int32At(base + 0x14).toLong() and 0xFFFFFFFFL,
            methodPointers = q(0x60),
            adjustorThunkCount = reader.int32At(base + 0x10).toLong() and 0xFFFFFFFFL,
            adjustorThunks = q(0x08),
            invokerIndices = q(0x40),
            // Nao identificados com certeza nesta build; o dump nao depende deles.
            reversePInvokeWrapperCount = 0L,
            reversePInvokeWrapperIndices = 0L,
            rgctxRangesCount = 0L,
            rgctxRanges = 0L,
            rgctxsCount = 0L,
            rgctxs = 0L,
            debuggerMetadata = 0L,
            customAttributeCacheGenerator = 0L,
            moduleInitializer = 0L,
            staticConstructorTypeIndices = 0L,
            metadataRegistration = 0L,
            codeRegistration = 0L
        )
    }

    override fun typeDefinitionSizes(reader: BinaryReader): Il2CppTypeDefinitionSizes {
        val nativeSize = reader.readInt32()
        val threadStatic = reader.readUInt32()
        val instance = reader.readUInt32()
        val static = reader.readUInt32()
        return Il2CppTypeDefinitionSizes(instance, nativeSize, static, threadStatic)
    }

    /**
     * Acha a Il2CppCodeRegistration seguindo o nome do primeiro modulo: a string
     * "X.dll" no .rodata, o modulo que aponta para ela, o array de modulos que
     * aponta para o modulo, e a registration que aponta para o array. A
     * Il2CppMetadataRegistration vem logo depois e e conferida pelas contagens.
     *
     * Precisa das relocacoes ja aplicadas no [elf].
     */
    fun locateRegistrations(elf: ElfImage, metadata: Metadata, log: (String) -> Unit = {}): Pair<Long, Long> {
        val reader = elf.reader()
        val images = metadata.imageDefs.size
        val imageName = metadata.getString(metadata.imageDefs.first().nameIndex)
        val nameVa = findString(elf, imageName) ?: throw IllegalStateException("nome do modulo '$imageName' nao achado no binario")

        fun isModule(va: Long): Boolean {
            val at = elf.mapVaToOffset(va)
            if (va == 0L || at < 0L || at + 0x80 > reader.size) return false
            val name = elf.mapVaToOffset(reader.int64At(at + MODULE_NAME_OFFSET))
            if (name < 0L || name >= reader.size) return false
            // Nem todo modulo termina em ".dll"; basta um nome imprimivel.
            val text = reader.readStringToNull(name, 256)
            return text.isNotEmpty() && text.all { it in ' '..'~' }
        }

        log("modulo '$imageName': string em 0x${nameVa.toString(16)}")
        for (nameSlot in findPointers(elf, nameVa)) {
            val moduleVa = nameSlot - MODULE_NAME_OFFSET
            if (!isModule(moduleVa)) continue
            log("  modulo em 0x${moduleVa.toString(16)}")
            for (slot in findPointers(elf, moduleVa)) {
                // O modulo esta em algum ponto do array; volta ate o inicio.
                var start = slot
                while (isModule(pointerAt(elf, start - 8))) start -= 8
                var length = 0
                while (length <= images && isModule(pointerAt(elf, start + 8L * length))) length++
                log("  array em 0x${start.toString(16)} com $length modulos (o metadata tem $images)")
                if (length != images) continue
                for (codeSlot in findPointers(elf, start)) {
                    val codeVa = codeSlot - CODEGEN_MODULES_OFFSET
                    val metaVa = codeVa + CODE_REGISTRATION_SIZE
                    reader.seek(elf.mapVaToOffset(codeVa))
                    val code = codeRegistration(reader, 31.0)
                    reader.seek(elf.mapVaToOffset(metaVa))
                    val meta = metadataRegistration(reader, 31.0)
                    val types = metadata.typeDefs.size.toLong()
                    log("  registration candidata em 0x${codeVa.toString(16)}: ${code.codeGenModulesCount} modulos, tamanhos ${meta.typeDefinitionsSizesCount}")
                    if (code.codeGenModulesCount == images.toLong() && code.codeGenModules == start &&
                        meta.typeDefinitionsSizesCount == types && meta.fieldOffsetsCount == types
                    ) {
                        return codeVa to metaVa
                    }
                }
            }
        }
        throw IllegalStateException("Il2CppCodeRegistration/Il2CppMetadataRegistration do Standoff nao achadas")
    }

    private fun pointerAt(elf: ElfImage, va: Long): Long {
        val at = elf.mapVaToOffset(va)
        return if (at < 0L || at + 8 > elf.source.size) 0L else elf.source.int64At(at)
    }

    /** Endereco virtual de "[text]\0" num segmento do arquivo, alinhado a 1. */
    private fun findString(elf: ElfImage, text: String): Long? {
        val needle = (text + "\u0000").toByteArray(Charsets.UTF_8)
        val source = elf.source
        val section = elf.sectionNamed(".rodata")
        val start = section?.offset ?: 0L
        val end = section?.let { it.offset + it.size } ?: source.size
        val chunk = ByteArray(1 shl 20)
        var at = start
        while (at < end) {
            val length = minOf(chunk.size.toLong(), end - at).toInt()
            source.copyOut(at, chunk, 0, length)
            var i = 0
            while (i <= length - needle.size) {
                if (chunk[i] == needle[0] && (at + i == 0L || i == 0 || chunk[i - 1] == 0.toByte())) {
                    var match = true
                    for (k in 1 until needle.size) {
                        if (chunk[i + k] != needle[k]) { match = false; break }
                    }
                    if (match) return elf.mapOffsetToVa(at + i)
                }
                i++
            }
            at += (length - needle.size + 1).coerceAtLeast(1)
        }
        return null
    }

    /** Enderecos (alinhados a 8) nos segmentos de dados que guardam [value]. */
    private fun findPointers(elf: ElfImage, value: Long): List<Long> {
        val source = elf.source
        val hits = ArrayList<Long>()
        for (segment in elf.segments) {
            if (segment.type != 1 || (segment.flags and 2) == 0) continue // PT_LOAD gravavel
            var at = (segment.offset + 7) and 7L.inv()
            val end = segment.offset + segment.fileSize - 8
            while (at <= end) {
                if (source.int64At(at) == value) {
                    hits += segment.vaddr + (at - segment.offset)
                    if (hits.size >= 16) return hits
                }
                at += 8
            }
        }
        return hits
    }
}
