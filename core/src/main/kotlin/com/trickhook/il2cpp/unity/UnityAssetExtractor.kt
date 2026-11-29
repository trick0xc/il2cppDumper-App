package com.trickhook.il2cpp.unity

import com.trickhook.il2cpp.unity.texture.TextureDecoder
import com.trickhook.il2cpp.unity.texture.TextureFormat
import java.io.BufferedOutputStream
import java.io.BufferedWriter
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStreamWriter

/**
 * AssetRipper-lite: lists and exports the assets of a Unity Android game.
 *
 * ```
 * UnityAssetExtractor(cacheDir, onLog = ::log, typeResolver = Il2CppScriptResolver(executor)).use { x ->
 *     val inventory = x.listFromApks(listOf(baseApk, splitApk, obb))
 *     val summary = x.export(inventory, setOf("Texture2D", "TextAsset"), outDir)
 * }
 * ```
 *
 * Memory: bundles are never read whole. LZ4 blocks are decompressed on demand
 * into a 32 MB LRU, LZMA (or any block over 8 MB) is streamed once to a temp
 * file in [cacheDir]; objects are read one at a time and big payloads (image
 * data, audio, text) are streamed from where they lie. Textures are decoded
 * a row of blocks at a time straight into the PNG encoder.
 *
 * [checkCancelled] is called between files and between objects; make it
 * throw (for example a CancellationException) to stop.
 */
