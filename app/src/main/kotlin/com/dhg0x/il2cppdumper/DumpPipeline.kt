package com.dhg0x.il2cppdumper

import com.dhg0x.il2cpp.elf.ElfImage
import com.dhg0x.il2cpp.elf.UnreliableRanges
import com.dhg0x.il2cpp.il2cpp.BinaryDialect
import com.dhg0x.il2cpp.il2cpp.Il2CppBinary
import com.dhg0x.il2cpp.il2cpp.Il2CppExecutor
import com.dhg0x.il2cpp.index.DumpIndex
import com.dhg0x.il2cpp.scripts.AnalysisScripts
import com.dhg0x.il2cpp.io.ByteSource
import com.dhg0x.il2cpp.metadata.EmbeddedMetadata
import com.dhg0x.il2cpp.metadata.Metadata
import com.dhg0x.il2cpp.standoff.StandoffBinary
import com.dhg0x.il2cpp.standoff.StandoffDiagnostics
import com.dhg0x.il2cpp.standoff.StandoffMetadata
import com.dhg0x.il2cpp.standoff.StandoffProfile
import com.dhg0x.il2cpp.standoff.StandoffSolver
import com.dhg0x.il2cpp.unreal.UnrealImage
import com.dhg0x.il2cpp.unreal.UnrealReflection
import com.dhg0x.il2cpp.unreal.UnrealSdkWriter
import com.dhg0x.il2cpp.output.DumpOptions
import com.dhg0x.il2cpp.output.DummyDllWriter
import com.dhg0x.il2cpp.output.DumpWriter
import com.dhg0x.il2cpp.output.HeaderWriter
import com.dhg0x.il2cpp.output.ScriptWriter
import com.dhg0x.il2cpp.protector.SourceProtector
import java.io.BufferedWriter
import java.io.File
import java.io.FilterOutputStream
import java.io.OutputStream
import java.io.OutputStreamWriter

/** Quais arquivos gerar. */
data class DumpOutputs(
    val dumpCs: Boolean = true,
    val script: Boolean = true,
    val header: Boolean = true,
    val dummyDll: Boolean = true,
    /** Menos RAM: sem cache de strings e caches soltos entre as saidas (mais lento). */
    val lowMemory: Boolean = false
)

/**
 * O que ficou carregado depois do dump, para as ferramentas de analise. Segura os
 * dois mapeamentos e o grafo do metadata; feche quando a tela de analise sair.
 */
class DumpSession(
    val target: Il2CppTarget,
    val outputDir: File,
    val elf: ElfImage,
    val metadata: Metadata,
    val binary: Il2CppBinary,
    val executor: Il2CppExecutor,
    private val sources: List<ByteSource?>
) : java.io.Closeable {
    override fun close() {
        for (source in sources) runCatching { source?.close() }
    }
}

object DumpPipeline {

    private const val BUFFER = 1 shl 20

