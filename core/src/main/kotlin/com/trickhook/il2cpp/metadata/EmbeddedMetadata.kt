package com.trickhook.il2cpp.metadata

import com.trickhook.il2cpp.io.ByteSource

/**
 * Acha um global-metadata.dat embutido dentro de outro arquivo, como o
 * libunity.so de jogos que nao mandam o metadata solto no APK (Standoff 2).
 *
 * Procura o magic 0xFAB11BAF em claro e tambem com XOR de um byte (o mesmo
 * disfarce que [Metadata] ja desfaz). So o magic nao basta, 4 bytes aparecem por
 * acaso; o cabecalho tem que fechar: versao suportada, o primeiro offset igual ao
 * tamanho do proprio cabecalho, e todo par (offset, tamanho) dentro do arquivo.
 * O tamanho do metadata e o fim da secao que termina mais longe.
 */
object EmbeddedMetadata {

    data class Found(
        /** Onde o metadata comeca dentro do arquivo hospedeiro. */
        val offset: Long,
        val length: Long,
        val version: Int,
        /** 0 em claro; senao o byte de XOR. */
        val xorKey: Int,
        /** Quantos outros candidatos validos havia (o maior ganha). */
        val alternatives: Int
    )

    private val SANITY = byteArrayOf(0xAF.toByte(), 0x1B, 0xB1.toByte(), 0xFA.toByte())
    private const val CHUNK = 1 shl 20
    private const val MAX_HEADER = 0x200
    private const val MIN_PAIRS = 10
    // Os mesmos limites que [Metadata] aceita.
    private const val MIN_VERSION = 16
    private const val MAX_VERSION = 31

    /** O maior metadata valido em [source], ou null. */
    fun find(source: ByteSource, checkCancelled: () -> Unit = {}): Found? {
        val candidates = ArrayList<Found>()
        val buffer = ByteArray(CHUNK + 3)
        var base = 0L
        val size = source.size
        while (base < size - 3) {
            checkCancelled()
            // 3 bytes de sobra para o magic que cruza o fim do bloco.
            val length = minOf((CHUNK + 3).toLong(), size - base).toInt()
            source.copyOut(base, buffer, 0, length)
            val limit = minOf(CHUNK, length - 3)
            for (i in 0 until limit) {
                val key = (buffer[i].toInt() xor SANITY[0].toInt()) and 0xFF
                if ((buffer[i + 1].toInt() xor SANITY[1].toInt()) and 0xFF != key) continue
                if ((buffer[i + 2].toInt() xor SANITY[2].toInt()) and 0xFF != key) continue
                if ((buffer[i + 3].toInt() xor SANITY[3].toInt()) and 0xFF != key) continue
                validate(source, base + i, key)?.let(candidates::add)
            }
            base += CHUNK
        }
        val best = candidates.maxByOrNull { it.length } ?: return null
        return best.copy(alternatives = candidates.size - 1)
    }

    private fun validate(source: ByteSource, start: Long, key: Int): Found? {
        val available = source.size - start
        if (available < MAX_HEADER) return null
        fun int(at: Int): Int {
            var value = 0
            for (b in 0 until 4) {
                value = value or (((source.uint8At(start + at + b) xor key) and 0xFF) shl (8 * b))
            }
            return value
        }
        val version = int(4)
        if (version !in MIN_VERSION..MAX_VERSION) return null
        // O primeiro par e o stringLiteral, que comeca logo depois do cabecalho.
        val headerSize = int(8)
        if (headerSize <= 8 || headerSize > MAX_HEADER || headerSize % 4 != 0) return null
        val pairs = (headerSize - 8) / 8
        if (pairs < MIN_PAIRS) return null
        var end = headerSize.toLong()
        for (index in 0 until pairs) {
            val offset = int(8 + index * 8).toLong() and 0xFFFFFFFFL
            val length = int(12 + index * 8).toLong() and 0xFFFFFFFFL
            if (length == 0L) continue
            if (offset < headerSize || offset + length > available) return null
            end = maxOf(end, offset + length)
        }
        if (end <= headerSize) return null
        return Found(start, end, version, key, 0)
    }
}
