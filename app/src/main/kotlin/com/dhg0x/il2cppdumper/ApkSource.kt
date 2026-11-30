package com.dhg0x.il2cppdumper

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import com.dhg0x.il2cpp.elf.ElfImage
import com.dhg0x.il2cpp.io.ByteSource
import com.dhg0x.il2cpp.io.MappedByteSource
import com.dhg0x.il2cpp.metadata.EmbeddedMetadata
import java.io.File
import java.util.zip.ZipFile

data class Il2CppTarget(
    val packageName: String,
    val label: String,
    val versionName: String,
    val abi: String,
    val libraryPath: String,
    val librarySource: String,
    val libraryName: String,
    val libraryReason: String,
    val librarySize: Long,
    val metadataSource: String,
    val metadataEntry: String,
    /** O APK base e os splits; os assets Unity ficam espalhados por eles. */
    val apks: List<String> = emptyList(),
    /**
     * O metadata nao vem solto: esta dentro de [metadataSource] (o libunity.so
     * extraido, ou o APK com [metadataEntry] apontando para ele). Standoff 2.
     */
    val metadataEmbedded: Boolean = false,
    /**
     * Sem libil2cpp.so: o IL2CPP inteiro e o metadata estao dentro do
     * libunity.so ([libraryPath]). O Standoff 2 faz isso, com o metadata embaralhado.
     */
    val il2cppMerged: Boolean = false,
    /** Escolhido a mao pelo usuario (arquivos, nao um app instalado). */
    val manual: Boolean = false,
    /** Lib dumpada da memoria: o endereco base em que ela estava carregada; 0 = arquivo normal. */
    val dumpBase: Long = 0L,
    /** Enderecos das registrations informados pelo usuario; 0 = procurar. */
    val codeRegistration: Long = 0L,
    val metadataRegistration: Long = 0L,
    /** [ENGINE_IL2CPP] ou [ENGINE_UNREAL]. */
    val engine: String = ENGINE_IL2CPP,
    // So para mostrar na tela.
    val versionCode: Long = 0L,
    val targetSdk: Int = 0,
    val lastUpdate: Long = 0L,
    /** Soma do APK base e dos splits. */
    val apkBytes: Long = 0L,
    /** Tamanho do global-metadata.dat solto; 0 se embutido ou desconhecido. */
    val metadataBytes: Long = 0L,
    /** Versao lida do cabecalho do metadata solto; 0 se nao deu para ler. */
    val metadataVersion: Int = 0
)

const val ENGINE_IL2CPP = "il2cpp"
const val ENGINE_UNREAL = "unreal"

val Il2CppTarget.isUnreal: Boolean get() = engine == ENGINE_UNREAL

object ApkSource {

    private const val METADATA_NAME = "global-metadata.dat"
    private const val LIBRARY_NAME = "libil2cpp.so"
    private const val UNITY_NAME = "libunity.so"

    /**
     * The marker we look for when the host is not called libil2cpp.so. Games that
     * link IL2CPP into libunity.so keep symbols around it even when the rest of
     * the library is stripped, so a *substring* match is what actually works:
     * Call of Duty Mobile exports ELF_HOOK_il2cpp_init and not il2cpp_init.
     */
    private const val HOST_SYMBOL = "il2cpp_init"
    private const val HOST_SYMBOL_WEAK = "il2cpp"

    private const val MAX_PROBED_LIBRARIES = 80

    private const val COPY_BUFFER = 1 shl 20