    fun run(
        target: Il2CppTarget,
        outputDir: File,
        cacheDir: File,
        onStage: (String) -> Unit,
        onLog: (String) -> Unit,
        dummyDllAttributes: ByteArray? = null,
        /** Lanca se o usuario cancelou; chamado entre etapas e a cada ~1 MB escrito. */
        checkCancelled: () -> Unit = {},
        outputs: DumpOutputs = DumpOutputs(),
        /**
         * true: devolve a sessao aberta (ELF, metadata, binario) para a analise de
         * codigo usar sem carregar tudo de novo; quem recebe tem que fechar.
         */
        keepSession: Boolean = false,
        /** Onde guardar o indice de cada versao para comparar com a proxima; null = nao guardar. */
        historyDir: File? = null,
        /** Perfil do Standoff importado pelo usuario (JSON), tentado antes do embutido. */
        standoffProfile: File? = null,
        /** Perfis baixados do repositorio e os deduzidos em dumps anteriores. */
        profilesDir: File? = null
    ): DumpSession? {
        outputDir.mkdirs()
        val meter = MemoryMeter()
        // Amostra o heap a cada checagem (entre etapas e a cada bloco escrito), para o
        // pico da etapa sair certo no log.
        val check: () -> Unit = { meter.sample(); checkCancelled() }
        var current = ""
        val stage: (String) -> Unit = { name ->
            check()
            if (current.isNotEmpty()) onLog("  [mem] $current: ${meter.report()}")
            current = name
            onStage(name)
        }
        onLog("[mem] inicio: ${meter.report()}")
        val started = System.currentTimeMillis()
        var library: ByteSource? = null
        var metadataSource: ByteSource? = null
        var kept: DumpSession? = null
        try {
            stage("Preparando a biblioteca")
            onLog("${if (target.isUnreal) "lib Unreal" else "host IL2CPP"}: ${target.libraryName} - ${target.libraryReason}")
            library = ApkSource.openLibrary(target, cacheDir, onLog)
            onLog("${target.libraryName}  ${library.size} bytes  ${target.abi}")

            if (target.isUnreal) {
                dumpUnreal(target, library, outputDir, stage, onLog, check)
                indexAndCompare(outputDir, "SDK.h", target, historyDir, stage, onLog)
                onLog("Total ${(System.currentTimeMillis() - started) / 1000}s")
                onLog(outputDir.absolutePath)
                stage("Concluido")
                return null
            }

            stage("Desempacotando")
            val unpack = SourceProtector.unpack(library)
            if (unpack.detected) {
                if (unpack.report.isNotEmpty()) onLog(unpack.report)
                onLog(
                    "  so o prefixo ate o fim da secao foi para o heap " +
                        "(${unpack.stagedBytes} de ${library.size} bytes)"
                )
            } else {
                onLog("Nenhum protector detectado")
            }

            stage("Lendo o ELF")
            val elf = if (target.dumpBase != 0L) {
                onLog("lib dumpada da memoria, base 0x${target.dumpBase.toString(16)} (sem aplicar relocacoes)")
                ElfImage.parseDump(library, target.dumpBase)
            } else {
                ElfImage.parse(library)
            }
            // Toda secao cujo CRC32 nao fechou continua cifrada. As janelas dela
            // ficam marcadas para que qualquer leitura de lá seja recusada em vez de
            // emitida como se fosse dado real.
            if (unpack.unrecovered.isNotEmpty()) {
                elf.unreliable = UnreliableRanges.union(
                    unpack.unrecovered.map { section ->
                        UnreliableRanges.protectorWindows(
                            section.start,
                            section.endExclusive,
                            "secao ${section.name} nao recuperada: ${section.note}"
                        )
                    }
                )
                for (section in unpack.unrecovered) onLog("  AINDA CIFRADA: $section")
                onLog(
                    "  ${elf.unreliable.regions.size} janelas continuam cifradas; " +
                        "dados lidos delas serao recusados em vez de emitidos errados"
                )
            }
            elf.applyRelocations()
            elf.relocationErrors.forEach { onLog("  AVISO: $it") }
            onLog("ELF ${if (elf.is64) 64 else 32} bits, ${elf.segments.size} segmentos")
            if (elf.relocationFormat.isNotEmpty()) {
                onLog(
                    "relocacoes ${elf.relocationFormat}: ${elf.relocationsApplied} aplicadas" +
                        if (elf.relocationsUnsupported > 0) {
                            ", ${elf.relocationsUnsupported} de tipo nao suportado"
                        } else {
                            ""
                        }
                )
            }

            stage("Lendo o metadata")
            var standoff = false
            metadataSource = if (target.il2cppMerged) {
                val merged = openMergedMetadata(target, library, elf, cacheDir, outputDir, standoffProfile, profilesDir, onLog, check)
                standoff = merged.second
                merged.first
            } else {
                ApkSource.openMetadata(target, cacheDir, onLog)
            }
            val metadata = runCatching { Metadata(metadataSource) }.getOrElse { error ->
                val magic = if (metadataSource.size >= 4) metadataSource.uint32At(0L) else 0L
                if (magic != SANITY) {
                    throw IllegalStateException(
                        "global-metadata.dat esta criptografado ou nao e IL2CPP " +
                            "(magic 0x${magic.toString(16)}). Este jogo nao da pra dumpar so do APK."
                    )
                }
                throw error
            }
            onLog("metadata v${metadata.version}, ${metadata.typeDefs.size} tipos, ${metadata.methodDefs.size} metodos")
            if (target.metadataEmbedded) {
                // Recortado do libunity.so: fica salvo solto, ja sem o XOR se havia.
                val carved = File(outputDir, "global-metadata.dat")
                saveSource(metadataSource, carved, check)
                onLog("metadata recortado salvo em ${carved.name} (${carved.length()} bytes)")
            }
            val layout = metadata.methodDefLayout
            if (!layout.isStandard) {
                onLog("Il2CppMethodDefinition ${layout.stride} bytes, ${layout.padSize} extra em +0x${layout.padOffset.toString(16)}")
            }

            stage("Localizando as registrations")
            val manualRegistrations = target.codeRegistration != 0L && target.metadataRegistration != 0L
            if (manualRegistrations) {
                onLog("registrations informadas: code 0x${target.codeRegistration.toString(16)}, metadata 0x${target.metadataRegistration.toString(16)}")
            }
            val binary = if (standoff) {
                val (code, meta) = if (manualRegistrations) {
                    target.codeRegistration to target.metadataRegistration
                } else {
                    StandoffBinary.locateRegistrations(elf, metadata) { onLog("  $it") }
                }
                Il2CppBinary.load(elf, metadata, code, meta, StandoffBinary)
            } else if (manualRegistrations) {
                Il2CppBinary.load(elf, metadata, target.codeRegistration, target.metadataRegistration)
            } else {
                Il2CppBinary.load(elf, metadata)
            }
            if (binary.dialect != BinaryDialect.Standard) onLog("structs do binario no layout: ${binary.dialect.name}")
            onLog("CodeRegistration 0x${binary.codeRegistrationAddress.toString(16)}")
            onLog("MetadataRegistration 0x${binary.metadataRegistrationAddress.toString(16)}")
            binary.integrity.lines().forEach(onLog)
            val executor = Il2CppExecutor(metadata, binary)
            if (outputs.lowMemory) {
                metadata.cacheStrings = false
                onLog("modo pouca memoria: sem cache de strings, caches soltos entre as saidas")
            }
            // Entre uma saida e outra: no modo pouca memoria, solta os caches e coleta.
            val between: () -> Unit = {
                if (outputs.lowMemory) {
                    executor.trimCaches()
                    System.gc()
                }
            }

            if (outputs.dumpCs) {
                write(outputDir, "dump.cs", stage, onLog, check) { DumpWriter(executor, DumpOptions()).write(it) }
                between()
            }
            if (outputs.script) {
                write(outputDir, "script.json", stage, onLog, check) { ScriptWriter(executor).writeScript(it) }
                write(outputDir, "stringliteral.json", stage, onLog, check) {
                    ScriptWriter(executor).writeStringLiterals(it)
                }
            }
            if (outputs.script) {
                writeScripts(outputDir, target, onLog)
                between()
            }
            if (outputs.header) {
                write(outputDir, "il2cpp.h", stage, onLog, check) { HeaderWriter(executor).write(it) }
                between()
            }
            if (outputs.dumpCs) indexAndCompare(outputDir, "dump.cs", target, historyDir, stage, onLog)
            if (outputs.dummyDll) {
                writeDummyDll(outputDir, executor, dummyDllAttributes, stage, onLog, check)
            }

            onLog("Total ${(System.currentTimeMillis() - started) / 1000}s")
            onLog(outputDir.absolutePath)
            // Concluido antes de criar a sessao: o stage checa o cancelamento, e uma
            // excecao depois de criada a sessao deixaria os mapeamentos abertos.
            stage("Concluido")
            if (keepSession) {
                kept = DumpSession(target, outputDir, elf, metadata, binary, executor, listOf(library, metadataSource))
            }
            return kept
        } catch (noMemory: OutOfMemoryError) {
            // Os objetos da etapa que estourou ja ficaram sem referencia aqui, entao
            // montar a mensagem cabe no heap.
            throw DumpOutOfMemoryException("sem memoria em \"$current\" (${meter.brief()})")
        } finally {
            if (kept == null) {
                runCatching { library?.close() }
                runCatching { metadataSource?.close() }
            }
        }
    }

