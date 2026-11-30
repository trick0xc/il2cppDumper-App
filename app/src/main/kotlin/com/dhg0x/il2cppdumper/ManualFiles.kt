package com.dhg0x.il2cppdumper

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.io.RandomAccessFile

/** Um arquivo escolhido pelo usuario, ja copiado para o armazenamento do app. */
data class PickedFile(val name: String, val path: String, val size: Long)

/**
 * Arquivos escolhidos a mao (lib e metadata), para dumpar sem o jogo instalado.
 *
 * O seletor do Android entrega um content:// que pode sumir; copiamos uma vez
 * para filesDir/manual/<tipo>/ e dali em diante e um arquivo normal, que o dump
 * mapeia direto. Cada tipo guarda so o ultimo escolhido.
 */
object ManualFiles {

    const val LIBRARY = "lib"
    const val METADATA = "meta"
    const val PROFILE = "perfil"

    private const val BUFFER = 1 shl 20

    private fun dir(context: Context, kind: String) = File(context.filesDir, "manual/$kind")

    /** O ultimo arquivo deste tipo que ficou guardado, se houver. */
    fun current(context: Context, kind: String): PickedFile? =
        dir(context, kind).listFiles()?.firstOrNull { it.isFile && !it.name.endsWith(".part") }
            ?.let { PickedFile(it.name, it.absolutePath, it.length()) }

    fun clear(context: Context, kind: String) {
        dir(context, kind).listFiles()?.forEach { it.delete() }
    }

    /** Copia [uri] para o armazenamento do app; [onProgress] recebe 0..100 (ou -1 sem tamanho). */
    fun import(context: Context, uri: Uri, kind: String, onProgress: (Int) -> Unit): PickedFile {
        val resolver = context.contentResolver
        var name = "arquivo"
        var size = -1L
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                cursor.getString(0)?.let { name = it }
                if (!cursor.isNull(1)) size = cursor.getLong(1)
            }
        }
        // O nome vem de fora: so o nome base, sem separadores.
        name = name.substringAfterLast('/').substringAfterLast('\\').filter { it >= ' ' && it !in "<>:\"|?*" }.trim()
            .trimStart('.').ifEmpty { "arquivo" }

        val folder = dir(context, kind).apply { mkdirs() }
        val partial = File(folder, "$name.part")
        partial.delete()
        val input = resolver.openInputStream(uri) ?: throw IllegalStateException("nao deu para abrir o arquivo escolhido")
        var copied = 0L
        input.use { stream ->
            partial.outputStream().use { out ->
                val buffer = ByteArray(BUFFER)
                var lastPercent = -2
                while (true) {
                    val read = stream.read(buffer)
                    if (read < 0) break
                    out.write(buffer, 0, read)
                    copied += read
                    val percent = if (size > 0) (copied * 100 / size).toInt() else -1
                    if (percent != lastPercent) {
                        lastPercent = percent
                        onProgress(percent)
                    }
                }
            }
        }
        if (copied == 0L) {
            partial.delete()
            throw IllegalStateException("$name esta vazio")
        }
        // So agora troca o anterior: uma copia que falhou no meio nao apaga o que ja havia.
        folder.listFiles()?.forEach { if (it != partial) it.delete() }
        val target = File(folder, name)
        check(partial.renameTo(target)) { "nao deu para guardar $name" }
        return PickedFile(name, target.absolutePath, target.length())
    }

    /** ABI pelo e_machine do cabecalho ELF, ou null se nao for ELF. */
    fun elfAbi(path: String): String? = runCatching {
        RandomAccessFile(path, "r").use { file ->
            val head = ByteArray(20)
            if (file.read(head) < 20) return@use null
            if (head[0] != 0x7F.toByte() || head[1] != 'E'.code.toByte() || head[2] != 'L'.code.toByte() || head[3] != 'F'.code.toByte()) {
                return@use null
            }
            when ((head[18].toInt() and 0xFF) or ((head[19].toInt() and 0xFF) shl 8)) {
                0xB7 -> "arm64-v8a"
                0x28 -> "armeabi-v7a"
                0x3E -> "x86_64"
                0x03 -> "x86"
                else -> "desconhecida"
            }
        }
    }.getOrNull()

    /** "4.22" se a lib e Unreal Engine (pela string de build), ou null. */
    fun unrealVersion(path: String): String? = runCatching {
        com.dhg0x.il2cpp.io.MappedByteSource.readOnly(File(path)).use {
            com.dhg0x.il2cpp.unreal.UnrealReflection.engineVersion(it)
        }
    }.getOrNull()

    /** Versao do metadata pelo cabecalho (em claro ou XOR de 1 byte); 0 se nao der. */
    fun metadataVersion(path: String): Int = runCatching {
        RandomAccessFile(path, "r").use { file ->
            val head = ByteArray(8)
            if (file.read(head) < 8) return@use 0
            val key = (head[0].toInt() xor 0xAF) and 0xFF
            val ok = ((head[1].toInt() xor key) and 0xFF) == 0x1B &&
                ((head[2].toInt() xor key) and 0xFF) == 0xB1 &&
                ((head[3].toInt() xor key) and 0xFF) == 0xFA
            if (!ok) return@use 0
            var version = 0
            for (i in 0 until 4) version = version or (((head[4 + i].toInt() xor key) and 0xFF) shl (8 * i))
            if (version in 1..99) version else 0
        }
    }.getOrDefault(0)

    /** "0x7a1b2c3000", "7A1B2C3000" ou vazio (0). Lanca com mensagem se nao for hexadecimal. */
    fun parseAddress(text: String, what: String): Long {
        val clean = text.trim().removePrefix("0x").removePrefix("0X").replace("_", "")
        if (clean.isEmpty()) return 0L
        return clean.toULongOrNull(16)?.toLong() ?: throw IllegalArgumentException("$what: '$text' nao e um endereco hexadecimal")
    }
}
