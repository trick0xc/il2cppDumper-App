package com.dhg0x.il2cpp.unity

import com.dhg0x.il2cpp.unity.texture.PngWriter
import com.dhg0x.il2cpp.unity.texture.TextureDecoder
import com.dhg0x.il2cpp.unity.texture.TextureFormat
import java.io.BufferedOutputStream
import java.io.BufferedWriter
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStreamWriter

internal object Exporters {

    val EXPORTABLE = setOf("TextAsset", "Texture2D", "Sprite", "AudioClip", "MonoBehaviour", "Mesh")

    /** Biggest texture (pixels) decoded whole in memory to crop sprites from. */
    private const val SPRITE_TEXTURE_PIXELS = 4096 * 4096

    fun export(ctx: ExportContext, file: InventoryFile, sf: SerializedFile, obj: ObjectInfo, asset: InventoryAsset): ExportResult =
        when (obj.classId) {
            ClassIds.TEXT_ASSET -> textAsset(ctx, sf, obj)
            ClassIds.TEXTURE_2D -> texture(ctx, file, sf, obj)
            ClassIds.AUDIO_CLIP -> audio(ctx, file, sf, obj)
            ClassIds.MONO_BEHAVIOUR -> monoBehaviour(ctx, sf, obj, asset)
            ClassIds.SPRITE -> sprite(ctx, file, sf, obj)
            ClassIds.MESH -> mesh(ctx, file, sf, obj)
            else -> ExportResult(null, null, manifestOnly = true)
        }

    private inline fun <T> writeFile(ctx: ExportContext, f: File, block: (java.io.OutputStream) -> T): T {
        try {
            val result = BufferedOutputStream(FileOutputStream(f), 1 shl 16).use(block)
            ctx.written(f)
            return result
        } catch (e: Throwable) {
            f.delete()
            throw e
        }
    }

    private fun payload(v: Any?, what: String): BlobRef? = when (v) {
        is BlobRef -> v
        is ByteArray -> BlobRef(ArrayData(v), 0, v.size.toLong())
        is String -> v.toByteArray(Charsets.UTF_8).let { BlobRef(ArrayData(it), 0, it.size.toLong()) }
        null -> null
        else -> throw IOException("$what com tipo inesperado ${v.javaClass.simpleName}")
    }

    // ------------------------------------------------------------- TextAsset

    private fun textAsset(ctx: ExportContext, sf: SerializedFile, obj: ObjectInfo): ExportResult {
        val m = ObjectReading.read(sf, obj, null, rawStrings = setOf("m_Script"))
        val name = m["m_Name"] as? String ?: ""
        val data = payload(m["m_Script"], "m_Script") ?: throw IOException("TextAsset sem m_Script")
        val head = data.data.bytes(data.offset, minOf(data.length, 8192L).toInt())
        val hasExt = Regex("""\.[A-Za-z0-9]{1,8}$""").containsMatchIn(name)
        val ext = if (hasExt) "" else if (looksLikeText(head)) ".txt" else ".bytes"
        val f = ctx.target("TextAsset", name, ext, obj.pathId)
        writeFile(ctx, f) { data.copyTo(it) }
        return ExportResult(ctx.relative(f), null)
    }

    fun looksLikeText(head: ByteArray): Boolean {
        if (head.isEmpty()) return true
        if (head.any { it.toInt() == 0 }) return false
        val decoder = Charsets.UTF_8.newDecoder()
        return try {
            // the sample may cut a multi-byte character at the end: tolerate the last 3 bytes
            decoder.decode(java.nio.ByteBuffer.wrap(head, 0, maxOf(0, if (head.size == 8192) head.size - 3 else head.size)))
            true
        } catch (e: java.nio.charset.CharacterCodingException) {
            false
        }
    }

    // ------------------------------------------------------------- Texture2D

    private class Texture(
        val name: String, val width: Int, val height: Int, val format: Int, val data: BlobRef
    )

