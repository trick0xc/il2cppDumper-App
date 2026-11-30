package com.dhg0x.il2cpp.unreal

import java.io.Writer
import java.util.Locale

/**
 * Escreve a reflexao como um SDK em C++: um arquivo por pacote nao, um so,
 * agrupado por pacote, com offsets, tamanhos, bitfields, enums e o endereco
 * (RVA) da funcao nativa de cada UFUNCTION.
 */
class UnrealSdkWriter(private val reflection: UnrealReflection, private val engineVersion: String?) {

    fun write(out: Writer) {
        val types = reflection.types
        out.write("// Unreal Engine ${engineVersion ?: "4.22+"} - SDK estatico gerado pelo il2cppdumper\n")
        out.write("// ${types.count { it.kind == UnrealReflection.Kind.CLASS }} classes, " +
            "${types.count { it.kind == UnrealReflection.Kind.STRUCT }} structs, " +
            "${types.count { it.kind == UnrealReflection.Kind.ENUM }} enums\n")
        out.write("// Os enderecos de funcao sao do thunk exec da UFUNCTION nativa (RVA no libUE4.so).\n\n")

        for ((pkg, members) in types.groupBy { it.packageName }.toSortedMap()) {
            out.write("// ================================================================\n")
            out.write("// Package: $pkg\n")
            out.write("// ================================================================\n\n")
            val ordered = members.sortedBy { it.name }
            for (type in ordered.filter { it.kind == UnrealReflection.Kind.ENUM }) writeEnum(out, type)
            for (type in ordered.filter { it.kind == UnrealReflection.Kind.STRUCT }) writeStruct(out, type)
            for (type in ordered.filter { it.kind == UnrealReflection.Kind.CLASS }) writeClass(out, type)
        }
    }

    private fun writeEnum(out: Writer, type: UnrealReflection.Type) {
        out.write("// Enum ${type.name}\n")
        val name = type.name.substringAfterLast("::")
        out.write("enum class $name : uint8\n{\n")
        for ((enumerator, value) in type.enumerators) {
            out.write("\t${enumerator.substringAfterLast("::")} = $value,\n")
        }
        out.write("};\n\n")
    }

    private fun writeStruct(out: Writer, type: UnrealReflection.Type) {
        out.write("// ScriptStruct ${type.name}  (0x${hex(type.size.toLong())} bytes)\n")
        out.write("struct ${type.name}")
        type.superName?.let { out.write(" : public $it") }
        out.write("\n{\n")
        writeProperties(out, type.properties)
        out.write("};\n\n")
    }

    private fun writeClass(out: Writer, type: UnrealReflection.Type) {
        out.write("// Class ${type.name}  (0x${hex(type.size.toLong())} bytes)\n")
        out.write("class ${type.name}")
        type.superName?.let { out.write(" : public $it") }
        out.write("\n{\npublic:\n")
        writeProperties(out, type.properties)
        if (type.functions.isNotEmpty()) {
            if (type.properties.isNotEmpty()) out.write("\n")
            out.write("\t// Functions\n")
            for (function in type.functions) {
                val parameters = function.parameters.joinToString(", ") { parameter(it) }
                val flags = functionFlags(function.flags)
                out.write("\n\t// ")
                if (function.nativeAddress != 0L) out.write("RVA: 0x${hex(function.nativeAddress)}  ")
                out.write("Flags: $flags\n")
                out.write("\t${function.returnType ?: "void"} ${function.name}($parameters);\n")
            }
        }
        out.write("};\n\n")
    }

    private fun writeProperties(out: Writer, properties: List<UnrealReflection.Property>) {
        for (property in properties) {
            val dim = if (property.arrayDim > 1) "[${property.arrayDim}]" else ""
            if (property.bitMask != 0) {
                out.write("\tbool ${property.name} : 1; // 0x${hex(property.offset.toLong())} (mascara 0x${hex(property.bitMask.toLong())})\n")
            } else {
                val size = if (property.size > 0) " (0x${hex((property.size * maxOf(1, property.arrayDim)).toLong())})" else ""
                out.write("\t${property.typeName} ${property.name}$dim; // 0x${hex(property.offset.toLong())}$size\n")
            }
        }
    }

    private fun parameter(p: UnrealReflection.Property): String {
        val out = (p.flags and UnrealReflection.CPF_OUT_PARM) != 0L
        val ref = (p.flags and UnrealReflection.CPF_REFERENCE_PARM) != 0L
        val const = (p.flags and UnrealReflection.CPF_CONST_PARM) != 0L
        val prefix = if (const) "const " else ""
        val suffix = if (out || ref) "&" else ""
        return "$prefix${p.typeName}$suffix ${p.name}"
    }

    private fun functionFlags(flags: Int): String {
        val names = ArrayList<String>()
        if (flags and 0x400 != 0) names += "Native"
        if (flags and 0x2000 != 0) names += "Static"
        if (flags and 0x4000000 != 0) names += "BlueprintCallable"
        if (flags and 0x8000000 != 0) names += "BlueprintEvent"
        if (flags and 0x10000000 != 0) names += "BlueprintPure"
        if (flags and 0x40 != 0) names += "Net"
        if (flags and 0x200000 != 0) names += "NetServer"
        if (flags and 0x1000000 != 0) names += "NetClient"
        if (flags and 0x4000 != 0) names += "NetMulticast"
        if (flags and 0x100000 != 0) names += "Delegate"
        if (flags and 0x40000000 != 0) names += "Const"
        return if (names.isEmpty()) "0x${hex(flags.toLong() and 0xFFFFFFFFL)}" else names.joinToString("|")
    }

    private fun hex(value: Long): String = java.lang.Long.toHexString(value).uppercase(Locale.ROOT)
}
