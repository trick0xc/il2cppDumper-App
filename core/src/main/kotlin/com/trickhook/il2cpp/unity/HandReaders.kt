package com.trickhook.il2cpp.unity

import java.io.IOException

/**
 * Readers for the few classes we export when the file carries no type tree
 * (player builds strip them). They follow the per-version layouts AssetStudio
 * uses and return the same keys the type tree path would, so the exporters do
 * not care which path produced the map.
 */
object HandReaders {

    /** BuildTarget.NoTarget: editor data, which carries extra editor-only fields. */
    private const val NO_TARGET = -2

    private const val INLINE_LIMIT = 1 shl 20

    fun pptr(r: UnityReader, file: SerializedFile): LinkedHashMap<String, Any?> {
        val fileId = r.i32()
        val pathId = if (file.version < 14) r.i32().toLong() else r.i64()
        return linkedMapOf("m_FileID" to fileId, "m_PathID" to pathId)
    }

    private fun objectHeader(r: UnityReader, file: SerializedFile) {
        if (file.targetPlatform == NO_TARGET) {
            r.u32() // m_ObjectHideFlags
            pptr(r, file) // m_PrefabParentObject
            pptr(r, file) // m_PrefabInternal
        }
    }

    private fun bytesOrRef(r: UnityReader, len: Long): Any {
        if (len < 0 || len > r.remaining) throw IOException("tamanho de dados invalido $len")
        if (len > INLINE_LIMIT) {
            val ref = BlobRef(r.data, r.position, len)
            r.skip(len)
            return ref
        }
        return r.bytes(len.toInt())
    }

    private fun byteArrayField(r: UnityReader): Any {
        val len = r.i32().toLong()
        val v = bytesOrRef(r, len)
        r.align(4)
        return v
    }

    /** Name of a NamedObject, or null if the first field does not look like a name. */
    fun tryName(file: SerializedFile, obj: ObjectInfo): String? = runCatching {
        val r = file.reader(obj)
        objectHeader(r, file)
        val len = r.i32()
        if (len < 0 || len > 1024 || len > r.remaining) return null
        val bytes = r.bytes(len)
        val s = String(bytes, Charsets.UTF_8)
        if (s.any { it.code < 0x20 && it != '\t' }) null else s
    }.getOrNull()

    fun namedObject(r: UnityReader, file: SerializedFile): LinkedHashMap<String, Any?> {
        objectHeader(r, file)
        return linkedMapOf("m_Name" to r.alignedString())
    }

    fun textAsset(r: UnityReader, file: SerializedFile): LinkedHashMap<String, Any?> {
        val map = namedObject(r, file)
        map["m_Script"] = byteArrayField(r)
        return map
    }

    fun monoScript(r: UnityReader, file: SerializedFile): LinkedHashMap<String, Any?> {
        val v = file.unityVersion
        val map = namedObject(r, file)
        if (v.atLeast(3, 4)) {
            map["m_ExecutionOrder"] = r.i32()
            if (v.major < 5) r.u32() else r.skip(16)
        }
        if (v.major < 3) r.alignedString()
        map["m_ClassName"] = r.alignedString()
        if (v.major >= 3) map["m_Namespace"] = r.alignedString()
        map["m_AssemblyName"] = r.alignedString()
        return map
    }

    /** The fixed MonoBehaviour prefix; the script fields follow at `r.position`. */
    fun monoBehaviourHeader(r: UnityReader, file: SerializedFile): LinkedHashMap<String, Any?> {
        objectHeader(r, file)
        val map = LinkedHashMap<String, Any?>()
        map["m_GameObject"] = pptr(r, file)
        map["m_Enabled"] = r.u8()
        r.align(4)
        map["m_Script"] = pptr(r, file)
        map["m_Name"] = r.alignedString()
        return map
    }

    private fun streamingInfo(r: UnityReader, v: UnityVersion): LinkedHashMap<String, Any?> {
        val offset = if (v.major >= 2020) r.i64() else r.u32()
        val size = r.u32()
        val path = r.alignedString()
        return linkedMapOf("offset" to offset, "size" to size, "path" to path)
    }

