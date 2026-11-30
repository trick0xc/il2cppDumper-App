package com.dhg0x.il2cpp.scripts

import com.dhg0x.il2cpp.unreal.UnrealReflection
import java.io.File
import java.io.Writer

/**
 * Scripts que aplicam o resultado do dump em outras ferramentas: IDA, Ghidra e
 * um ajudante de Frida. Todos leem o script.json (o formato do Il2CppDumper);
 * para Unreal, [writeUnrealScriptJson] gera um script.json com as UFUNCTIONs.
 */
object AnalysisScripts {

    val NAMES = listOf("ida_script.py", "ghidra_script.py", "frida_hooks.js")

    /** Grava os scripts em [dir], com o nome da lib onde aparece %LIBRARY%. */
    fun writeTo(dir: File, libraryName: String): List<File> = NAMES.map { name ->
        val text = AnalysisScripts::class.java.getResourceAsStream("/scripts/$name")?.use { it.readBytes().toString(Charsets.UTF_8) }
            ?: throw IllegalStateException("script $name ausente no app")
        File(dir, name).apply { writeText(text.replace("%LIBRARY%", libraryName)) }
    }

    /**
     * script.json com as funcoes nativas do SDK Unreal (Classe$$Funcao -> RVA do
     * thunk exec), para os mesmos scripts de IDA/Ghidra/Frida.
     */
    fun writeUnrealScriptJson(reflection: UnrealReflection, out: Writer) {
        out.write("{\n  \"ScriptMethod\": [")
        var first = true
        for (type in reflection.types) {
            for (function in type.functions) {
                if (function.nativeAddress == 0L) continue
                val signature = "${function.returnType ?: "void"} ${type.name}::${function.name}(" +
                    function.parameters.joinToString(", ") { "${it.typeName} ${it.name}" } + ")"
                out.write(if (first) "\n" else ",\n")
                first = false
                out.write("    {\"Address\": ${function.nativeAddress}, \"Name\": \"${escape(type.name + "$$" + function.name)}\", " +
                    "\"Signature\": \"${escape(signature)}\"}")
            }
        }
        out.write("\n  ]\n}\n")
    }

    private fun escape(text: String): String = buildString {
        for (c in text) {
            when (c) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                else -> if (c < ' ') append(String.format("\\u%04x", c.code)) else append(c)
            }
        }
    }
}
