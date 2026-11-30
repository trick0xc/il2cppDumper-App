package com.trickhook.il2cpp.arm64

import java.io.Writer

/**
 * Writes annotated listings:
 *
 * ```
 * ; UnityEngine.Debug$$Log
 * ; RVA 0x1a2b3c, 42 instrucoes
 * 0x001a2b3c  a9bf7bfd  stp x29, x30, [sp, #-0x10]!
 * 0x001a2b40  b0000008  adrp x8, 0x1a3c000
 * 0x001a2b44  f9400100  ldr x0, [x8]                         ; "Hello"
 * 0x001a2b48  94000010  bl 0x1a2b88                          ; UnityEngine.Debug$$LogInternal
 * ```
 *
 * Addresses are printed as RVAs (what IDA, Frida and script.json use); the
 * operands are exactly the decoder's text.
 */
class ListingWriter(private val analyzer: MethodAnalyzer) {

    /** Writes each method in [addresses]; with [withCallers], lists its callers first. */
    fun writeMethods(out: Writer, addresses: List<Long>, withCallers: Boolean = false) {
        addresses.forEachIndexed { index, address ->
            if (index > 0) out.write("\n")
            val listing = analyzer.disassemble(address)
            write(out, listing, if (withCallers && listing.method != null) analyzer.callersOf(listing.method.address) else null)
        }
        out.flush()
    }

    fun write(out: Writer, listing: Disassembly, callers: List<CodeSite>? = null) {
        val method = listing.method
        if (method != null) {
            out.write("; ${method.name}\n")
            if (method.aliases > 0) {
                out.write("; corpo compartilhado com mais ${method.aliases} nome(s):\n")
                for (alias in analyzer.namesAt(method.address).drop(1).take(MAX_ALIASES_SHOWN)) {
                    out.write(";   $alias\n")
                }
                if (method.aliases > MAX_ALIASES_SHOWN) out.write(";   ...\n")
            }
        } else {
            out.write("; sem metodo conhecido em ${hex(analyzer.rva(listing.start))}\n")
        }
        out.write("; RVA ${hex(analyzer.rva(listing.start))}, ${listing.lines.size} instrucoes\n")
        listing.unreliableReason?.let {
            out.write("; ATENCAO: estes bytes nao sao confiaveis ($it); a listagem abaixo pode ser lixo\n")
        }
        if (callers != null) {
            if (callers.isEmpty()) {
                out.write("; nenhuma chamada direta encontrada\n")
            } else {
                out.write("; chamado por (${callers.size}):\n")
                for (site in callers.take(MAX_CALLERS_SHOWN)) {
                    out.write(";   ${hex(analyzer.rva(site.siteAddress))}  ${site.method.name}\n")
                }
                if (callers.size > MAX_CALLERS_SHOWN) out.write(";   ...\n")
            }
        }
        val line = StringBuilder(128)
        for (entry in listing.lines) {
            line.setLength(0)
            line.append(hex(analyzer.rva(entry.address), 8)).append("  ")
            line.append(A64Instruction.hex8(entry.word.toLong())).append("  ")
            entry.instruction.appendText(line)
            val comment = entry.comment
            if (comment != null) {
                while (line.length < COMMENT_COLUMN) line.append(' ')
                line.append(" ; ").append(comment)
            }
            line.append('\n')
            out.write(line.toString())
        }
        if (listing.truncated) out.write("; truncado em ${listing.lines.size} instrucoes\n")
    }

    private fun hex(value: Long, digits: Int = 0): String {
        val text = java.lang.Long.toHexString(value)
        return "0x" + if (text.length < digits) "0".repeat(digits - text.length) + text else text
    }

    private companion object {
        const val COMMENT_COLUMN = 64
        const val MAX_ALIASES_SHOWN = 10
        const val MAX_CALLERS_SHOWN = 200
    }
}