    private const val SANITY = 0xFAB11BAFL
    private const val HISTORY_KEEP = 5

    /**
     * O libunity.so tem cara de Standoff (LoadMetadataFile trocado) mesmo sem perfil
     * que valide: ha um cabecalho candidato. Ai vale o diagnostico em vez de tentar
     * o metadata em claro.
     */
    private fun looksLikeStandoff(library: ByteSource, from: Long, until: Long): Boolean {
        val probe = java.io.StringWriter()
        StandoffDiagnostics.write(library, from, until, probe)
        return "== candidato em" in probe.toString()
    }

    /** ida_script.py, ghidra_script.py e frida_hooks.js, todos lendo o script.json. */
    private fun writeScripts(outputDir: File, target: Il2CppTarget, onLog: (String) -> Unit) {
        runCatching { AnalysisScripts.writeTo(outputDir, target.libraryName) }
            .onSuccess { onLog("scripts: ${it.joinToString(", ") { file -> file.name }} (leem o script.json)") }
            .onFailure { onLog("  AVISO: scripts nao gerados: ${it.message ?: it}") }
    }

    /**
     * Indice do dump (index.tsv, para o visualizador) e comparacao com o dump
     * anterior do mesmo jogo (diff.txt). O historico guarda as ultimas versoes.
     */
    private fun indexAndCompare(
        outputDir: File,
        sourceName: String,
        target: Il2CppTarget,
        historyDir: File?,
        stage: (String) -> Unit,
        onLog: (String) -> Unit
    ) {
        val source = File(outputDir, sourceName)
        if (!source.isFile) return
        stage("Indexando")
        val index = File(outputDir, INDEX_NAME)
        val entries = runCatching { DumpIndex.build(source, index) }.getOrElse {
            onLog("  AVISO: indice nao gerado: ${it.message ?: it}")
            return
        }
        onLog("$INDEX_NAME  $entries entradas")
        if (historyDir == null) return
        historyDir.mkdirs()
        val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.ROOT).format(java.util.Date())
        val version = versionTag(target)
        val previous = historyDir.listFiles { f -> f.name.endsWith(".tsv") }?.maxByOrNull { it.lastModified() }
        val snapshot = File(historyDir, "${version}_$stamp.tsv")
        index.copyTo(snapshot, overwrite = true)
        if (previous != null) {
            val diffFile = File(outputDir, DIFF_NAME)
            val summary = diffFile.bufferedWriter().use { out ->
                DumpIndex.diff(previous, snapshot, out, previous.nameWithoutExtension, snapshot.nameWithoutExtension)
            }
            onLog("comparado com ${previous.nameWithoutExtension}: $summary (${diffFile.name})")
        } else {
            File(outputDir, DIFF_NAME).delete()
            onLog("primeiro dump guardado no historico; o proximo vai ser comparado com este")
        }
        historyDir.listFiles { f -> f.name.endsWith(".tsv") }?.sortedByDescending { it.lastModified() }
            ?.drop(HISTORY_KEEP)?.forEach { it.delete() }
    }

    const val INDEX_NAME = "index.tsv"
    const val DIFF_NAME = "diff.txt"

    fun historyDirFor(filesDir: File, target: Il2CppTarget) = File(filesDir, "historico/${target.packageName}")

    private fun versionTag(target: Il2CppTarget) = target.versionName.ifEmpty { "sem-versao" }.filter { it.isLetterOrDigit() || it in "._-" }

    /**
     * true se o jogo ja foi dumpado e a versao instalada mudou desde entao: as
     * offsets provavelmente mudaram e um dump novo sai com o diff contra o anterior.
     */
    fun updatedSinceLastDump(filesDir: File, target: Il2CppTarget): Boolean {
        val last = historyDirFor(filesDir, target).listFiles { f -> f.name.endsWith(".tsv") }
            ?.maxByOrNull { it.lastModified() } ?: return false
        return last.nameWithoutExtension.substringBeforeLast('_') != versionTag(target)
    }

    /**
     * Unreal Engine 4.22+: le as tabelas de reflexao que o UnrealHeaderTool deixa
     * no libUE4.so (classes, structs, enums, propriedades com offset e funcoes
     * nativas) e escreve SDK.h. Nao precisa do jogo rodando.
     */
    private fun dumpUnreal(
        target: Il2CppTarget,
        library: ByteSource,
        outputDir: File,
        stage: (String) -> Unit,
        onLog: (String) -> Unit,
        check: () -> Unit
    ) {
        stage("Lendo o ELF")
        val elf = if (target.dumpBase != 0L) ElfImage.parseDump(library, target.dumpBase) else ElfImage.parse(library)
        elf.applyRelocations()
        elf.relocationErrors.forEach { onLog("  AVISO: $it") }
        onLog("ELF ${if (elf.is64) 64 else 32} bits, relocacoes ${elf.relocationFormat.ifEmpty { "RELA" }}")
        if (!elf.is64) onLog("  AVISO: so arm64 foi conferido; uma lib de 32 bits provavelmente nao vai sair")
        val image = UnrealImage(elf)
        val version = UnrealReflection.engineVersion(image, library)
        onLog("Unreal Engine ${version ?: "(versao nao achada)"}")
        UnrealReflection.support(version)?.let { onLog("  AVISO: $it") }

        stage("Lendo a reflexao")
        val reflection = UnrealReflection.read(image, check)
        reflection.notes.forEach { onLog("  $it") }
        if (reflection.types.isEmpty()) {
            throw IllegalStateException(
                "nenhuma tabela de reflexao achada no Unreal ${version ?: "?"} (layout diferente do 4.22 ou lib protegida). " +
                    "Mande o ${target.libraryName} para adicionar esta versao."
            )
        }
        val classes = reflection.types.count { it.kind == UnrealReflection.Kind.CLASS }
        if (classes < 50) onLog("  AVISO: so $classes classes; o layout desta versao provavelmente nao bate com o 4.22")
        val packages = reflection.types.groupBy { it.packageName }
        val game = packages.keys.filter { it.startsWith("/Script/") }
            .maxByOrNull { pkg -> packages.getValue(pkg).count { it.kind == UnrealReflection.Kind.CLASS && it.superName in GAME_BASES } }
        game?.let { onLog("  pacote do jogo provavel: $it (${packages.getValue(it).size} tipos)") }

        write(outputDir, "SDK.h", stage, onLog, check) { UnrealSdkWriter(reflection, version).write(it) }
        write(outputDir, "script.json", stage, onLog, check) { AnalysisScripts.writeUnrealScriptJson(reflection, it) }
        writeScripts(outputDir, target, onLog)
    }

    /** Classes base que um jogo costuma estender; ajuda a apontar o pacote do jogo no log. */
    private val GAME_BASES = setOf("ACharacter", "APawn", "AGameModeBase", "AGameMode", "APlayerController", "AActor")

    /**
     * Metadata de um jogo sem libil2cpp.so: esta dentro do libunity.so. Primeiro o
     * formato embaralhado do Standoff 2 (convertido para v31); se nao for ele, um
     * global-metadata.dat em claro embutido. O resultado vai para o cache, entao a
     * conversao so roda na primeira vez. Devolve a fonte e se e do Standoff.
     */
    private fun openMergedMetadata(
        target: Il2CppTarget,
        library: ByteSource,
        elf: ElfImage,
        cacheDir: File,
        outputDir: File,
        profileFile: File?,
        profilesDir: File?,
        onLog: (String) -> Unit,
        check: () -> Unit
    ): Pair<ByteSource, Boolean> {
        val rodata = elf.sectionNamed(".rodata")
        val from = rodata?.offset ?: 0L
        val until = rodata?.let { it.offset + it.size } ?: library.size
        val imported = profileFile?.takeIf { it.isFile }?.let { file ->
            runCatching { StandoffProfile.fromJson(file.readText()) }
                .onFailure { onLog("  AVISO: perfil ${file.name} invalido: ${it.message}") }
                .getOrNull()
        }
        var profile = StandoffProfile.DEFAULT
        var base = -1L
        // Importado pelo usuario, depois os salvos (baixados ou deduzidos antes), depois o embutido.
        val known = listOfNotNull(imported) + StandoffProfiles.saved(profilesDir) + StandoffProfile.DEFAULT
        for (candidate in known) {
            base = StandoffMetadata.locate(library, from, until, check, candidate)
            if (base >= 0L) { profile = candidate; break }
        }
        if (base < 0L && looksLikeStandoff(library, from, until)) {
            // O jogo atualizou e reembaralhou: deduz o layout direto dos dados.
            onLog("nenhum perfil conhecido serviu (${known.size} testados); deduzindo o layout do metadata dos dados")
            val solved = StandoffSolver.find(library, from, until, check) { onLog("  $it") }
            if (solved != null) {
                base = solved.base
                profile = solved.profile
                onLog("  layout deduzido e conferido em +0x${base.toString(16)}")
                StandoffProfiles.learn(profilesDir, profile)?.let { onLog("  perfil guardado para os proximos dumps: ${it.name}") }
            }
        }
        if (base < 0L && looksLikeStandoff(library, from, until)) {
            val report = File(outputDir, "standoff_diagnostico.txt")
            report.bufferedWriter().use { StandoffDiagnostics.write(library, from, until, it) }
            throw IllegalStateException(
                "o layout do metadata do Standoff mudou (atualizacao do jogo?): nenhum perfil validou. " +
                    "Mande ${report.name} (na pasta de saida) para montar o perfil novo."
            )
        }
        if (base >= 0L) {
            onLog("metadata do Standoff 2 em +0x${base.toString(16)} do ${target.libraryName} (perfil ${profile.name})")
            runCatching { File(outputDir, "standoff_profile.json").writeText(profile.toJson()) }
            val source = ApkSource.openDerivedMetadata(target, cacheDir, "standoff-${profile.name}", onLog) { destination ->
                val converted = StandoffMetadata.convert(library, base, check, profile)
                converted.notes.forEach { onLog("  $it") }
                onLog("  convertido para v31 padrao: ${converted.metadata.size} bytes")
                destination.writeBytes(converted.metadata)
            }
            return source to true
        }
        onLog("procurando um global-metadata.dat em claro dentro do ${target.libraryName}")
        val found = EmbeddedMetadata.find(library, check)
            ?: throw IllegalStateException(
                "metadata nao achado dentro do ${target.libraryName}: nem no formato do Standoff 2 nem em claro"
            )
        onLog("  metadata v${found.version} em +0x${found.offset.toString(16)}, ${found.length} bytes")
        val source = ApkSource.openDerivedMetadata(target, cacheDir, "embedded", onLog) { destination ->
            val chunk = ByteArray(BUFFER)
            destination.outputStream().use { out ->
                var at = 0L
                while (at < found.length) {
                    check()
                    val length = minOf(chunk.size.toLong(), found.length - at).toInt()
                    library.copyOut(found.offset + at, chunk, 0, length)
                    out.write(chunk, 0, length)
                    at += length
                }
            }
        }
        return source to false
    }

    private fun saveSource(source: ByteSource, file: File, check: () -> Unit) {
        val chunk = ByteArray(BUFFER)
        file.outputStream().use { out ->
            var at = 0L
            while (at < source.size) {
                check()
                val length = minOf(chunk.size.toLong(), source.size - at).toInt()
                source.copyOut(at, chunk, 0, length)
                out.write(chunk, 0, length)
                at += length
            }
        }
    }

    /**
     * Grava os assemblies do DummyDll. Eles saem um de cada vez porque o
     * Assembly-CSharp de um jogo grande sozinho passa de 80 MB.
     *
     * O Il2CppDummyDll.dll nao e gerado: ele so define os cinco atributos que
     * os outros assemblies referenciam e vai junto como asset, exatamente o
     * mesmo arquivo que o dumper de PC usa.
     */
    private fun writeDummyDll(
        outputDir: File,
        executor: Il2CppExecutor,
        attributes: ByteArray?,
        onStage: (String) -> Unit,
        onLog: (String) -> Unit,
        checkCancelled: () -> Unit
    ) {
        onStage("Gerando DummyDll")
        val started = System.currentTimeMillis()
        val dir = File(outputDir, "DummyDll")
        dir.deleteRecursively()
        dir.mkdirs()
        attributes?.let { File(dir, "Il2CppDummyDll.dll").writeBytes(it) }

        val writer = DummyDllWriter(executor)
        var total = 0L
        var count = 0
        val used = HashSet<String>()
        val files = HashMap<String, File>()
        writer.writeAssemblies(
            open = { name ->
                checkCancelled()
                val file = File(dir, safeFileName(name, used))
                files[name] = file
                count++
                CancellableOutputStream(file.outputStream(), checkCancelled)
            },
            discard = { name ->
                files[name]?.delete()
                count--
            }
        )
        total = files.values.sumOf { if (it.isFile) it.length() else 0L }
        val seconds = (System.currentTimeMillis() - started) / 1000.0
        onLog("DummyDll  $count assemblies  $total bytes  ${"%.1f".format(seconds)}s")
        if (writer.skippedAssemblies.isNotEmpty()) {
            onLog("  sem memoria para: ${writer.skippedAssemblies.joinToString(", ")}")
        }
        if (writer.outOfRangeGenericParams > 0) {
            onLog("  ${writer.outOfRangeGenericParams} genericos fora de alcance viraram object")
        }
    }

    private fun write(
        outputDir: File,
        name: String,
        onStage: (String) -> Unit,
        onLog: (String) -> Unit,
        checkCancelled: () -> Unit,
        body: (BufferedWriter) -> Unit
    ) {
        onStage("Gerando $name")
        val started = System.currentTimeMillis()
        val target = File(outputDir, name)
        target.outputStream().use { file ->
            // O BufferedWriter descarrega de 1 MB em 1 MB, entao o cancelamento e
            // checado no meio de um dump.cs de 80 MB e nao so no fim dele.
            val stream = CancellableOutputStream(file, checkCancelled)
            BufferedWriter(OutputStreamWriter(stream, Charsets.UTF_8), BUFFER).use(body)
        }
        val seconds = (System.currentTimeMillis() - started) / 1000.0
        onLog("$name  ${target.length()} bytes  ${"%.1f".format(seconds)}s")
    }

    /**
     * O nome do assembly vem do global-metadata.dat do jogo, que e entrada nao
     * confiavel: so o nome base vale (nada de "../"), e nomes repetidos ganham sufixo
     * em vez de sobrescrever um ao outro.
     */
    private fun safeFileName(name: String, used: MutableSet<String>): String {
        var base = name.substringAfterLast('/').substringAfterLast('\\')
            .filter { it >= ' ' && it !in "<>:\"|?*" }
            .trim().trimStart('.')
        if (base.isEmpty()) base = "assembly.dll"
        var candidate = base
        var n = 1
        while (!used.add(candidate.lowercase())) {
            candidate = base.substringBeforeLast('.') + "_" + n++ + "." + base.substringAfterLast('.', "dll")
        }
        return candidate
    }
}

/** Chama [check] antes de cada bloco escrito; [check] lanca para cancelar. */
private class CancellableOutputStream(out: OutputStream, private val check: () -> Unit) : FilterOutputStream(out) {
    override fun write(b: ByteArray, off: Int, len: Int) {
        check()
        out.write(b, off, len)
    }

    override fun write(b: Int) {
        out.write(b)
    }
}