    fun texture2D(r: UnityReader, file: SerializedFile): LinkedHashMap<String, Any?> {
        val v = file.unityVersion
        if (!v.isKnown) throw IOException("versao do Unity desconhecida, layout do Texture2D incerto")
        val map = namedObject(r, file)
        if (v.atLeast(2017, 3)) {
            if (!v.atLeast(2023, 2)) {
                r.i32() // m_ForcedFallbackFormat
                r.bool() // m_DownscaleFallback
            }
            if (v.atLeast(2020, 2)) r.bool() // m_IsAlphaChannelOptional
            r.align(4)
        }
        map["m_Width"] = r.i32()
        map["m_Height"] = r.i32()
        map["m_CompleteImageSize"] = r.u32()
        if (v.major >= 2020) r.i32() // m_MipsStripped
        map["m_TextureFormat"] = r.i32()
        if (!v.atLeast(5, 2)) map["m_MipMap"] = r.bool() else map["m_MipCount"] = r.i32()
        if (v.atLeast(2, 6)) r.bool() // m_IsReadable
        if (v.major >= 2020) r.bool() // m_IsPreProcessed
        if (v.atLeast(2019, 3)) {
            r.bool() // m_IgnoreMasterTextureLimit / m_IgnoreMipmapLimit
            if (v.atLeast(2022, 2)) r.align(4)
        }
        if (v.major >= 3 && !v.atLeast(5, 5)) r.bool() // m_ReadAllowed
        if (v.atLeast(2022, 2)) r.alignedString() // m_MipmapLimitGroupName
        if (v.atLeast(2018, 2)) r.bool() // m_StreamingMipmaps
        r.align(4)
        if (v.atLeast(2018, 2)) r.i32() // m_StreamingMipmapsPriority
        map["m_ImageCount"] = r.i32()
        map["m_TextureDimension"] = r.i32()
        // GLTextureSettings
        r.i32(); r.i32(); r.f32()
        if (v.major >= 2017) { r.i32(); r.i32(); r.i32() } else r.i32()
        if (v.major >= 3) map["m_LightmapFormat"] = r.i32()
        if (v.atLeast(3, 5)) map["m_ColorSpace"] = r.i32()
        if (v.atLeast(2020, 2)) {
            val blobLen = r.i32()
            if (blobLen < 0 || blobLen > r.remaining) throw IOException("m_PlatformBlob invalido ($blobLen)")
            map["m_PlatformBlob"] = r.bytes(blobLen)
            r.align(4)
        }
        val imageSize = r.i32().toLong()
        if (imageSize < 0 || imageSize > r.remaining) throw IOException("tamanho de imagem invalido $imageSize (layout do Texture2D diferente?)")
        map["image data"] = bytesOrRef(r, imageSize)
        if (imageSize == 0L && v.atLeast(5, 3)) {
            r.align(4)
            map["m_StreamData"] = streamingInfo(r, v)
        }
        val w = map["m_Width"] as Int
        val h = map["m_Height"] as Int
        if (w < 0 || h < 0 || w > 65536 || h > 65536) throw IOException("dimensoes invalidas ${w}x$h (layout do Texture2D diferente?)")
        return map
    }

    fun audioClip(r: UnityReader, file: SerializedFile): LinkedHashMap<String, Any?> {
        val v = file.unityVersion
        if (!v.isKnown) throw IOException("versao do Unity desconhecida, layout do AudioClip incerto")
        val map = namedObject(r, file)
        if (v.major < 5) {
            if (!v.atLeast(2, 6)) throw IOException("AudioClip anterior ao Unity 2.6 nao suportado")
            map["m_Format"] = r.i32()
            map["m_Type"] = r.i32()
            r.bool(); r.bool(); r.align(4)
            if (v.atLeast(3, 2)) {
                r.i32() // m_Stream
                val size = r.i32().toLong()
                val padded = if (size % 4 != 0L) size + 4 - size % 4 else size
                if (r.remaining != padded) {
                    val offset = r.u32()
                    map["m_Resource"] = linkedMapOf("m_Source" to file.name + ".resS", "m_Offset" to offset, "m_Size" to size)
                } else {
                    map["m_AudioData"] = bytesOrRef(r, size)
                }
            } else {
                val size = r.i32().toLong()
                map["m_AudioData"] = bytesOrRef(r, size)
            }
            return map
        }
        map["m_LoadType"] = r.i32()
        map["m_Channels"] = r.i32()
        map["m_Frequency"] = r.i32()
        map["m_BitsPerSample"] = r.i32()
        map["m_Length"] = r.f32()
        map["m_IsTrackerFormat"] = r.bool()
        r.align(4)
        map["m_SubsoundIndex"] = r.i32()
        r.bool(); r.bool(); r.bool(); r.align(4)
        val source = r.alignedString()
        val offset = r.i64()
        val size = r.i64()
        map["m_Resource"] = linkedMapOf("m_Source" to source, "m_Offset" to offset, "m_Size" to size)
        map["m_CompressionFormat"] = r.i32()
        return map
    }
}
