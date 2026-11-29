package com.trickhook.il2cpp.arm64

/**
 * Turns the compact (kind, index) pair stored per entry into text on demand.
 * Names are never stored: 470 000 method names would cost tens of megabytes on
 * a heap that is already nearly full after a dump.
 */
fun interface EntryNamer {
    fun name(kind: Int, index: Int): String
}

/**
 * Sorts (address, kind, index) triples by address without boxing, keeping the
 * insertion order among equal addresses, so the first entry added for an address
 * is the one used as its primary name.
 */
private class TripleCollector(initial: Int) {
    var addresses = LongArray(maxOf(16, initial))
    var kinds = ByteArray(maxOf(16, initial))
    var indices = IntArray(maxOf(16, initial))
    var size = 0

    fun add(address: Long, kind: Int, index: Int) {
        if (size == addresses.size) {
            val grown = addresses.size * 2
            addresses = addresses.copyOf(grown)
            kinds = kinds.copyOf(grown)
            indices = indices.copyOf(grown)
        }
        addresses[size] = address
        kinds[size] = kind.toByte()
        indices[size] = index
        size++
    }

    /** Returns the permutation that sorts by (address, insertion order). */
    fun sortedOrder(): IntArray {
        if (size == 0) return IntArray(0)
        var low = Long.MAX_VALUE
        var high = Long.MIN_VALUE
        for (i in 0 until size) {
            if (addresses[i] < low) low = addresses[i]
            if (addresses[i] > high) high = addresses[i]
        }
        val sequenceBits = 64 - java.lang.Long.numberOfLeadingZeros(size.toLong())
        val span = high - low
        val fits = span >= 0 && (span == 0L || 64 - java.lang.Long.numberOfLeadingZeros(span) + sequenceBits <= 63)
        if (fits) {
            // One primitive sort over packed (address delta, sequence) keys.
            val keys = LongArray(size) { ((addresses[it] - low) shl sequenceBits) or it.toLong() }
            keys.sort()
            val mask = (1L shl sequenceBits) - 1
            return IntArray(size) { (keys[it] and mask).toInt() }
        }
        // Addresses too far apart to pack: fall back to a boxed sort (never hit by
        // a real library, whose code spans far less than 2^40 bytes).
        return (0 until size).sortedWith(compareBy<Int> { addresses[it] }.thenBy { it }).toIntArray()
    }
}

/**
 * Every known code address with a name: IL2CPP methods (plain and generic
 * instances), invokers and other registered code pointers, exported ELF
 * functions. Sorted by address; [starts] holds each distinct address once and is
 * what method bodies are bounded by.
 */
class FunctionTable private constructor(
    private val entryAddresses: LongArray,
    private val entryKinds: ByteArray,
    private val entryIndices: IntArray,
    /** Distinct entry addresses, ascending. */
    val starts: LongArray,
    /** firstEntry[i] is the first entry for starts[i]; firstEntry[starts.size] == entry count. */
    private val firstEntry: IntArray,
    private val namer: EntryNamer
) {

    val entryCount: Int get() = entryAddresses.size

    val functionCount: Int get() = starts.size

    fun entryAddress(entry: Int): Long = entryAddresses[entry]

    fun entryKind(entry: Int): Int = entryKinds[entry].toInt()

    fun entryIndex(entry: Int): Int = entryIndices[entry]

    fun entryName(entry: Int): String =
        runCatching { namer.name(entryKinds[entry].toInt(), entryIndices[entry]) }
            .getOrElse { "<sem nome: ${it.javaClass.simpleName}>" }

    /** Index into [starts] of exactly [address], or -1. */
    fun functionAt(address: Long): Int {
        val found = starts.binarySearch(address)
        return if (found >= 0) found else -1
    }

    /** Index into [starts] of the last start at or below [address], or -1. */
    fun functionContaining(address: Long): Int {
        val found = starts.binarySearch(address)
        return if (found >= 0) found else -found - 2
    }

    fun primaryEntry(function: Int): Int = firstEntry[function]

    /** Number of entries (names) sharing the body at starts[function]. */
    fun aliasCount(function: Int): Int = firstEntry[function + 1] - firstEntry[function]

    fun functionName(function: Int): String = entryName(firstEntry[function])

    /** Next distinct start after starts[function], or -1 for the last one. */
    fun nextStart(function: Int): Long = if (function + 1 < starts.size) starts[function + 1] else -1L

    class Builder(expected: Int = 1024) {
        private val collector = TripleCollector(expected)

        fun add(address: Long, kind: Int, index: Int): Builder {
            collector.add(address, kind, index)
            return this
        }

        fun build(namer: EntryNamer): FunctionTable {
            val order = collector.sortedOrder()
            val count = order.size
            val addresses = LongArray(count) { collector.addresses[order[it]] }
            val kinds = ByteArray(count) { collector.kinds[order[it]] }
            val indices = IntArray(count) { collector.indices[order[it]] }
            var distinct = 0
            for (i in 0 until count) if (i == 0 || addresses[i] != addresses[i - 1]) distinct++
            val starts = LongArray(distinct)
            val first = IntArray(distinct + 1)
            var at = 0
            for (i in 0 until count) {
                if (i == 0 || addresses[i] != addresses[i - 1]) {
                    starts[at] = addresses[i]
                    first[at] = i
                    at++
                }
            }
            first[distinct] = count
            return FunctionTable(addresses, kinds, indices, starts, first, namer)
        }
    }

    companion object {
        /** A table from explicit names, for tests and small tools. */
        fun ofNames(names: Map<Long, String>): FunctionTable {
            val list = names.entries.toList()
            val builder = Builder(list.size)
            list.forEachIndexed { index, entry -> builder.add(entry.key, 0, index) }
            return builder.build { _, index -> list[index].value }
        }
    }
}