class UnityAssetExtractor(
    private val cacheDir: File,
    private val onLog: (String) -> Unit = {},
    private val typeResolver: MonoBehaviourTypeResolver? = null,
    private val checkCancelled: () -> Unit = {}
) : AutoCloseable {

    private val opener = SourceOpener(cacheDir, onLog)

    /** Lists everything in the given APKs, split APKs, OBBs, or plain Unity files (bundles, .assets). */
    fun listFromApks(apks: List<File>): AssetInventory {
        val builder = InventoryBuilder()
        for (apk in apks) {
            checkCancelled()
            if (ZipIndex.isZip(apk)) {
                val index = try {
                    opener.zip(apk)
                } catch (e: IOException) {
                    builder.problem("${apk.name}: ${e.message}")
                    continue
                }
                val candidates = UnityApkScanner.scan(index)
                onLog("${apk.name}: ${candidates.size} arquivos Unity candidatos")
                for (c in candidates) {
                    checkCancelled()
                    builder.addCandidate(SourceRef(apk, c.entries), c.kind, c.size, c.name, c.detail)
                }
            } else {
                val headResult = runCatching { FileData(apk).use { it.bytes(0, minOf(64L, it.size).toInt()) } }
                val head = headResult.getOrNull()
                if (head == null) {
                    builder.problem("${apk.name}: ${headResult.exceptionOrNull()?.message}")
                    continue
                }
                val kind = when {
                    UnityFsBundle.sniff(head) == "UnityFS" -> CandidateKind.BUNDLE
                    UnityFsBundle.sniff(head) != null -> CandidateKind.UNSUPPORTED
                    apk.name.endsWith(".resS") || apk.name.endsWith(".resource") -> CandidateKind.RESOURCE
                    SerializedFile.sniff(head, apk.length()) > 0 -> CandidateKind.SERIALIZED
                    else -> null
                }
                if (kind == null) builder.problem("${apk.name}: nao parece um arquivo Unity")
                else builder.addCandidate(SourceRef(apk, emptyList()), kind, apk.length(), apk.name, UnityFsBundle.sniff(head) ?: "")
            }
            opener.releaseBundles()
        }
        return builder.build().also {
            onLog("inventario: ${it.serializedFiles.size} SerializedFiles, ${it.assets.size} objetos, ${it.problems.size} problemas")
        }
    }

    private inner class InventoryBuilder {
        val files = ArrayList<InventoryFile>()
        val assets = ArrayList<InventoryAsset>()
        val problems = ArrayList<String>()
        val scripts = HashMap<String, MonoScriptInfo>()
        var version: String? = null
        val pendingBehaviours = ArrayList<Triple<Int, String, Long>>() // asset index, external file name, script path id

        fun problem(text: String) {
            problems += text
            onLog(text)
        }

        fun addCandidate(source: SourceRef, kind: CandidateKind, size: Long, name: String, detail: String) {
            when (kind) {
                CandidateKind.UNSUPPORTED -> problem("${source.display}: $detail")
                CandidateKind.RESOURCE -> addFile(source, name, UnityFileKind.RESOURCE, size, null)
                CandidateKind.SERIALIZED -> addSerialized(source, name, null)
                CandidateKind.BUNDLE -> addBundle(source)
            }
        }

        private fun addBundle(source: SourceRef) {
            val bundle = try {
                opener.bundle(source)
            } catch (e: UnsupportedFormatException) {
                problem(e.message ?: "${source.display}: nao suportado")
                return
            } catch (e: Exception) {
                problem("${source.display}: erro ao abrir bundle: ${e.message}")
                return
            } catch (e: OutOfMemoryError) {
                problem("${source.display}: sem memoria para abrir o bundle")
                return
            }
            for (node in bundle.nodes) {
                checkCancelled()
                val nodeSource = SourceRef(source.archive, source.entries, node.path)
                val baseName = node.path.substringAfterLast('/')
                if (baseName.endsWith(".resS") || baseName.endsWith(".resource") || baseName.endsWith(".resource.split0")) {
                    addFile(nodeSource, baseName, UnityFileKind.RESOURCE, node.size, bundle.versionEngine)
                    continue
                }
                val looksSerialized = node.isSerializedFile || runCatching {
                    val d = bundle.nodeData(node)
                    SerializedFile.sniff(d.bytes(0, minOf(64L, d.size).toInt()), d.size) > 0
                }.getOrDefault(false)
                if (looksSerialized) addSerialized(nodeSource, baseName, bundle.versionEngine)
                else addFile(nodeSource, baseName, UnityFileKind.RESOURCE, node.size, bundle.versionEngine)
            }
        }

        private fun addFile(source: SourceRef, name: String, kind: UnityFileKind, size: Long, unity: String?): InventoryFile {
            val f = InventoryFile(files.size, source, name, kind, size, unity, 0, false, assets.size, assets.size)
            files += f
            return f
        }

        private fun addSerialized(source: SourceRef, name: String, bundleVersion: String?) {
            val sf = try {
                SerializedFile(opener.data(source), name, bundleVersion ?: version)
            } catch (e: UnsupportedFormatException) {
                problem(e.message ?: "${source.display}: nao suportado")
                return
            } catch (e: Exception) {
                problem("${source.display}: SerializedFile invalido: ${e.message}")
                return
            } catch (e: OutOfMemoryError) {
                problem("${source.display}: sem memoria para ler o SerializedFile")
                return
            }
            if (version == null && sf.unityVersion.isKnown) version = sf.unityVersionString
            val start = assets.size
            for ((i, obj) in sf.objects.withIndex()) {
                if (i and 255 == 0) checkCancelled()
                var name: String? = null
                var script: String? = null
                try {
                    when (obj.classId) {
                        ClassIds.MONO_SCRIPT -> {
                            val m = ObjectReading.read(sf, obj, null)
                            val info = MonoScriptInfo(m["m_ClassName"] as? String ?: "", m["m_Namespace"] as? String ?: "", m["m_AssemblyName"] as? String ?: "")
                            scripts[scriptKey(sf.name, obj.pathId)] = info
                            name = m["m_Name"] as? String ?: info.className
                        }
                        ClassIds.MONO_BEHAVIOUR -> {
                            val h = HandReaders.monoBehaviourHeader(sf.reader(obj), sf)
                            name = h["m_Name"] as? String
                            @Suppress("UNCHECKED_CAST")
                            val ptr = h["m_Script"] as Map<String, Any?>
                            val fileId = ptr["m_FileID"] as Int
                            val target = if (fileId == 0) sf.name else sf.externalFor(fileId)?.fileName
                            if (target != null) pendingBehaviours += Triple(assets.size, target, ptr["m_PathID"] as Long)
                        }
                        else -> name = ObjectReading.name(sf, obj)
                    }
                } catch (e: Exception) {
                    // a name is only cosmetic; the export will report the real error
                }
                assets += InventoryAsset(files.size, obj.pathId, obj.classId, name, obj.byteSize, script)
            }
            files += InventoryFile(
                files.size, source, name, UnityFileKind.SERIALIZED, sf.data.size, sf.unityVersionString,
                sf.version, sf.enableTypeTree && sf.types.any { it.tree != null }, start, assets.size
            )
        }

        fun scriptKey(fileName: String, pathId: Long) = fileName.lowercase() + "#" + pathId

        fun build(): AssetInventory {
            for ((index, file, pathId) in pendingBehaviours) {
                val info = scripts[scriptKey(file, pathId)] ?: continue
                val a = assets[index]
                assets[index] = InventoryAsset(a.fileIndex, a.pathId, a.classId, a.name, a.size, info.fullName)
            }
            return AssetInventory(files, assets, problems, version, scripts)
        }
    }

    /**
     * Exports the assets whose class name is in [filter] (empty = every class
     * with an exporter: TextAsset, Texture2D, Sprite, AudioClip, MonoBehaviour)
     * into `outputDir/<Class>/`, plus `assets.json` (every object, exported or
     * not) and `summary.txt`.
     */
    fun export(inventory: AssetInventory, filter: Set<String>, outputDir: File): ExportSummary {
        outputDir.mkdirs()
        val wanted = if (filter.isEmpty()) Exporters.EXPORTABLE else filter
        val ctx = ExportContext(inventory, opener, outputDir, typeResolver, onLog)
        val manifest = File(outputDir, "assets.json")
        var exported = 0
        var failed = 0
        var skipped = 0
        val byClass = sortedMapOf<String, Int>()
        val failedByClass = sortedMapOf<String, Int>()
        val errors = ArrayList<String>()
        BufferedWriter(OutputStreamWriter(FileOutputStream(manifest), Charsets.UTF_8), 1 shl 16).use { w ->
            val json = JsonOut(w, pretty = false)
            w.write("[\n")
            var firstEntry = true
            for (file in inventory.files) {
                if (file.kind != UnityFileKind.SERIALIZED) continue
                checkCancelled()
                val assets = inventory.assetsOf(file)
                val anyWanted = assets.any { it.className in wanted }
                var sf: SerializedFile? = null
                var openError: String? = null
                if (anyWanted) {
                    try {
                        opener.pin(file.source)
                        sf = SerializedFile(opener.data(file.source), file.name, file.unityVersion ?: inventory.unityVersion)
                    } catch (e: Exception) {
                        openError = "erro ao abrir ${file.displayPath}: ${e.message}"
                    } catch (e: OutOfMemoryError) {
                        openError = "sem memoria para abrir ${file.displayPath}"
                    }
                    if (openError != null) {
                        onLog(openError)
                        if (errors.size < MAX_ERRORS) errors += openError
                    }
                }
                for (asset in assets) {
                    val className = asset.className
                    var path: String? = null
                    var error: String? = null
                    var status: String
                    var note: String? = null
                    if (className !in wanted) {
                        status = "filtrado"
                        skipped++
                    } else if (sf == null) {
                        status = "erro"
                        error = openError
                        failed++
                    } else {
                        checkCancelled()
                        val obj = sf.objectById(asset.pathId)
                        val result = if (obj == null) ExportResult(null, "objeto nao encontrado ao reabrir o arquivo")
                        else try {
                            Exporters.export(ctx, file, sf, obj, asset)
                        } catch (e: OutOfMemoryError) {
                            ExportResult(null, "sem memoria para ${asset.className} ${asset.name ?: asset.pathId}")
                        } catch (e: UnsupportedFormatException) {
                            ExportResult(null, e.message ?: "nao suportado")
                        } catch (e: Exception) {
                            ExportResult(null, (e.message ?: e.javaClass.simpleName))
                        }
                        path = result.path
                        error = result.error
                        if (path != null) {
                            status = "exportado"
                            exported++
                            byClass[className] = (byClass[className] ?: 0) + 1
                        } else if (result.manifestOnly) {
                            status = "manifesto"
                            skipped++
                        } else {
                            status = "erro"
                            failed++
                            failedByClass[className] = (failedByClass[className] ?: 0) + 1
                            val text = "${file.name}/${asset.pathId} ($className ${asset.name ?: ""}): $error"
                            if (errors.size < MAX_ERRORS) errors += text
                            if (failed <= MAX_LOGGED_ERRORS) onLog(text)
                        }
                        if (result.notes.isNotEmpty()) note = result.notes.joinToString("; ")
                    }
                    if (!firstEntry) w.write(",\n")
                    firstEntry = false
                    w.write("{\"file\":"); json.string(file.displayPath)
                    w.write(",\"pathID\":"); w.write(asset.pathId.toString())
                    w.write(",\"classID\":"); w.write(asset.classId.toString())
                    w.write(",\"class\":"); json.string(className)
                    w.write(",\"name\":"); if (asset.name != null) json.string(asset.name) else w.write("null")
                    if (asset.script != null) { w.write(",\"script\":"); json.string(asset.script) }
                    w.write(",\"size\":"); w.write(asset.size.toString())
                    w.write(",\"status\":"); json.string(status)
                    if (path != null) { w.write(",\"exported\":"); json.string(path) }
                    if (error != null) { w.write(",\"error\":"); json.string(error) }
                    if (note != null) { w.write(",\"note\":"); json.string(note) }
                    w.write("}")
                }
            }
            w.write("\n]\n")
        }
        opener.releaseBundles()
        val summary = ExportSummary(outputDir, exported, failed, skipped, byClass, failedByClass, errors, ctx.bytesWritten)
        File(outputDir, "summary.txt").writeText(buildString {
            append("Unity ").append(inventory.unityVersion ?: "?").append('\n')
            append("arquivos: ").append(inventory.serializedFiles.size).append(", objetos: ").append(inventory.assets.size).append('\n')
            append(summary.toString()).append('\n')
            if (inventory.problems.isNotEmpty()) {
                append("\nproblemas no inventario:\n")
                inventory.problems.forEach { append("  ").append(it).append('\n') }
            }
            if (errors.isNotEmpty()) {
                append("\nprimeiros erros:\n")
                errors.forEach { append("  ").append(it).append('\n') }
            }
            append("\nobjetos por classe:\n")
            inventory.classCounts.forEach { (k, v) -> append("  ").append(k).append(": ").append(v).append('\n') }
        })
        onLog("exportacao: $exported exportados, $failed falhas, $skipped ignorados")
        return summary
    }

    override fun close() {
        opener.close()
    }

    companion object {
        /** Classes with a real exporter; everything else only goes to assets.json. */
        val EXPORTABLE_CLASSES: Set<String> get() = Exporters.EXPORTABLE

        private const val MAX_ERRORS = 200
        private const val MAX_LOGGED_ERRORS = 50
    }
}

