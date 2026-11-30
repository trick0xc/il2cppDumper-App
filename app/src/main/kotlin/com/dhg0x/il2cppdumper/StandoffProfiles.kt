package com.dhg0x.il2cppdumper

import android.content.Context
import com.dhg0x.il2cpp.standoff.StandoffProfile
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Perfis do Standoff 2 guardados no aparelho, alem do embutido no app:
 *
 *  - os baixados do repositorio (profiles/standoff/ na branch main), para que
 *    um perfil novo chegue sem precisar atualizar o app;
 *  - os que o solucionador deduziu num dump anterior, para o proximo dump do
 *    mesmo jogo ja achar o metadata na hora.
 *
 * Todos sao conferidos na carga como qualquer perfil; um que nao fecha so e pulado.
 */
object StandoffProfiles {

    private const val REMOTE = "https://raw.githubusercontent.com/dhg0x/il2cppDumper-App/main/profiles/standoff/"
    private const val INDEX = "index.txt"
    private const val REFRESH_MS = 12L * 60 * 60 * 1000
    private const val MAX_BYTES = 256 * 1024

    fun dir(context: Context): File = File(context.filesDir, "perfis").apply { mkdirs() }

    /** Perfis salvos, os mais novos primeiro. */
    fun saved(dir: File?): List<StandoffProfile> {
        val files = dir?.listFiles { f -> f.isFile && f.name.endsWith(".json") } ?: return emptyList()
        return files.sortedByDescending { it.lastModified() }.mapNotNull { file ->
            runCatching { StandoffProfile.fromJson(file.readText()) }.getOrNull()
        }
    }

    /** Guarda um perfil deduzido; devolve o arquivo (ou null se nao deu). */
    fun learn(dir: File?, profile: StandoffProfile): File? {
        if (dir == null) return null
        return runCatching {
            dir.mkdirs()
            val json = profile.toJson()
            val file = File(dir, "aprendido-${Integer.toHexString(json.hashCode())}.json")
            file.writeText(json)
            file
        }.getOrNull()
    }

    /**
     * Baixa os perfis listados no index.txt do repositorio, no maximo a cada 12 h
     * (ou sempre, com [force]). Devolve quantos perfis novos chegaram.
     */
    fun refresh(context: Context, force: Boolean = false): Int {
        val dir = dir(context)
        val stamp = File(dir, ".atualizado")
        if (!force && stamp.isFile && System.currentTimeMillis() - stamp.lastModified() < REFRESH_MS) return 0
        val names = fetch(REMOTE + INDEX)?.lineSequence()
            ?.map { it.trim() }
            ?.filter { it.endsWith(".json") && it.matches(Regex("[A-Za-z0-9._-]+")) }
            ?.toList() ?: return 0
        var added = 0
        for (name in names) {
            val text = fetch(REMOTE + name) ?: continue
            // So guarda o que e um perfil valido.
            if (runCatching { StandoffProfile.fromJson(text) }.isFailure) continue
            val file = File(dir, "remoto-$name")
            if (file.isFile && file.readText() == text) continue
            file.writeText(text)
            added++
        }
        stamp.writeText(System.currentTimeMillis().toString())
        stamp.setLastModified(System.currentTimeMillis())
        return added
    }

    private fun fetch(url: String): String? = runCatching {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = 10_000
        connection.readTimeout = 15_000
        connection.setRequestProperty("User-Agent", "il2cppdumper")
        try {
            if (connection.responseCode != 200) return@runCatching null
            val bytes = connection.inputStream.use { it.readNBytesCompat(MAX_BYTES + 1) }
            if (bytes.size > MAX_BYTES) null else String(bytes, Charsets.UTF_8)
        } finally {
            connection.disconnect()
        }
    }.getOrNull()

    private fun java.io.InputStream.readNBytesCompat(limit: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (out.size() < limit) {
            val read = read(buffer, 0, minOf(buffer.size, limit - out.size()))
            if (read < 0) break
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }
}
