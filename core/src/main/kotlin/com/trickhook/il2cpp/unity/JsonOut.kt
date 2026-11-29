package com.trickhook.il2cpp.unity

import java.io.Writer
import java.util.Base64

/** Small streaming JSON writer for the trees [TypeTreeReader] produces. */
class JsonOut(private val out: Writer, private val pretty: Boolean = true) {

    private var depth = 0

    fun value(v: Any?) {
        when (v) {
            null -> out.write("null")
            is String -> string(v)
            is Boolean -> out.write(if (v) "true" else "false")
            is Float -> number(v.toDouble(), v.toString())
            is Double -> number(v, v.toString())
            is Number -> out.write(v.toString())
            is Char -> string(v.toString())
            is Map<*, *> -> obj(v)
            is Pair<*, *> -> list(listOf(v.first, v.second))
            is ByteArray -> if (v.size <= INLINE_BYTES) string("base64:" + Base64.getEncoder().encodeToString(v))
            else string("<${v.size} bytes>")
            is IntArray -> list(v.asList())
            is LongArray -> list(v.asList())
            is FloatArray -> list(v.asList())
            is DoubleArray -> list(v.asList())
            is BooleanArray -> list(v.asList())
            is List<*> -> list(v)
            is BlobRef -> string(v.toString())
            else -> string(v.toString())
        }
    }

    private fun number(d: Double, text: String) {
        if (d.isNaN() || d.isInfinite()) string(text) else out.write(text)
    }

    private fun obj(m: Map<*, *>) {
        if (m.isEmpty()) {
            out.write("{}")
            return
        }
        out.write("{")
        depth++
        var first = true
        for ((k, v) in m) {
            if (!first) out.write(",")
            first = false
            newline()
            string(k.toString())
            out.write(if (pretty) ": " else ":")
            value(v)
        }
        depth--
        newline()
        out.write("}")
    }

    private fun list(l: List<*>) {
        if (l.isEmpty()) {
            out.write("[]")
            return
        }
        val simple = l.all { it == null || it is Number || it is Boolean }
        out.write("[")
        depth++
        var first = true
        for (v in l) {
            if (!first) out.write(if (simple && pretty) ", " else ",")
            first = false
            if (!simple) newline()
            value(v)
        }
        depth--
        if (!simple) newline()
        out.write("]")
    }

    private fun newline() {
        if (!pretty) return
        out.write("\n")
        repeat(depth) { out.write("  ") }
    }

    fun string(s: String) {
        out.write("\"")
        for (c in s) {
            when (c) {
                '"' -> out.write("\\\"")
                '\\' -> out.write("\\\\")
                '\n' -> out.write("\\n")
                '\r' -> out.write("\\r")
                '\t' -> out.write("\\t")
                else -> if (c.code < 0x20) out.write(String.format("\\u%04x", c.code)) else out.write(c.code)
            }
        }
        out.write("\"")
    }

    companion object {
        const val INLINE_BYTES = 4096

        fun quote(s: String): String {
            val w = java.io.StringWriter()
            JsonOut(w).string(s)
            return w.toString()
        }
    }
}