class ExportResult(
    val path: String?,
    val error: String?,
    val manifestOnly: Boolean = false,
    val notes: List<String> = emptyList()
)

/** State shared by the exporters during one [UnityAssetExtractor.export]. */
internal class ExportContext(
    val inventory: AssetInventory,
    val opener: SourceOpener,
    val outputDir: File,
    val typeResolver: MonoBehaviourTypeResolver?,
    val onLog: (String) -> Unit
) {
    var bytesWritten = 0L
    /** Last texture decoded whole for sprite cropping (sprites of one atlas come together). */
    var spriteCacheKey: String? = null
    var spriteCache: ByteArray? = null
    private val usedNames = HashMap<String, HashSet<String>>()
    private val layouts = HashMap<String, TypeTreeNode?>()
    private val layoutErrors = HashMap<String, String>()

    private val filesByName: Map<String, List<InventoryFile>> by lazy {
        inventory.files.groupBy { it.name.lowercase() }
    }

    /** A unique file in `outputDir/<dir>/` for [name] + [ext]. */
    fun target(dir: String, name: String, ext: String, pathId: Long): File {
        val folder = File(outputDir, dir)
        folder.mkdirs()
        var base = sanitize(name).ifEmpty { "sem_nome_$pathId" }
        val used = usedNames.getOrPut(dir) { HashSet() }
        if (!used.add((base + ext).lowercase())) {
            base = "${base}_$pathId"
            used.add((base + ext).lowercase())
        }
        return File(folder, base + ext)
    }

    fun relative(f: File): String = f.relativeTo(outputDir).path.replace('\\', '/')

    fun script(file: SerializedFile, fileId: Int, pathId: Long): MonoScriptInfo? {
        val target = if (fileId == 0) file.name else file.externalFor(fileId)?.fileName ?: return null
        return inventory.scripts[inventory.scriptKey(target, pathId)]
    }

    fun layoutFor(script: MonoScriptInfo, file: SerializedFile): TypeTreeNode? {
        val resolver = typeResolver ?: return null
        val key = "${script.assemblyName}|${script.fullName}|${file.version}|${file.unityVersion.text}"
        if (key in layouts) return layouts[key]
        val node = try {
            val type = resolver.resolve(script.assemblyName, script.namespace, script.className)
            if (type == null) {
                layoutErrors[key] = "classe ${script.fullName} nao encontrada nos metadados"
                null
            } else MonoBehaviourLayoutGenerator(file.version, file.unityVersion).generate(type)
        } catch (e: Exception) {
            layoutErrors[key] = "falha ao gerar layout de ${script.fullName}: ${e.message}"
            null
        } catch (e: StackOverflowError) {
            layoutErrors[key] = "layout de ${script.fullName} recursivo demais"
            null
        }
        layouts[key] = node
        return node
    }

    fun layoutError(script: MonoScriptInfo, file: SerializedFile): String? =
        layoutErrors["${script.assemblyName}|${script.fullName}|${file.version}|${file.unityVersion.text}"]

    /**
     * A StreamingInfo / StreamedResource reference: `archive:/CAB-x/CAB-x.resS`,
     * `sharedassets0.assets.resS`, `x.resource`. Same container first.
     */
    fun resource(from: InventoryFile, path: String, offset: Long, size: Long): BlobRef {
        val base = path.substringAfterLast('/').substringAfterLast('\\').lowercase()
        val candidates = filesByName[base].orEmpty().filter { it.kind == UnityFileKind.RESOURCE } +
            filesByName[base].orEmpty().filter { it.kind != UnityFileKind.RESOURCE }
        if (candidates.isEmpty()) throw IOException("recurso $path nao encontrado")
        val best = candidates.firstOrNull { it.source.containerKey == from.source.containerKey }
            ?: candidates.firstOrNull { it.source.archive == from.source.archive }
            ?: candidates.first()
        val data = opener.data(best.source)
        if (offset < 0 || size < 0 || offset + size > data.size) {
            throw IOException("recurso $path: intervalo $offset+$size fora do arquivo (${data.size})")
        }
        return BlobRef(data, offset, size)
    }

    /** Opens another serialized file of the inventory by name, for cross-file PPtrs. */
    fun serializedFile(name: String): Pair<InventoryFile, SerializedFile>? {
        val f = filesByName[name.lowercase()].orEmpty().firstOrNull { it.kind == UnityFileKind.SERIALIZED } ?: return null
        return f to SerializedFile(opener.data(f.source), f.name, f.unityVersion ?: inventory.unityVersion)
    }

    fun written(f: File) {
        bytesWritten += f.length()
    }

    companion object {
        private val bad = Regex("""[\\/:*?"<>|\u0000-\u001f]""")

        fun sanitize(name: String): String {
            var s = bad.replace(name, "_").trim().trimEnd('.')
            if (s.length > 120) s = s.substring(0, 120)
            return s
        }
    }
}