    private fun textureOf(ctx: ExportContext, file: InventoryFile, sf: SerializedFile, obj: ObjectInfo): Texture {
        val m = ObjectReading.read(sf, obj, null)
        val name = m["m_Name"] as? String ?: ""
        val width = (m["m_Width"] as Number).toInt()
        val height = (m["m_Height"] as Number).toInt()
        val format = (m["m_TextureFormat"] as Number).toInt()
        @Suppress("UNCHECKED_CAST")
        val stream = m["m_StreamData"] as? Map<String, Any?>
        val path = stream?.get("path") as? String
        val data = if (!path.isNullOrEmpty()) {
            ctx.resource(file, path, (stream["offset"] as Number).toLong(), (stream["size"] as Number).toLong())
        } else {
            payload(m["image data"], "image data") ?: throw IOException("Texture2D sem dados de imagem")
        }
        return Texture(name, width, height, format, data)
    }

    private fun texture(ctx: ExportContext, file: InventoryFile, sf: SerializedFile, obj: ObjectInfo): ExportResult {
        val t = textureOf(ctx, file, sf, obj)
        if (t.width == 0 || t.height == 0 || t.data.length == 0L) return ExportResult(null, "textura vazia (${t.width}x${t.height}, ${t.data.length} bytes)")
        if (!TextureDecoder.isSupported(t.format)) throw UnsupportedFormatException(TextureFormat.unsupportedReason(t.format))
        val f = ctx.target("Texture2D", t.name, ".png", obj.pathId)
        val result = writeFile(ctx, f) { out ->
            TextureDecoder.toPng(t.format, t.width, t.height, t.data.data, t.data.offset, t.data.length, out)
        }
        return ExportResult(ctx.relative(f), null, notes = result.notes)
    }

    // ------------------------------------------------------------- Mesh

    private fun mesh(ctx: ExportContext, file: InventoryFile, sf: SerializedFile, obj: ObjectInfo): ExportResult {
        val m = ObjectReading.read(sf, obj, null)
        @Suppress("UNCHECKED_CAST")
        val vertexData = m["m_VertexData"] as? Map<String, Any?>
        var bytes = when (val raw = vertexData?.get("m_DataSize")) {
            is ByteArray -> raw
            is BlobRef -> raw.load()
            else -> ByteArray(0)
        }
        @Suppress("UNCHECKED_CAST")
        val stream = m["m_StreamData"] as? Map<String, Any?>
        val path = stream?.get("path") as? String
        if (bytes.isEmpty() && !path.isNullOrEmpty()) {
            bytes = ctx.resource(file, path, (stream["offset"] as Number).toLong(), (stream["size"] as Number).toLong()).load()
        }
        val name = m["m_Name"] as? String ?: ""
        val f = ctx.target("Mesh", name, ".obj", obj.pathId)
        val triangles = writeFile(ctx, f) { out ->
            val writer = java.io.OutputStreamWriter(out, Charsets.UTF_8)
            MeshObj.write(m, bytes, sf.unityVersion.atLeast(2019), writer).also { writer.flush() }
        }
        return ExportResult(ctx.relative(f), null, notes = listOf("$triangles triangulos"))
    }

    // ------------------------------------------------------------- Sprite