/**
 * Data the code reaches through ADRP: IL2CPP metadata usage slots (TypeInfo,
 * Il2CppType, MethodInfo, FieldInfo, StringLiteral), sorted by address. Each slot
 * stores its usage kind and the metadata index; text is produced on demand.
 */
class SlotTable private constructor(
    /** Slot addresses, ascending, unique. */
    val addresses: LongArray,
    private val usages: ByteArray,
    private val indices: IntArray,
    private val describer: SlotDescriber
) {

    interface SlotDescriber {
        /** Short text for a listing comment, e.g. `"Hello"` or `UnityEngine.Debug_TypeInfo`. */
        fun describe(usage: Int, index: Int): String

        /** The literal's text for [USAGE_STRING_LITERAL] slots, else null. */
        fun literal(usage: Int, index: Int): String?
    }

    val size: Int get() = addresses.size

    fun slotAt(address: Long): Int {
        val found = addresses.binarySearch(address)
        return if (found >= 0) found else -1
    }

    fun usage(slot: Int): Int = usages[slot].toInt()

    fun index(slot: Int): Int = indices[slot]

    fun describe(slot: Int): String =
        runCatching { describer.describe(usages[slot].toInt(), indices[slot]) }
            .getOrElse { "<sem nome: ${it.javaClass.simpleName}>" }

    fun literal(slot: Int): String? =
        runCatching { describer.literal(usages[slot].toInt(), indices[slot]) }.getOrNull()

    class Builder(expected: Int = 1024) {
        private val collector = TripleCollector(expected)

        fun add(address: Long, usage: Int, index: Int): Builder {
            collector.add(address, usage, index)
            return this
        }

        fun build(describer: SlotDescriber): SlotTable {
            val order = collector.sortedOrder()
            var distinct = 0
            for (i in order.indices) {
                if (i == 0 || collector.addresses[order[i]] != collector.addresses[order[i - 1]]) distinct++
            }
            val addresses = LongArray(distinct)
            val usages = ByteArray(distinct)
            val indices = IntArray(distinct)
            var at = -1
            for (i in order.indices) {
                val source = order[i]
                if (i == 0 || collector.addresses[source] != collector.addresses[order[i - 1]]) {
                    at++
                    addresses[at] = collector.addresses[source]
                    usages[at] = collector.kinds[source]
                    indices[at] = collector.indices[source]
                }
            }
            return SlotTable(addresses, usages, indices, describer)
        }
    }

    companion object {
        const val USAGE_TYPE_INFO = 1
        const val USAGE_IL2CPP_TYPE = 2
        const val USAGE_METHOD_DEF = 3
        const val USAGE_FIELD_INFO = 4
        const val USAGE_STRING_LITERAL = 5
        const val USAGE_METHOD_REF = 6

        val EMPTY: SlotTable = Builder(0).build(object : SlotDescriber {
            override fun describe(usage: Int, index: Int) = ""
            override fun literal(usage: Int, index: Int): String? = null
        })

        /**
         * A table from explicit entries, for tests: address -> (usage, text).
         * For string literal slots the text is the literal itself.
         */
        fun of(entries: Map<Long, Pair<Int, String>>): SlotTable {
            val list = entries.entries.toList()
            val builder = Builder(list.size)
            list.forEachIndexed { index, entry -> builder.add(entry.key, entry.value.first, index) }
            return builder.build(object : SlotDescriber {
                override fun describe(usage: Int, index: Int): String =
                    if (usage == USAGE_STRING_LITERAL) quote(list[index].value.second) else list[index].value.second

                override fun literal(usage: Int, index: Int): String? =
                    if (usage == USAGE_STRING_LITERAL) list[index].value.second else null
            })
        }

        /** A string literal as a listing shows it: quoted, escaped, cut at [limit] characters. */
        fun quote(text: String, limit: Int = 80): String {
            val out = StringBuilder(minOf(text.length, limit) + 8)
            out.append('"')
            var written = 0
            for (character in text) {
                if (written >= limit) {
                    out.append("...")
                    break
                }
                when (character) {
                    '\n' -> out.append("\\n")
                    '\r' -> out.append("\\r")
                    '\t' -> out.append("\\t")
                    '"' -> out.append("\\\"")
                    '\\' -> out.append("\\\\")
                    else -> if (character < ' ') {
                        out.append("\\u%04x".format(character.code))
                    } else {
                        out.append(character)
                    }
                }
                written++
            }
            out.append('"')
            return out.toString()
        }
    }
}
