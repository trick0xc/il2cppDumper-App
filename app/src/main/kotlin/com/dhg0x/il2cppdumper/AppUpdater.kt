package com.dhg0x.il2cppdumper

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Atualizacao do app pelas releases do GitHub: a release mais nova (criada pelo
 * Actions a cada tag v*) traz o APK assinado com a mesma chave, entao o Android
 * instala por cima mantendo os dados.
 */
object AppUpdater {

    private const val LATEST = "https://api.github.com/repos/dhg0x/il2cppDumper-App/releases/latest"
    private const val PREFS = "atualizacao"
    private const val CHECK_MS = 12L * 60 * 60 * 1000

    data class Release(val version: String, val apkUrl: String, val apkName: String, val notes: String, val page: String)

    /** Consulta a release mais nova; null se nao houver ou sem rede. */
    fun latest(): Release? {
        val connection = URL(LATEST).openConnection() as HttpURLConnection
        connection.connectTimeout = 10_000
        connection.readTimeout = 15_000
        connection.setRequestProperty("Accept", "application/vnd.github+json")
        connection.setRequestProperty("User-Agent", "il2cppdumper")
        try {
            if (connection.responseCode != 200) return null
            val json = JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
            val tag = json.optString("tag_name").removePrefix("v")
            val assets = json.optJSONArray("assets") ?: return null
            for (i in 0 until assets.length()) {
                val asset = assets.getJSONObject(i)
                val name = asset.optString("name")
                if (name.endsWith(".apk")) {
                    return Release(tag, asset.optString("browser_download_url"), name, json.optString("body"), json.optString("html_url"))
                }
            }
            return null
        } finally {
            connection.disconnect()
        }
    }

    /** true se [remote] e mais nova que [local] ("4.2.1" > "4.2"). */
    fun isNewer(remote: String, local: String): Boolean {
        fun parts(v: String) = v.split('.', '-', '+').map { p -> p.takeWhile { it.isDigit() }.toIntOrNull() ?: 0 }
        val a = parts(remote)
        val b = parts(local)
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }
            val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }

    /** Checagem automatica: no maximo a cada 12 h. */
    fun dueForCheck(context: Context): Boolean {
        val last = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong("ultima", 0L)
        return System.currentTimeMillis() - last > CHECK_MS
    }

    fun markChecked(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putLong("ultima", System.currentTimeMillis()).apply()
    }

    /** Baixa o APK para o cache; [onProgress] recebe 0..100 (ou -1 sem tamanho). */
    fun download(context: Context, release: Release, onProgress: (Int) -> Unit): File {
        val dir = File(context.cacheDir, "update").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val target = File(dir, "il2cppdumper-${release.version}.apk")
        val partial = File(dir, target.name + ".part")
        var url = URL(release.apkUrl)
        var connection: HttpURLConnection
        // O GitHub redireciona para o armazenamento dos assets.
        var hops = 0
        while (true) {
            connection = url.openConnection() as HttpURLConnection
            connection.instanceFollowRedirects = true
            connection.connectTimeout = 15_000
            connection.readTimeout = 30_000
            connection.setRequestProperty("User-Agent", "il2cppdumper")
            val code = connection.responseCode
            if (code in 300..399 && hops++ < 5) {
                val next = connection.getHeaderField("Location") ?: break
                connection.disconnect()
                url = URL(url, next)
                continue
            }
            if (code != 200) {
                connection.disconnect()
                throw IllegalStateException("download falhou: HTTP $code")
            }
            break
        }
        try {
            val total = connection.contentLengthLong
            connection.inputStream.use { input ->
                partial.outputStream().use { out ->
                    val buffer = ByteArray(1 shl 16)
                    var copied = 0L
                    var last = -2
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        out.write(buffer, 0, read)
                        copied += read
                        val percent = if (total > 0) (copied * 100 / total).toInt() else -1
                        if (percent != last) { last = percent; onProgress(percent) }
                    }
                }
            }
        } finally {
            connection.disconnect()
        }
        check(partial.renameTo(target)) { "nao deu para guardar o APK" }
        return target
    }

    /** Abre o instalador do Android para o APK baixado. */
    fun install(context: Context, apk: File) {
        val uri = FileProvider.getUriForFile(context, context.packageName + ".files", apk)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }
}