    private fun sprite(ctx: ExportContext, file: InventoryFile, sf: SerializedFile, obj: ObjectInfo): ExportResult {
        if (obj.type?.tree == null) return ExportResult(null, "Sprite sem type tree: so manifesto", manifestOnly = true)
        val m = ObjectReading.read(sf, obj, null)
        val name = m["m_Name"] as? String ?: ""
        @Suppress("UNCHECKED_CAST")
        val rd = m["m_RD"] as? Map<String, Any?> ?: throw IOException("Sprite sem m_RD")
        @Suppress("UNCHECKED_CAST")
        val texPtr = rd["texture"] as? Map<String, Any?> ?: throw IOException("Sprite sem textura")
        val fileId = (texPtr["m_FileID"] as Number).toInt()
        val pathId = (texPtr["m_PathID"] as Number).toLong()
        if (pathId == 0L) return ExportResult(null, "Sprite em SpriteAtlas (textura nula) nao suportado")
        @Suppress("UNCHECKED_CAST")
        val rect = rd["textureRect"] as? Map<String, Any?> ?: throw IOException("Sprite sem textureRect")
        val rx = (rect["x"] as Number).toDouble()
        val ry = (rect["y"] as Number).toDouble()
        val rw = (rect["width"] as Number).toDouble()
        val rh = (rect["height"] as Number).toDouble()
        val settings = (rd["settingsRaw"] as? Number)?.toInt() ?: 0
        val notes = ArrayList<String>()
        if ((settings ushr 2) and 0xF != 0) notes += "rotacao do sprite ignorada"
        if (settings and 1 != 0 && (settings ushr 1) and 1 != 0) notes += "empacotamento justo (tight) ignorado: recorte retangular"

        val (texFile, texSf) = if (fileId == 0) file to sf else {
            val ext = sf.externalFor(fileId) ?: throw IOException("Sprite aponta para arquivo externo $fileId inexistente")
            ctx.serializedFile(ext.fileName) ?: throw IOException("arquivo ${ext.fileName} da textura nao encontrado")
        }
        val texObj = texSf.objectById(pathId) ?: throw IOException("textura $pathId nao encontrada em ${texFile.name}")
        val key = texFile.source.display + "#" + pathId
        val tex = textureOf(ctx, texFile, texSf, texObj)
        if (!TextureDecoder.isSupported(tex.format)) throw UnsupportedFormatException(TextureFormat.unsupportedReason(tex.format))
        if (tex.width.toLong() * tex.height > SPRITE_TEXTURE_PIXELS) throw IOException("textura ${tex.width}x${tex.height} grande demais para recortar sprite")
        val pixels = ctx.spriteCache.takeIf { ctx.spriteCacheKey == key } ?: run {
            ctx.spriteCache = null
            val need = TextureFormat.mip0Size(tex.format, tex.width, tex.height)
            if (need > tex.data.length) throw IOException("dados da textura truncados")
            val bytes = tex.data.data.bytes(tex.data.offset, need.toInt())
            TextureDecoder.decodeRgba(tex.format, tex.width, tex.height, bytes).also {
                ctx.spriteCache = it
                ctx.spriteCacheKey = key
            }
        }
        val x0 = Math.floor(rx).toInt().coerceIn(0, tex.width)
        val y0 = Math.floor(ry).toInt().coerceIn(0, tex.height)
        val x1 = Math.ceil(rx + rw).toInt().coerceIn(x0, tex.width)
        val y1 = Math.ceil(ry + rh).toInt().coerceIn(y0, tex.height)
        val w = x1 - x0
        val h = y1 - y0
        if (w <= 0 || h <= 0) return ExportResult(null, "retangulo do sprite vazio")
        val f = ctx.target("Sprite", name, ".png", obj.pathId)
        writeFile(ctx, f) { out ->
            PngWriter(out, w, h).use { png ->
                // file order is bottom-up: the top PNG row is y1 - 1
                for (y in y1 - 1 downTo y0) png.writeRow(pixels, (y * tex.width + x0) * 4)
                png.finish()
            }
        }
        return ExportResult(ctx.relative(f), null, notes = notes)
    }

    // ------------------------------------------------------------- AudioClip

    private fun audio(ctx: ExportContext, file: InventoryFile, sf: SerializedFile, obj: ObjectInfo): ExportResult {
        val m = ObjectReading.read(sf, obj, null)
        val name = m["m_Name"] as? String ?: ""
        @Suppress("UNCHECKED_CAST")
        val res = m["m_Resource"] as? Map<String, Any?>
        val source = res?.get("m_Source") as? String
        val data = if (!source.isNullOrEmpty()) {
            ctx.resource(file, source, (res["m_Offset"] as Number).toLong(), (res["m_Size"] as Number).toLong())
        } else {
            payload(m["m_AudioData"], "m_AudioData") ?: throw IOException("AudioClip sem dados de audio")
        }
        if (data.length == 0L) return ExportResult(null, "AudioClip vazio")
        val head = data.data.bytes(data.offset, minOf(16L, data.length).toInt())
        val f = ctx.target("AudioClip", name, audioExtension(head), obj.pathId)
        writeFile(ctx, f) { data.copyTo(it) }
        return ExportResult(ctx.relative(f), null)
    }

