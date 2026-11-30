package com.dhg0x.il2cppdumper

import java.io.File
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Compacta a pasta de saida de um dump para compartilhar ou salvar fora do app. */
object OutputExport {

    private const val BUFFER = 1 shl 16

    fun totalBytes(dir: File): Long = dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }

    /** Escreve [dir] como zip em [out]; [onProgress] recebe 0..100. */
    fun zip(dir: File, out: OutputStream, onProgress: (Int) -> Unit = {}) {
        val total = totalBytes(dir).coerceAtLeast(1L)
        var done = 0L
        var lastPercent = -1
        val buffer = ByteArray(BUFFER)
        ZipOutputStream(out.buffered(BUFFER)).use { zip ->
            for (file in dir.walkTopDown().filter { it.isFile }.sortedBy { it.path }) {
                val name = dir.name + "/" + file.relativeTo(dir).invariantSeparatorsPath
                zip.putNextEntry(ZipEntry(name).apply { time = file.lastModified() })
                file.inputStream().use { input ->
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        zip.write(buffer, 0, read)
                        done += read
                        val percent = (done * 100 / total).toInt()
                        if (percent != lastPercent) {
                            lastPercent = percent
                            onProgress(percent)
                        }
                    }
                }
                zip.closeEntry()
            }
        }
    }

    /** Nome sugerido para o zip: pacote e data. */
    fun suggestedName(target: Il2CppTarget): String {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.ROOT).format(Date())
        val base = target.packageName.filter { it.isLetterOrDigit() || it in "._-" }.ifEmpty { "dump" }
        return "$base-$stamp.zip"
    }
}
