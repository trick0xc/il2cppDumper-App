package com.trickhook.il2cpp.dotnet

import java.io.ByteArrayOutputStream

/**
 * Buffer de bytes com as primitivas que o formato de metadata do .NET usa.
 *
 * O inteiro comprimido (ECMA-335 II.23.2) e big-endian e o proprio tamanho
 * esta nos bits altos do primeiro byte, entao os tres casos tem que ser
 * escritos exatamente nesta ordem.
 */
class ByteBuffer(initial: Int = 64) {

    private companion object {
        const val MAX_CAPACITY = Int.MAX_VALUE.toLong() - 8
    }

    private var data = ByteArray(initial)
    var size: Int = 0
        private set

    private fun ensure(extra: Int) {
        if (size + extra <= data.size) return
        val needed = size.toLong() + extra
        check(needed <= MAX_CAPACITY) { "buffer de metadata passaria de 2 GB" }
        // Em Long: dobrar um Int perto de 1 GB estoura e o laco nunca termina.
        var capacity = maxOf(data.size.toLong() * 2, 64L)
        while (capacity < needed) capacity *= 2
        data = data.copyOf(minOf(capacity, MAX_CAPACITY).toInt())
    }

    fun u8(value: Int) {
        ensure(1)
        data[size++] = value.toByte()
    }

    fun u16(value: Int) {
        ensure(2)
        data[size++] = value.toByte()
        data[size++] = (value ushr 8).toByte()
    }

    fun u32(value: Int) {
        ensure(4)
        data[size++] = value.toByte()
        data[size++] = (value ushr 8).toByte()
        data[size++] = (value ushr 16).toByte()
        data[size++] = (value ushr 24).toByte()
    }

    fun u32(value: Long) = u32(value.toInt())

    fun u64(value: Long) {
        u32(value.toInt())
        u32((value ushr 32).toInt())
    }

    fun bytes(source: ByteArray, from: Int = 0, count: Int = source.size - from) {
        ensure(count)
        System.arraycopy(source, from, data, size, count)
        size += count
    }

    fun zeros(count: Int) {
        ensure(count)
        size += count
    }

    /** Alinha o buffer, preenchendo com zero. */
    fun align(boundary: Int) {
        val over = size % boundary
        if (over != 0) zeros(boundary - over)
    }

    fun compressed(value: Int) {
        when {
            value < 0x80 -> u8(value)
            value < 0x4000 -> {
                u8(0x80 or (value ushr 8))
                u8(value and 0xFF)
            }
            else -> {
                u8(0xC0 or (value ushr 24))
                u8((value ushr 16) and 0xFF)
                u8((value ushr 8) and 0xFF)
                u8(value and 0xFF)
            }
        }
    }

    /** Inteiro comprimido com sinal, usado nos limites de array multidimensional. */
    fun compressedSigned(value: Int) {
        val rotated = if (value >= 0) value shl 1 else ((-value) shl 1) or 1
        compressed(rotated)
    }

    fun toByteArray(): ByteArray = data.copyOf(size)

    /** Bytes ja escritos, sem copia; validos so ate [size]. */
    internal fun backing(): ByteArray = data

    /** O blob gravado em [at] (tamanho comprimido + bytes) e igual a [value]? */
    internal fun blobEquals(at: Int, value: ByteArray): Boolean {
        val first = data[at].toInt() and 0xFF
        val length: Int
        val start: Int
        when {
            first and 0x80 == 0 -> { length = first; start = at + 1 }
            first and 0xC0 == 0x80 -> {
                length = ((first and 0x3F) shl 8) or (data[at + 1].toInt() and 0xFF); start = at + 2
            }
            else -> {
                length = ((first and 0x1F) shl 24) or ((data[at + 1].toInt() and 0xFF) shl 16) or
                    ((data[at + 2].toInt() and 0xFF) shl 8) or (data[at + 3].toInt() and 0xFF)
                start = at + 4
            }
        }
        if (length != value.size) return false
        for (k in value.indices) if (data[start + k] != value[k]) return false
        return true
    }

    fun writeTo(out: ByteArrayOutputStream) = out.write(data, 0, size)
}

/**
 * Heap de strings (#Strings): UTF-8 terminado em zero, uma entrada vazia
 * obrigatoria no offset 0. Deduplicado, porque nomes de tipo e de metodo se
 * repetem muito e o heap de um assembly grande seria varias vezes maior sem
 * isso.
 */
class StringHeap {

    private val buffer = ByteBuffer(1 shl 16)
    private val offsets = HashMap<String, Int>()

    init {
        buffer.u8(0)
        offsets[""] = 0
    }

    val size: Int get() = buffer.size

