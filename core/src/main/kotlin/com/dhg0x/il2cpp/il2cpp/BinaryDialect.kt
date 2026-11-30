package com.dhg0x.il2cpp.il2cpp

import com.dhg0x.il2cpp.io.BinaryReader

/**
 * Como ler as structs do IL2CPP que ficam no binario. O padrao e o layout do
 * Unity; um jogo que reordena essas structs (Standoff 2) entrega o seu, e o
 * resto do dumper continua vendo tudo no formato padrao.
 *
 * Cada leitura comeca com o [BinaryReader] posicionado no inicio da struct.
 */
interface BinaryDialect {
    val name: String

    fun codeRegistration(reader: BinaryReader, version: Double): Il2CppCodeRegistration =
        readCodeRegistration(reader, version)

    fun metadataRegistration(reader: BinaryReader, version: Double): Il2CppMetadataRegistration =
        readMetadataRegistration(reader, version)

    fun type(reader: BinaryReader, version: Double): Il2CppType = readIl2CppType(reader, version)

    fun genericClass(reader: BinaryReader, version: Double): Il2CppGenericClass = readGenericClass(reader, version)

    fun genericInst(reader: BinaryReader): Il2CppGenericInst = readGenericInst(reader)

    fun arrayType(reader: BinaryReader, pointerSize: Int): Il2CppArrayType = readArrayType(reader, pointerSize)

    fun genericMethodFunctionsStride(version: Double): Int = sizeOfGenericMethodFunctionsDefinitions(version)

    fun genericMethodFunctions(reader: BinaryReader, version: Double): Il2CppGenericMethodFunctionsDefinitions =
        readGenericMethodFunctionsDefinitions(reader, version)

    fun methodSpec(reader: BinaryReader): Il2CppMethodSpec = readMethodSpec(reader)

    fun codeGenModule(reader: BinaryReader, version: Double): Il2CppCodeGenModule = readCodeGenModule(reader, version)

    fun typeDefinitionSizes(reader: BinaryReader): Il2CppTypeDefinitionSizes = readTypeDefinitionSizes(reader)

    /** O layout do Unity, sem mudancas. */
    object Standard : BinaryDialect {
        override val name: String = "padrao"
    }
}