/** Reads one object into a map: type tree when present, hand readers otherwise. */
internal object ObjectReading {

    private val namedClasses = setOf(
        21, 27, 28, 43, 48, 49, 74, 83, 89, 90, 91, 115, 117, 128, 134, 142, 152, 156, 187, 188, 213, 221, 240, 241,
        258, 271, 272, 319, 329, 687078895
    )

    fun read(
        file: SerializedFile, obj: ObjectInfo, resolverLayout: TypeTreeNode?,
        rawStrings: Set<String> = emptySet()
    ): LinkedHashMap<String, Any?> {
        val tree = obj.type?.tree
        val reader = file.reader(obj)
        if (tree != null && tree.children.isNotEmpty()) return TypeTreeReader(rawStrings = rawStrings).read(tree, reader)
        if (resolverLayout != null) return TypeTreeReader().read(resolverLayout, reader)
        return when (obj.classId) {
            ClassIds.TEXTURE_2D -> HandReaders.texture2D(reader, file)
            ClassIds.TEXT_ASSET -> HandReaders.textAsset(reader, file)
            ClassIds.AUDIO_CLIP -> HandReaders.audioClip(reader, file)
            ClassIds.MONO_SCRIPT -> HandReaders.monoScript(reader, file)
            ClassIds.MONO_BEHAVIOUR -> HandReaders.monoBehaviourHeader(reader, file)
            else -> throw UnsupportedFormatException("${ClassIds.name(obj.classId)} sem type tree: leitura nao suportada")
        }
    }

    /** Best-effort object name for the inventory, without reading the whole object. */
    fun name(file: SerializedFile, obj: ObjectInfo): String? {
        val tree = obj.type?.tree
        if (tree != null) {
            val first = tree.children.firstOrNull() ?: return null
            if (first.name == "m_Name" && first.type == "string") {
                return runCatching { file.reader(obj).alignedString(4096) }.getOrNull()
            }
            return null
        }
        if (obj.classId in namedClasses) return HandReaders.tryName(file, obj)
        return null
    }
}