    fun add(text: String): Int {
        if (text.isEmpty()) return 0
        offsets[text]?.let { return it }
        val at = buffer.size
        buffer.bytes(text.toByteArray(Charsets.UTF_8))
        buffer.u8(0)
        offsets[text] = at
        return at
    }

    fun toByteArray(): ByteArray = buffer.toByteArray()

    internal fun chunk(padded: Int) = MetadataImage.Chunk(buffer.backing(), buffer.size, padded)
}

/**
 * Heap de blobs (#Blob): cada entrada e o tamanho comprimido seguido dos
 * bytes. Deduplicado pelo conteudo, o que importa bastante aqui porque
 * assinaturas identicas aparecem aos milhares.
 */
class BlobHeap {

    private val buffer = ByteBuffer(1 shl 16)

    // Tabela de hash aberta com o offset de cada blob dentro do proprio buffer:
    // 8 bytes por entrada em vez de uma segunda copia do blob mais Pair, lista e
    // entrada de HashMap (mais de 100 bytes cada, para mais de um milhao de blobs
    // de atributo quase todos distintos).
    private var slots = IntArray(1 shl 12) { -1 }
    private var hashes = IntArray(1 shl 12)
    private var used = 0

    init {
        buffer.u8(0)
    }

    val size: Int get() = buffer.size

    fun add(value: ByteArray): Int {
        if (value.isEmpty()) return 0
        val hash = value.contentHashCode()
        val mask = slots.size - 1
        var i = mix(hash) and mask
        while (true) {
            val at = slots[i]
            if (at < 0) break
            if (hashes[i] == hash && buffer.blobEquals(at, value)) return at
            i = (i + 1) and mask
        }
        val at = buffer.size
        buffer.compressed(value.size)
        buffer.bytes(value)
        slots[i] = at
        hashes[i] = hash
        if (++used * 2 > slots.size) grow()
        return at
    }

    fun add(value: ByteBuffer): Int = add(value.toByteArray())

    fun toByteArray(): ByteArray = buffer.toByteArray()

    internal fun chunk(padded: Int) = MetadataImage.Chunk(buffer.backing(), buffer.size, padded)

    private fun grow() {
        val oldSlots = slots
        val oldHashes = hashes
        slots = IntArray(oldSlots.size * 2) { -1 }
        hashes = IntArray(oldSlots.size * 2)
        val mask = slots.size - 1
        for (k in oldSlots.indices) {
            val at = oldSlots[k]
            if (at < 0) continue
            var i = mix(oldHashes[k]) and mask
            while (slots[i] >= 0) i = (i + 1) and mask
            slots[i] = at
            hashes[i] = oldHashes[k]
        }
    }

    private fun mix(h: Int): Int {
        val x = h * -0x61c88647
        return x xor (x ushr 16)
    }
}

/**
 * Heap de GUIDs (#GUID): entradas de 16 bytes, indexadas a partir de 1.
 */
class GuidHeap {

    private val buffer = ByteBuffer(32)
    private var count = 0

    val size: Int get() = buffer.size

    fun add(value: ByteArray): Int {
        require(value.size == 16) { "GUID tem que ter 16 bytes, veio ${value.size}" }
        buffer.bytes(value)
        return ++count
    }

    fun toByteArray(): ByteArray = buffer.toByteArray()

    internal fun chunk(padded: Int) = MetadataImage.Chunk(buffer.backing(), buffer.size, padded)
}

/**
 * Heap de strings de usuario (#US): tamanho comprimido, UTF-16LE e um byte
 * final que diz se algum caractere sai do intervalo ASCII imprimivel.
 *
 * O DummyDll nao tem literais de string em corpo de metodo, entao na pratica
 * este heap fica so com a entrada vazia - mas ele precisa existir com o byte
 * zero inicial para os leitores nao tropecarem.
 */
class UserStringHeap {

    private val buffer = ByteBuffer(16)
    private val offsets = HashMap<String, Int>()

    init {
        buffer.u8(0)
    }

    val size: Int get() = buffer.size
    val isEmpty: Boolean get() = buffer.size <= 1

    fun add(text: String): Int {
        offsets[text]?.let { return it }
        val at = buffer.size
        val encoded = text.toByteArray(Charsets.UTF_16LE)
        buffer.compressed(encoded.size + 1)
        buffer.bytes(encoded)
        var special = 0
        for (ch in text) {
            val code = ch.code
            if (code >= 0x80 || (code in 0x01..0x08) || (code in 0x0E..0x1F) ||
                code == 0x27 || code == 0x2D || code == 0x7F
            ) {
                special = 1
                break
            }
        }
        buffer.u8(special)
        offsets[text] = at
        return at
    }

    fun toByteArray(): ByteArray = buffer.toByteArray()

    internal fun chunk(padded: Int) = MetadataImage.Chunk(buffer.backing(), buffer.size, padded)
}