    fun audioExtension(head: ByteArray): String {
        fun starts(s: String) = head.size >= s.length && s.indices.all { head[it] == s[it].code.toByte() }
        return when {
            starts("FSB5") || starts("FSB4") -> ".fsb"
            starts("OggS") -> ".ogg"
            starts("RIFF") -> ".wav"
            starts("ID3") || (head.size >= 2 && head[0] == 0xFF.toByte() && head[1].toInt() and 0xE0 == 0xE0) -> ".mp3"
            starts("fLaC") -> ".flac"
            head.size >= 8 && String(head, 4, 4, Charsets.US_ASCII) == "ftyp" -> ".m4a"
            else -> ".bin"
        }
    }

    // ------------------------------------------------------------- MonoBehaviour

    private fun monoBehaviour(ctx: ExportContext, sf: SerializedFile, obj: ObjectInfo, asset: InventoryAsset): ExportResult {
        val header = HandReaders.monoBehaviourHeader(sf.reader(obj), sf)
        @Suppress("UNCHECKED_CAST")
        val ptr = header["m_Script"] as Map<String, Any?>
        val script = ctx.script(sf, (ptr["m_FileID"] as Number).toInt(), (ptr["m_PathID"] as Number).toLong())
        val ownName = header["m_Name"] as? String ?: ""
        val baseName = ownName.ifEmpty { script?.className ?: "MonoBehaviour" }
        val hasTree = obj.type?.tree?.children?.isNotEmpty() == true
        var layoutNote: String? = null
        val layout = if (hasTree) null else if (script == null) {
            layoutNote = "MonoScript nao encontrado"
            null
        } else {
            ctx.layoutFor(script, sf).also {
                if (it == null) layoutNote = ctx.layoutError(script, sf) ?: if (ctx.typeResolver == null) "sem metadados IL2CPP para gerar o layout" else "layout indisponivel"
            }
        }
        if (!hasTree && layout == null) return rawBehaviour(ctx, sf, obj, baseName, layoutNote ?: "sem type tree")
        val reader = sf.reader(obj)
        val value = try {
            TypeTreeReader().read(obj.type?.tree?.takeIf { hasTree } ?: layout!!, reader)
        } catch (e: Exception) {
            return rawBehaviour(ctx, sf, obj, baseName, "leitura falhou (${e.message})")
        }
        val notes = ArrayList<String>()
        val left = reader.end - reader.position
        if (left != 0L && value.values.none { it === SkippedReferences }) {
            if (!hasTree) return rawBehaviour(ctx, sf, obj, baseName, "layout gerado nao confere: sobraram $left bytes")
            notes += "sobraram $left bytes"
        }
        if (value.values.any { it === SkippedReferences }) notes += "ManagedReferencesRegistry ignorado"
        val f = ctx.target("MonoBehaviour", baseName, ".json", obj.pathId)
        writeFile(ctx, f) { out ->
            val w = BufferedWriter(OutputStreamWriter(out, Charsets.UTF_8))
            val root = LinkedHashMap<String, Any?>()
            if (script != null) {
                root["@script"] = script.fullName
                root["@assembly"] = script.assemblyName
            }
            root["@layout"] = if (hasTree) "type tree" else "gerado dos metadados IL2CPP"
            root.putAll(value)
            JsonOut(w).value(root)
            w.write("\n")
            w.flush()
        }
        return ExportResult(ctx.relative(f), null, notes = notes)
    }

    private fun rawBehaviour(ctx: ExportContext, sf: SerializedFile, obj: ObjectInfo, name: String, why: String): ExportResult {
        val f = ctx.target("MonoBehaviour", name, ".bin", obj.pathId)
        writeFile(ctx, f) { sf.data.copyTo(obj.byteStart, obj.byteSize, it) }
        return ExportResult(ctx.relative(f), null, notes = listOf("bytes brutos: $why"))
    }
}