    private val abiOrder: List<String>
        get() = (Build.SUPPORTED_ABIS.toList() + listOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86"))
            .distinct()

    fun scan(context: Context): List<Il2CppTarget> {
        val pm = context.packageManager
        val installed = pm.getInstalledApplications(PackageManager.GET_META_DATA)
        // Um APK estranho nao pode derrubar a varredura inteira.
        return installed.mapNotNull { runCatching { inspect(pm, it) }.getOrNull() }
            .sortedBy { it.label.lowercase() }
    }

    fun inspect(pm: PackageManager, info: ApplicationInfo): Il2CppTarget? {
        val apks = apkPaths(info)
        if (apks.isEmpty()) return null

        // Metadata first: it is the cheap gate. Only a game that ships a
        // global-metadata.dat is worth the cost of probing its native libraries
        // for the IL2CPP host.
        // Sem metadata solto, ainda pode estar embutido no libunity.so (Standoff 2).
        // Ter libil2cpp.so e libunity.so lado a lado e um teste barato que deixa de
        // fora quem nao e Unity; a busca do metadata em si fica para a hora do dump.
        val loose = findMetadata(apks)
        // Ultimo caso: so o libunity.so, com o IL2CPP linkado dentro dele.
        val merged = if (loose == null) findMergedUnity(info, apks) else null
        val metadata = loose ?: merged?.let { it.containerOrPath() } ?: findEmbeddedHost(info, apks)
            ?: return inspectUnreal(pm, info, apks)
        val library = merged ?: findLibrary(info, apks) ?: return null

        val packageInfo = runCatching { pm.getPackageInfo(info.packageName, 0) }.getOrNull()
        val versionName = packageInfo?.versionName.orEmpty()
        val versionCode = when {
            packageInfo == null -> 0L
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.P -> packageInfo.longVersionCode
            else -> @Suppress("DEPRECATION") packageInfo.versionCode.toLong()
        }
        val (metadataBytes, metadataVersion) =
            if (loose != null) peekMetadata(loose.first, loose.second) else 0L to 0
        // Lib dentro do APK: o tamanho vem da entrada do zip.
        val librarySize = library.size.takeIf { it > 0L }
            ?: entrySize(library.source, library.path)

        return Il2CppTarget(
            packageName = info.packageName,
            label = pm.getApplicationLabel(info).toString(),
            versionName = versionName,
            abi = library.abi,
            libraryPath = library.path,
            librarySource = library.source,
            libraryName = library.name,
            libraryReason = library.reason,
            librarySize = librarySize,
            metadataSource = metadata.first,
            metadataEntry = metadata.second,
            apks = apks,
            metadataEmbedded = loose == null,
            il2cppMerged = merged != null,
            versionCode = versionCode,
            targetSdk = info.targetSdkVersion,
            lastUpdate = packageInfo?.lastUpdateTime ?: 0L,
            apkBytes = apks.sumOf { File(it).length() },
            metadataBytes = metadataBytes,
            metadataVersion = metadataVersion
        )
    }

    private data class LibraryLocation(
        val abi: String,
        val path: String,
        val source: String,
        val name: String,
        val reason: String,
        val size: Long
    ) {
        /** (arquivo, "") quando extraido; (APK, entrada) quando dentro do APK. */
        fun containerOrPath(): Pair<String, String> = if (source.isEmpty()) path to "" else source to path
    }

    private fun apkPaths(info: ApplicationInfo): List<String> {
        val all = mutableListOf<String>()
        info.sourceDir?.let { all += it }
        info.splitSourceDirs?.let { all += it }
        return all.filter { File(it).canRead() }
    }

    /**
     * Finds the library that hosts IL2CPP, without assuming its name.
     *
     * Order: the conventional libil2cpp.so first, because that is both the common
     * case and the cheapest; then, over the already extracted libraries in
     * nativeLibraryDir, whichever ELF carries an il2cpp symbol; then the APK by
     * name as a last resort. nativeLibraryDir is a public API, needs no root, and
     * the files there are plain files, so probing and later reading them is far
     * cheaper than inflating them out of the APK.
     */
    private fun findLibrary(info: ApplicationInfo, apks: List<String>): LibraryLocation? {
        val dir = info.nativeLibraryDir?.let { File(it) }
        val abi = dir?.name.orEmpty()

        val conventional = dir?.let { File(it, LIBRARY_NAME) }
        if (conventional != null && conventional.canRead() && conventional.length() > 0) {
            return LibraryLocation(
                abi, conventional.absolutePath, "", LIBRARY_NAME,
                "nome convencional em nativeLibraryDir", conventional.length()
            )
        }

        val bySymbol = dir?.let { probeForHost(it) }
        if (bySymbol != null) return bySymbol.copy(abi = abi)

        for (candidate in abiOrder) {
            val entry = "lib/$candidate/$LIBRARY_NAME"
            for (apk in apks) {
                if (hasEntry(apk, entry)) {
                    return LibraryLocation(
                        candidate, entry, apk, LIBRARY_NAME,
                        "nome convencional dentro do APK", 0L
                    )
                }
            }
        }
        return null
    }

    /**
     * The extracted library in [dir] that looks like the IL2CPP host. Biggest
     * first, because the host dwarfs everything else and that ordering means the
     * usual case is decided by the first probe; size is only the *order*, never
     * the criterion. When more than one library carries the symbol, the biggest
     * wins and the others are named in the reason so the choice is auditable.
     */
    private fun probeForHost(dir: File): LibraryLocation? {
        val candidates = (dir.listFiles() ?: return null)
            .filter { it.isFile && it.name.endsWith(".so") && it.length() > 0L }
            .sortedByDescending { it.length() }
            .take(MAX_PROBED_LIBRARIES)

        val strong = ArrayList<Pair<File, String>>()
        val weak = ArrayList<Pair<File, String>>()
        for (file in candidates) {
            val symbol = il2cppSymbolIn(file) ?: continue
            if (symbol.contains(HOST_SYMBOL)) strong += file to symbol else weak += file to symbol
            // Biggest first, so the first strong hit is already the best one.
            if (strong.isNotEmpty()) break
        }
        val picked = strong.firstOrNull() ?: weak.firstOrNull() ?: return null
        val (file, symbol) = picked
        val others = (strong + weak).drop(1).map { it.first.name }
        val extra = if (others.isEmpty()) "" else "; tambem casaram: ${others.joinToString(", ")}"
        return LibraryLocation(
            abi = dir.name,
            path = file.absolutePath,
            source = "",
            name = file.name,
            reason = "exporta '$symbol' (sem libil2cpp.so)$extra",
            size = file.length()
        )
    }

    /** The first dynamic symbol in [file] whose name mentions il2cpp, or null. */
    private fun il2cppSymbolIn(file: File): String? = runCatching {
        MappedByteSource.readOnly(file).use { source ->
            if (!ElfImage.looksLikeElf(source)) return@use null
            val image = ElfImage.parse(source)
            val names = image.symbols.asSequence().map { it.name }.filter { it.contains(HOST_SYMBOL_WEAK) }
            names.firstOrNull { it.contains(HOST_SYMBOL) } ?: names.firstOrNull()
        }
    }.getOrNull()

    private fun findMetadata(apks: List<String>): Pair<String, String>? {
        for (apk in apks) {
            val entry = runCatching {
                ZipFile(apk).use { zip ->
                    zip.entries().asSequence()
                        .map { it.name }
                        .firstOrNull { it.endsWith("/$METADATA_NAME") || it == METADATA_NAME }
                }
            }.getOrNull()
            if (entry != null) return apk to entry
        }
        return null
    }

    /**
     * Onde esta o libunity.so de um jogo IL2CPP que nao manda global-metadata.dat:
     * (arquivo extraido, "") ou (APK, entrada). So conta se o libil2cpp.so esta
     * junto, do mesmo ABI.
     */
    private fun findEmbeddedHost(info: ApplicationInfo, apks: List<String>): Pair<String, String>? {
        val dir = info.nativeLibraryDir?.let { File(it) }
        if (dir != null) {
            val unity = File(dir, UNITY_NAME)
            if (unity.canRead() && unity.length() > 0 && File(dir, LIBRARY_NAME).canRead()) {
                return unity.absolutePath to ""
            }
        }
        for (abi in abiOrder) {
            val unity = "lib/$abi/$UNITY_NAME"
            val apk = apks.firstOrNull { hasEntry(it, unity) } ?: continue
            if (apks.any { hasEntry(it, "lib/$abi/$LIBRARY_NAME") }) return apk to unity
        }
        return null
    }

    /**
     * Jogo Unreal Engine: libUE4.so (ou libUnreal.so). O dump e o SDK estatico
     * lido das tabelas de reflexao da lib.
     */
    private fun inspectUnreal(pm: PackageManager, info: ApplicationInfo, apks: List<String>): Il2CppTarget? {
        val library = findUnrealLibrary(info, apks) ?: return null
        val packageInfo = runCatching { pm.getPackageInfo(info.packageName, 0) }.getOrNull()
        val versionCode = when {
            packageInfo == null -> 0L
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.P -> packageInfo.longVersionCode
            else -> @Suppress("DEPRECATION") packageInfo.versionCode.toLong()
        }
        val (host, entry) = library.containerOrPath()
        return Il2CppTarget(
            packageName = info.packageName,
            label = pm.getApplicationLabel(info).toString(),
            versionName = packageInfo?.versionName.orEmpty(),
            abi = library.abi,
            libraryPath = library.path,
            librarySource = library.source,
            libraryName = library.name,
            libraryReason = library.reason,
            librarySize = library.size.takeIf { it > 0L } ?: entrySize(library.source, library.path),
            metadataSource = host,
            metadataEntry = entry,
            apks = apks,
            versionCode = versionCode,
            targetSdk = info.targetSdkVersion,
            lastUpdate = packageInfo?.lastUpdateTime ?: 0L,
            apkBytes = apks.sumOf { File(it).length() },
            engine = ENGINE_UNREAL
        )
    }

    private val UNREAL_NAMES = listOf("libUE4.so", "libUnreal.so", "libUE5.so")

    private fun findUnrealLibrary(info: ApplicationInfo, apks: List<String>): LibraryLocation? {
        val dir = info.nativeLibraryDir?.let { File(it) }
        if (dir != null) {
            for (name in UNREAL_NAMES) {
                val file = File(dir, name)
                if (file.canRead() && file.length() > 0) {
                    return LibraryLocation(dir.name, file.absolutePath, "", name, "Unreal Engine ($name)", file.length())
                }
            }
        }
        for (abi in abiOrder) {
            for (name in UNREAL_NAMES) {
                val entry = "lib/$abi/$name"
                val apk = apks.firstOrNull { hasEntry(it, entry) } ?: continue
                return LibraryLocation(abi, entry, apk, name, "Unreal Engine ($name)", 0L)
            }
        }
        return null
    }

    /**
     * Um libunity.so sem libil2cpp.so e sem Mono do lado: o IL2CPP foi linkado
     * dentro dele (Standoff 2). O metadata e procurado la dentro na hora do dump.
     */
    private fun findMergedUnity(info: ApplicationInfo, apks: List<String>): LibraryLocation? {
        val reason = "IL2CPP linkado no $UNITY_NAME (nao ha $LIBRARY_NAME)"
        val dir = info.nativeLibraryDir?.let { File(it) }
        if (dir != null) {
            val unity = File(dir, UNITY_NAME)
            val names = dir.list().orEmpty()
            if (unity.canRead() && unity.length() > 0 && LIBRARY_NAME !in names && names.none { it.startsWith("libmono") }) {
                return LibraryLocation(dir.name, unity.absolutePath, "", UNITY_NAME, reason, unity.length())
            }
            if (unity.canRead()) return null
        }
        for (abi in abiOrder) {
            val unity = "lib/$abi/$UNITY_NAME"
            val apk = apks.firstOrNull { hasEntry(it, unity) } ?: continue
            val prefix = "lib/$abi/"
            val others = apks.flatMap { entryNames(it, prefix) }
            if (others.any { it.endsWith("/$LIBRARY_NAME") || it.substringAfterLast('/').startsWith("libmono") }) return null
            return LibraryLocation(abi, unity, apk, UNITY_NAME, reason, entrySize(apk, unity))
        }
        return null
    }

    private fun entryNames(apk: String, prefix: String): List<String> = runCatching {
        ZipFile(apk).use { zip -> zip.entries().asSequence().map { it.name }.filter { it.startsWith(prefix) }.toList() }
    }.getOrDefault(emptyList())

    /**
     * Metadata produzido a partir da propria biblioteca (convertido ou recortado):
     * vai para o cache uma vez e fica mapeado fora do heap. O nome leva o tamanho e
     * a data da biblioteca, entao uma atualizacao do jogo gera de novo.
     */
    fun openDerivedMetadata(
        target: Il2CppTarget,
        cacheDir: File,
        kind: String,
        onLog: (String) -> Unit,
        produce: (File) -> Unit
    ): ByteSource {
        val family = "${target.packageName}-meta-"
        val origin = File(target.librarySource.ifEmpty { target.libraryPath })
        val name = family + stamp(origin) + "-$kind-" + METADATA_NAME
        val staged = stage(cacheDir, family, name, onLog, produce)
        return mapPrivate(staged, onLog)
    }

    /** Tamanho e versao do metadata solto, lendo so os 8 primeiros bytes. */
    private fun peekMetadata(apk: String, entry: String): Pair<Long, Int> = runCatching {
        ZipFile(apk).use { zip ->
            val found = zip.getEntry(entry) ?: return@use 0L to 0
            val head = ByteArray(8)
            val read = zip.getInputStream(found).use { input -> input.readNBytesCompat(head) }
            var version = 0
            if (read == 8) {
                // Em claro ou com XOR de um byte (o Metadata desfaz os dois).
                val key = (head[0].toInt() xor 0xAF) and 0xFF
                val magicOk = ((head[1].toInt() xor key) and 0xFF) == 0x1B &&
                    ((head[2].toInt() xor key) and 0xFF) == 0xB1 &&
                    ((head[3].toInt() xor key) and 0xFF) == 0xFA
                if (magicOk) {
                    for (i in 0 until 4) version = version or (((head[4 + i].toInt() xor key) and 0xFF) shl (8 * i))
                    if (version !in 1..99) version = 0
                }
            }
            found.size.coerceAtLeast(0L) to version
        }
    }.getOrDefault(0L to 0)

    private fun java.io.InputStream.readNBytesCompat(into: ByteArray): Int {
        var total = 0
        while (total < into.size) {
            val n = read(into, total, into.size - total)
            if (n <= 0) break
            total += n
        }
        return total
    }

    private fun entrySize(apk: String, entry: String): Long =
        if (apk.isEmpty()) 0L
        else runCatching { ZipFile(apk).use { it.getEntry(entry)?.size ?: 0L } }.getOrDefault(0L).coerceAtLeast(0L)

    private fun hasEntry(apk: String, entry: String): Boolean =
        runCatching { ZipFile(apk).use { it.getEntry(entry) != null } }.getOrDefault(false)

    /**
     * Opens the library as an off-heap, writable [ByteSource].
     *
     * A copy-on-write mapping needs a file we may open for writing, and the files
     * under nativeLibraryDir belong to `system`, so the library is staged into our
     * own cache first. That costs disk and one kernel-side copy and keeps the heap
     * cost at zero, which is the whole point: a 247 MB library does not fit in a
     * 512 MB Dalvik heap alongside a 61 MB metadata and the object graph.
     *
     * The staged name carries the size and timestamp of the original (or of the
     * APK it comes out of), so a rerun reuses it instead of copying again, and a
     * game update never reuses a stale copy.
     */
    fun openLibrary(target: Il2CppTarget, cacheDir: File, onLog: (String) -> Unit): ByteSource {
        // Arquivo escolhido pelo usuario ja e nosso (filesDir): mapeia direto, sem copiar de novo.
        if (target.manual) return mapPrivate(File(target.libraryPath), onLog)
        val family = "${target.packageName}-lib-"
        val staged = if (target.librarySource.isEmpty()) {
            val origin = File(target.libraryPath)
            stage(cacheDir, family, family + stamp(origin) + "-" + origin.name, onLog) { destination ->
                copyFile(origin, destination)
            }
        } else {
            val apk = File(target.librarySource)
            val name = family + stamp(apk) + "-" + File(target.libraryPath).name
            stage(cacheDir, family, name, onLog) { destination ->
                extractEntry(target.librarySource, target.libraryPath, destination)
            }
        }
        return mapPrivate(staged, onLog)
    }

    /** Opens the metadata the same way; it always has to come out of the APK. */
    fun openMetadata(target: Il2CppTarget, cacheDir: File, onLog: (String) -> Unit): ByteSource {
        if (target.metadataEmbedded) return openEmbeddedMetadata(target, cacheDir, onLog)
        if (target.manual) return mapPrivate(File(target.metadataSource), onLog)
        val family = "${target.packageName}-meta-"
        val name = family + stamp(File(target.metadataSource)) + "-" + METADATA_NAME
        val staged = stage(cacheDir, family, name, onLog) { destination ->
            extractEntry(target.metadataSource, target.metadataEntry, destination)
        }
        return mapPrivate(staged, onLog)
    }

    /**
     * Recorta o metadata de dentro do libunity.so para um arquivo proprio no cache.
     * O libunity.so so e copiado quando vem de dentro do APK, e essa copia some
     * assim que o recorte fica pronto.
     */
    private fun openEmbeddedMetadata(target: Il2CppTarget, cacheDir: File, onLog: (String) -> Unit): ByteSource {
        val family = "${target.packageName}-meta-"
        val origin = File(target.metadataSource)
        val name = family + stamp(origin) + "-embedded-" + METADATA_NAME
        val staged = stage(cacheDir, family, name, onLog) { destination ->
            val fromApk = target.metadataEntry.isNotEmpty()
            val host = if (fromApk) File(destination.parentFile, "${destination.name}.unity") else origin
            try {
                if (fromApk) extractEntry(target.metadataSource, target.metadataEntry, host)
                onLog("  procurando o metadata dentro de ${host.name.substringAfterLast('-')} (${host.length()} bytes)")
                val found = MappedByteSource.readOnly(host).use { EmbeddedMetadata.find(it) }
                    ?: throw IllegalStateException(
                        "nenhum global-metadata.dat em claro (nem com XOR de 1 byte) dentro de $UNITY_NAME: " +
                            "provavelmente esta cifrado; manda o $UNITY_NAME para analisar"
                    )
                onLog(
                    "  metadata v${found.version} embutido em +0x${found.offset.toString(16)}, ${found.length} bytes" +
                        (if (found.xorKey != 0) ", XOR 0x${found.xorKey.toString(16)}" else "") +
                        (if (found.alternatives > 0) " (mais ${found.alternatives} candidatos menores ignorados)" else "")
                )
                copyRange(host, found.offset, found.length, destination)
            } finally {
                if (fromApk) host.delete()
            }
        }
        return mapPrivate(staged, onLog)
    }

    private fun copyRange(from: File, offset: Long, length: Long, to: File) {
        from.inputStream().use { input ->
            to.outputStream().use { output ->
                val src = input.channel
                val dst = output.channel
                var moved = 0L
                while (moved < length) {
                    val step = src.transferTo(offset + moved, length - moved, dst)
                    if (step <= 0L) break
                    moved += step
                }
                check(moved == length) { "recorte do metadata parou em $moved de $length bytes" }
            }
        }
    }

    /** Bytes currently held by staged copies, for the UI. */
    fun stagedBytes(cacheDir: File): Long =
        stageDir(cacheDir).listFiles()?.sumOf { it.length() } ?: 0L

    fun clearStage(cacheDir: File) {
        stageDir(cacheDir).listFiles()?.forEach { it.delete() }
    }

    private fun stageDir(cacheDir: File): File = File(cacheDir, "stage").apply { mkdirs() }

    private fun stamp(origin: File): String = "${origin.length()}-${origin.lastModified()}"

    /**
     * Copies into the stage dir under [name], reusing an existing copy. Only older
     * copies of the same [family] (same package, same kind) are deleted: deleting
     * everything else made staging the metadata throw away the staged library and
     * vice versa, so the cache never hit.
     */
    private fun stage(
        cacheDir: File,
        family: String,
        name: String,
        onLog: (String) -> Unit,
        write: (File) -> Unit
    ): File {
        val dir = stageDir(cacheDir)
        val target = File(dir, name)
        if (target.isFile && target.length() > 0L) {
            onLog("  reaproveitando ${target.name} (${target.length()} bytes) do cache")
            return target
        }
        dir.listFiles()?.forEach { if (it.name.startsWith(family) && it.name != name) it.delete() }
        val partial = File(dir, "$name.part")
        partial.delete()
        val started = System.currentTimeMillis()
        write(partial)
        require(partial.renameTo(target)) { "nao deu para renomear ${partial.name}" }
        val seconds = (System.currentTimeMillis() - started) / 1000.0
        onLog("  preparou ${target.name}  ${target.length()} bytes  ${"%.1f".format(seconds)}s")
        return target
    }

    private fun mapPrivate(file: File, onLog: (String) -> Unit): ByteSource {
        val source = MappedByteSource.privateMap(file)
        onLog("  ${source.describe} (fora do heap)")
        return source
    }

    /** Kernel-side copy: nothing passes through the heap. */
    private fun copyFile(from: File, to: File) {
        from.inputStream().use { input ->
            to.outputStream().use { output ->
                val src = input.channel
                val dst = output.channel
                val total = src.size()
                var moved = 0L
                while (moved < total) {
                    val step = dst.transferFrom(src, moved, total - moved)
                    if (step <= 0L) break
                    moved += step
                }
                // Uma copia curta viraria um mapeamento truncado lido como se fosse inteiro.
                check(moved == total) { "copia de ${from.name} parou em $moved de $total bytes" }
            }
        }
    }

    private fun extractEntry(apk: String, entry: String, to: File) {
        ZipFile(apk).use { zip ->
            val found = zip.getEntry(entry) ?: throw IllegalStateException("$entry ausente em $apk")
            zip.getInputStream(found).use { input ->
                to.outputStream().buffered(COPY_BUFFER).use { output ->
                    input.copyTo(output, COPY_BUFFER)
                }
            }
        }
    }
}
