package com.trickhook.il2cppdumper

import android.os.Debug

/**
 * Mede a memoria do processo entre as etapas do dump.
 *
 * O heap Java ([Runtime]) e o que estoura com OutOfMemoryError. O PSS inclui o
 * que o heap nao ve: paginas dos mapeamentos que as relocacoes sujaram e o heap
 * nativo. E por ele que o low memory killer escolhe quem matar.
 */
class MemoryMeter {
    private val runtime = Runtime.getRuntime()
    private var stagePeak = 0L
    var peak = 0L
        private set

    /** Barato (duas chamadas nativas); pode rodar a cada bloco escrito. */
    fun sample() {
        val used = runtime.totalMemory() - runtime.freeMemory()
        if (used > stagePeak) stagePeak = used
        if (used > peak) peak = used
    }

    /** Uma linha para o log; zera o pico da etapa. Le o PSS, entao so entre etapas. */
    fun report(): String {
        sample()
        val used = runtime.totalMemory() - runtime.freeMemory()
        val line = "heap ${mb(used)} MB (pico da etapa ${mb(stagePeak)}, limite ${mb(runtime.maxMemory())})" +
            ", nativo ${mb(Debug.getNativeHeapAllocatedSize())} MB, PSS ${Debug.getPss() / 1024} MB"
        stagePeak = used
        return line
    }

    /** Versao curta, sem PSS, para quando a memoria ja acabou. */
    fun brief(): String {
        val used = runtime.totalMemory() - runtime.freeMemory()
        return "heap ${mb(used)}/${mb(runtime.maxMemory())} MB, pico ${mb(peak)} MB"
    }

    private fun mb(bytes: Long): Long = bytes / (1024 * 1024)
}

/** O dump ficou sem heap; a mensagem diz em que etapa e quanto havia. */
class DumpOutOfMemoryException(message: String) : RuntimeException(message)
