package com.dhg0x.il2cppdumper

import android.app.Application
import android.net.Uri
import android.util.Log
import com.dhg0x.il2cpp.arm64.AnalyzerOpenResult
import com.dhg0x.il2cpp.arm64.CodeSite
import com.dhg0x.il2cpp.arm64.ListingWriter
import com.dhg0x.il2cpp.arm64.MethodAnalyzer
import com.dhg0x.il2cpp.arm64.MethodRef
import com.dhg0x.il2cpp.arm64.StringReference
import com.dhg0x.il2cpp.unity.AssetInventory
import com.dhg0x.il2cpp.unity.Il2CppScriptResolver
import com.dhg0x.il2cpp.unity.UnityAssetExtractor
import java.util.Locale
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import com.dhg0x.il2cpp.index.DumpIndex
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

data class DumperState(
    val scanning: Boolean = false,
    val running: Boolean = false,
    val targets: List<Il2CppTarget> = emptyList(),
    /** Pacotes que mudaram de versao desde o ultimo dump. */
    val updated: Set<String> = emptySet(),
    val selected: Il2CppTarget? = null,
    val stage: String = "",
    val log: List<String> = emptyList(),
    val outputDir: String = "",
    /** true entre o pedido de cancelamento e o dump realmente parar. */
    val cancelling: Boolean = false,
    val scanError: String = "",
    val outputs: DumpOutputs = DumpOutputs(),
    /**
     * Dumpa no processo ":dump". Se a memoria acabar morre so ele e a tela mostra
     * o motivo; desligado, o dump roda aqui e um estouro derruba o app.
     */
    val separateProcess: Boolean = true,
    /** Ha uma sessao carregada pronta para analisar. */
    val sessionReady: Boolean = false,
    /** O ultimo dump terminou sem erro. */
    val succeeded: Boolean = false,
    /** Progresso de compartilhar/salvar o resultado; vazio quando parado. */
    val exporting: String = "",
    /** Zip pronto para a tela abrir o compartilhamento; consumido com [DumperViewModel.shareHandled]. */
    val shareReady: String = ""
)

/** Uma listagem aberta na tela de analise. */
data class ListingView(
    val method: MethodRef?,
    val title: String,
    val lines: List<String>,
    val note: String
)

data class AssetsState(
    val open: Boolean = false,
    val busy: Boolean = false,
    val stage: String = "",
    val unityVersion: String = "",
    /** Classe -> quantidade de objetos no inventario. */
    val classCounts: Map<String, Int> = emptyMap(),
    val exportable: Set<String> = emptySet(),
    val selected: Set<String> = emptySet(),
    val log: List<String> = emptyList(),
    val outputDir: String = "",
    val listed: Boolean = false
)

/** Tela de explorar o ultimo dump (indice). */
data class ViewerState(
    val open: Boolean = false,
    val busy: Boolean = false,
    val status: String = "",
    val query: String = "",
    val results: List<DumpIndex.Entry> = emptyList(),
    /** Tipo aberto (lista de membros) ou null. */
    val owner: String? = null,
    val members: List<DumpIndex.Entry> = emptyList(),
    /** Linhas do diff.txt quando aberto. */
    val diff: List<String>? = null,
    val hasDiff: Boolean = false
)

/** Tela de arquivos escolhidos a mao. */
data class ManualState(
    val open: Boolean = false,
    /** Texto do que esta sendo copiado; vazio quando parado. */
    val busy: String = "",
    val library: PickedFile? = null,
    val libraryAbi: String = "",
    /** "4.22" quando a lib escolhida e Unreal Engine; vazio para IL2CPP. */
    val unrealVersion: String = "",
    val metadata: PickedFile? = null,
    val metadataVersion: Int = 0,
    val dumped: Boolean = false,
    val dumpBase: String = "",
    val codeRegistration: String = "",
    val metadataRegistration: String = "",
    /** Perfil do Standoff importado, se houver. */
    val profile: PickedFile? = null,
    val error: String = ""
)

data class AnalysisState(
    val open: Boolean = false,
    val busy: Boolean = false,
    val status: String = "",
    val error: String = "",
    val methods: List<MethodRef> = emptyList(),
    val strings: List<StringReference> = emptyList(),
    val listing: ListingView? = null,
    /** Quem chama o metodo da listagem; null enquanto nao foi pedido. */
    val callers: List<CodeSite>? = null
)

/** Atualizacao do app: release mais nova, se for mais nova que a instalada. */
data class UpdateState(
    val checking: Boolean = false,
    val available: AppUpdater.Release? = null,
    val status: String = "",
    val downloading: Boolean = false
)

class DumperViewModel(application: Application) : AndroidViewModel(application) {

    private val _update = MutableStateFlow(UpdateState())
    val update: StateFlow<UpdateState> = _update.asStateFlow()

    /** Procura uma versao nova; [manual] = o usuario pediu (mostra "ja esta atualizado"). */
    fun checkUpdate(manual: Boolean) {
        if (_update.value.checking || _update.value.downloading) return
        val app = getApplication<Application>()
        if (!manual && !AppUpdater.dueForCheck(app)) return
        _update.update { it.copy(checking = true, status = if (manual) tr("Procurando atualizacao...") else it.status) }
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { AppUpdater.latest() } }
            AppUpdater.markChecked(app)
            val release = result.getOrNull()?.takeIf { AppUpdater.isNewer(it.version, BuildConfig.VERSION_NAME) }
            _update.update {
                it.copy(
                    checking = false,
                    available = release,
                    status = when {
                        release != null -> tr("Versao %s disponivel", release.version)
                        result.isFailure && manual -> tr("Nao deu para consultar as releases: %s", result.exceptionOrNull()?.message ?: "")
                        manual -> tr("Voce ja esta na versao mais nova")
                        else -> ""
                    }
                )
            }
        }
    }

    /** Baixa a versao nova e abre o instalador. */
    fun installUpdate() {
        val release = _update.value.available ?: return
        if (_update.value.downloading) return
        val app = getApplication<Application>()
        _update.update { it.copy(downloading = true, status = tr("Baixando...")) }
        viewModelScope.launch {
            val apk = withContext(Dispatchers.IO) {
                runCatching {
                    AppUpdater.download(app, release) { p ->
                        _update.update { it.copy(status = if (p >= 0) tr("Baixando %s%%", p) else tr("Baixando...")) }
                    }
                }
            }
            apk.onSuccess { file ->
                _update.update { it.copy(downloading = false, status = tr("Abrindo o instalador")) }
                runCatching { AppUpdater.install(app, file) }.onFailure { e ->
                    _update.update { it.copy(status = tr("Nao deu para abrir o instalador: %s", e.message ?: e)) }
                }
            }.onFailure { e ->
                _update.update { it.copy(downloading = false, status = tr("Falha no download: %s", e.message ?: e)) }
            }
        }
    }

    private val _state = MutableStateFlow(DumperState())
    val state: StateFlow<DumperState> = _state.asStateFlow()

    private var job: Job? = null
    private var client: DumpClient? = null

    private val _analysis = MutableStateFlow(AnalysisState())
    val analysis: StateFlow<AnalysisState> = _analysis.asStateFlow()

    private var session: DumpSession? = null
    private var analyzer: MethodAnalyzer? = null
    private var analysisJob: Job? = null

    private val _assets = MutableStateFlow(AssetsState())
    val assets: StateFlow<AssetsState> = _assets.asStateFlow()
    private var extractor: UnityAssetExtractor? = null
    private var inventory: AssetInventory? = null
    private var assetsJob: Job? = null

    /**
     * O extrator vive entre a listagem e a exportacao (dois jobs diferentes), entao
     * o cancelamento e um sinal proprio e nao o contexto de um dos jobs.
     */
    @Volatile
    private var assetsCancelled = false

    private var scannedOnce = false

    private val _viewer = MutableStateFlow(ViewerState())
    val viewer: StateFlow<ViewerState> = _viewer.asStateFlow()
    private var viewerJob: Job? = null

    private val _manual = MutableStateFlow(ManualState())
    val manual: StateFlow<ManualState> = _manual.asStateFlow()
    private var manualJob: Job? = null

    /** Varre so na primeira vez: girar a tela nao deve reler todos os APKs. */
    fun scanIfNeeded() {
        if (!scannedOnce) scan()
    }

    fun scan() {
        if (_state.value.scanning) return
        scannedOnce = true
        _state.update { it.copy(scanning = true, scanError = "") }
        viewModelScope.launch {
            val found = runCatching { withContext(Dispatchers.IO) { ApkSource.scan(getApplication()) } }
            val filesDir = getApplication<Application>().filesDir
            val updated = withContext(Dispatchers.IO) {
                found.getOrNull().orEmpty().filter { DumpPipeline.updatedSinceLastDump(filesDir, it) }.map { it.packageName }.toSet()
            }
            _state.update {
                it.copy(
                    scanning = false,
                    targets = found.getOrDefault(it.targets),
                    updated = if (found.isSuccess) updated else it.updated,
                    scanError = found.exceptionOrNull()?.let { e -> tr("falha na varredura: %s", e.message ?: e) }.orEmpty()
                )
            }
        }
    }

    fun select(target: Il2CppTarget) = _state.update { it.copy(selected = target) }

    // ---- Explorar o dump ----

    private fun viewerFiles(): Pair<File, File>? {
        val target = _state.value.selected ?: return null
        val dir = outputDirFor(target)
        return File(dir, DumpPipeline.INDEX_NAME) to File(dir, DumpPipeline.DIFF_NAME)
    }

    fun openViewer() {
        viewModelScope.launch(Dispatchers.IO) {
            val (index, diff) = viewerFiles() ?: return@launch
            _viewer.value = ViewerState(
                open = true,
                hasDiff = diff.isFile,
                status = if (index.isFile) tr("Indice de %s. Busque por nome.", formatBytes(index.length())) else tr("Ainda nao ha dump deste jogo com indice; rode o dump primeiro.")
            )
        }
    }

    fun closeViewer() {
        viewerJob?.cancel()
        _viewer.value = ViewerState()
    }

    fun searchIndex(query: String) {
        viewerJob?.cancel()
        _viewer.update { it.copy(query = query, busy = true) }
        viewerJob = viewModelScope.launch(Dispatchers.IO) {
            val (index, _) = viewerFiles() ?: return@launch
            if (!index.isFile) { _viewer.update { it.copy(busy = false) }; return@launch }
            val context = coroutineContext
            val found = runCatching { DumpIndex.search(index, query) { context.ensureActive() } }.getOrDefault(emptyList())
            _viewer.update {
                it.copy(busy = false, results = found, status = tr("%s resultados para \"%s\"", found.size, query) + if (found.size >= 500) tr(" (primeiros 500)") else "")
            }
        }
    }

    fun openViewerType(owner: String) {
        viewerJob?.cancel()
        _viewer.update { it.copy(busy = true) }
        viewerJob = viewModelScope.launch(Dispatchers.IO) {
            val (index, _) = viewerFiles() ?: return@launch
            val members = runCatching { DumpIndex.members(index, owner) }.getOrDefault(emptyList())
            _viewer.update { it.copy(busy = false, owner = owner, members = members, status = tr("%s membros", members.size - 1)) }
        }
    }

    fun openViewerDiff() {
        viewModelScope.launch(Dispatchers.IO) {
            val (_, diff) = viewerFiles() ?: return@launch
            if (!diff.isFile) return@launch
            // Um diff enorme (troca de versao grande) fica legivel pelos primeiros milhares.
            val lines = diff.bufferedReader().useLines { it.take(5000).toList() }
            _viewer.update { it.copy(diff = lines, status = lines.getOrNull(1)?.removePrefix("// ").orEmpty()) }
        }
    }

    fun viewerBack() = _viewer.update { it.copy(owner = null, members = emptyList(), diff = null) }

    // ---- Compartilhar / salvar o resultado ----

    private var exportJob: Job? = null

    /** Compacta a pasta de saida no cache e avisa a tela para abrir o compartilhamento. */
    fun shareOutput() {
        val target = _state.value.selected ?: return
        if (exportJob?.isActive == true) return
        exportJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                val dir = outputDirFor(target)
                val shareDir = File(getApplication<Application>().cacheDir, "share").apply {
                    listFiles()?.forEach { it.delete() }
                    mkdirs()
                }
                val zip = File(shareDir, OutputExport.suggestedName(target))
                zip.outputStream().use { out ->
                    OutputExport.zip(dir, out) { p -> _state.update { it.copy(exporting = tr("Compactando %s%%", p)) } }
                }
                _state.update { it.copy(exporting = "", shareReady = zip.absolutePath) }
            } catch (error: Throwable) {
                Log.e(TAG, "compartilhar falhou", error)
                _state.update { it.copy(exporting = "") }
                appendLog("nao deu para compactar: ${error.message ?: error}")
            }
        }
    }

    fun shareHandled() = _state.update { it.copy(shareReady = "") }

    /** Grava o zip direto no arquivo que o usuario escolheu (Downloads, Drive...). */
    fun saveOutputTo(uri: Uri) {
        val target = _state.value.selected ?: return
        if (exportJob?.isActive == true) return
        exportJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                val app = getApplication<Application>()
                val out = app.contentResolver.openOutputStream(uri) ?: throw IllegalStateException("destino nao abriu")
                out.use { stream ->
                    OutputExport.zip(outputDirFor(target), stream) { p -> _state.update { it.copy(exporting = tr("Salvando %s%%", p)) } }
                }
                _state.update { it.copy(exporting = "") }
                appendLog("zip salvo")
            } catch (error: Throwable) {
                Log.e(TAG, "salvar falhou", error)
                _state.update { it.copy(exporting = "") }
                appendLog("nao deu para salvar: ${error.message ?: error}")
            }
        }
    }

    fun suggestedZipName(): String = _state.value.selected?.let(OutputExport::suggestedName) ?: "dump.zip"

    // ---- Arquivos escolhidos a mao ----

    /** Abre a tela; o que foi escolhido da ultima vez continua la. */
    fun openManual() {
        val app = getApplication<Application>()
        val library = ManualFiles.current(app, ManualFiles.LIBRARY)
        val metadata = ManualFiles.current(app, ManualFiles.METADATA)
        _manual.update {
            it.copy(
                open = true,
                error = "",
                library = library,
                libraryAbi = library?.let { file -> ManualFiles.elfAbi(file.path) }.orEmpty(),
                unrealVersion = library?.let { file -> ManualFiles.unrealVersion(file.path) }.orEmpty(),
                metadata = metadata,
                metadataVersion = metadata?.let { file -> ManualFiles.metadataVersion(file.path) } ?: 0,
                profile = ManualFiles.current(app, ManualFiles.PROFILE)
            )
        }
    }

    fun closeManual() = _manual.update { it.copy(open = false) }

    fun importLibrary(uri: Uri) = importManual(uri, ManualFiles.LIBRARY)

    fun importMetadata(uri: Uri) = importManual(uri, ManualFiles.METADATA)

    /** Perfil de layout do Standoff (JSON), para quando o jogo reembaralhar. */
    fun importProfile(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            val app = getApplication<Application>()
            try {
                val picked = ManualFiles.import(app, uri, ManualFiles.PROFILE) { }
                com.dhg0x.il2cpp.standoff.StandoffProfile.fromJson(File(picked.path).readText())
                _manual.update { it.copy(profile = picked, error = "") }
            } catch (error: Throwable) {
                ManualFiles.clear(app, ManualFiles.PROFILE)
                _manual.update { it.copy(profile = null, error = tr("perfil invalido: %s", error.message ?: error)) }
            }
        }
    }

    fun clearProfile() {
        ManualFiles.clear(getApplication(), ManualFiles.PROFILE)
        _manual.update { it.copy(profile = null) }
    }

    private fun importManual(uri: Uri, kind: String) {
        if (manualJob?.isActive == true) return
        _manual.update { it.copy(busy = tr("Copiando..."), error = "") }
        manualJob = viewModelScope.launch(Dispatchers.IO) {
            val app = getApplication<Application>()
            try {
                val picked = ManualFiles.import(app, uri, kind) { percent ->
                    _manual.update { it.copy(busy = if (percent >= 0) tr("Copiando %s%%", percent) else tr("Copiando...")) }
                }
                if (kind == ManualFiles.LIBRARY) {
                    val abi = ManualFiles.elfAbi(picked.path)
                    if (abi == null) {
                        ManualFiles.clear(app, kind)
                        _manual.update { it.copy(busy = "", library = null, error = tr("%s nao e um ELF (.so)", picked.name)) }
                        return@launch
                    }
                    _manual.update { it.copy(busy = tr("Verificando a lib...")) }
                    val unreal = ManualFiles.unrealVersion(picked.path).orEmpty()
                    _manual.update { it.copy(busy = "", library = picked, libraryAbi = abi, unrealVersion = unreal) }
                } else {
                    val version = ManualFiles.metadataVersion(picked.path)
                    _manual.update {
                        it.copy(
                            busy = "", metadata = picked, metadataVersion = version,
                            error = if (version == 0) tr("%s: cabecalho sem o magic do IL2CPP (cifrado?); da para tentar mesmo assim", picked.name) else ""
                        )
                    }
                }
            } catch (error: Throwable) {
                Log.e(TAG, "import falhou", error)
                _manual.update { it.copy(busy = "", error = error.message ?: error.toString()) }
            }
        }
    }

    fun clearManualMetadata() {
        ManualFiles.clear(getApplication(), ManualFiles.METADATA)
        _manual.update { it.copy(metadata = null, metadataVersion = 0, error = "") }
    }

    fun setManualDumped(dumped: Boolean) = _manual.update { it.copy(dumped = dumped) }
    fun setManualDumpBase(text: String) = _manual.update { it.copy(dumpBase = text) }
    fun setManualCodeRegistration(text: String) = _manual.update { it.copy(codeRegistration = text) }
    fun setManualMetadataRegistration(text: String) = _manual.update { it.copy(metadataRegistration = text) }

    /** Monta o alvo com os arquivos escolhidos e vai para a tela de dump. */
    fun confirmManual() {
        val current = _manual.value
        val library = current.library ?: return
        try {
            val base = if (current.dumped) ManualFiles.parseAddress(current.dumpBase, "Base") else 0L
            if (current.dumped && base == 0L) throw IllegalArgumentException(tr("informe o endereco base em que a lib estava carregada"))
            val code = ManualFiles.parseAddress(current.codeRegistration, "CodeRegistration")
            val meta = ManualFiles.parseAddress(current.metadataRegistration, "MetadataRegistration")
            if ((code == 0L) != (meta == 0L)) throw IllegalArgumentException(tr("informe as duas registrations ou nenhuma"))
            val unreal = current.unrealVersion.isNotEmpty()
            val metadata = if (unreal) null else current.metadata
            val id = library.name.substringBeforeLast('.').filter { it.isLetterOrDigit() || it in "._-" }.ifEmpty { "lib" }
            val target = Il2CppTarget(
                packageName = "manual.$id",
                label = library.name,
                versionName = "",
                abi = current.libraryAbi,
                libraryPath = library.path,
                librarySource = "",
                libraryName = library.name,
                libraryReason = "escolhida a mao",
                librarySize = library.size,
                metadataSource = metadata?.path ?: library.path,
                metadataEntry = "",
                metadataEmbedded = !unreal && metadata == null,
                // Sem metadata escolhido, ele e procurado dentro da propria lib.
                il2cppMerged = !unreal && metadata == null,
                engine = if (unreal) ENGINE_UNREAL else ENGINE_IL2CPP,
                metadataBytes = metadata?.size ?: 0L,
                metadataVersion = current.metadataVersion,
                manual = true,
                dumpBase = base,
                codeRegistration = code,
                metadataRegistration = meta
            )
            releaseSession()
            _manual.update { it.copy(open = false, error = "") }
            _state.update { it.copy(selected = target, log = emptyList(), stage = "") }
        } catch (error: IllegalArgumentException) {
            _manual.update { it.copy(error = error.message.orEmpty()) }
        }
    }

    fun clearSelection() = _state.update { it.copy(selected = null) }

    fun reset() {
        releaseSession()
        _state.update { it.copy(log = emptyList(), stage = "", selected = null) }
    }

    fun setOutputs(outputs: DumpOutputs) = _state.update { it.copy(outputs = outputs) }

    fun setSeparateProcess(separate: Boolean) = _state.update { it.copy(separateProcess = separate) }

    /**
     * Pede para parar. O dump so e dado como parado quando o job termina de fato:
     * liberar "Dumpar" antes disso deixava dois dumps escrevendo no mesmo staging
     * e na mesma pasta de saida.
     */
    fun cancel() {
        client?.let { worker ->
            if (!_state.value.running) return
            worker.cancel()
            _state.update { it.copy(cancelling = true, stage = tr("Cancelando...")) }
            return
        }
        val current = job ?: return
        if (!current.isActive) return
        current.cancel()
        _state.update { it.copy(cancelling = true, stage = tr("Cancelando...")) }
    }

    fun run() {
        val target = _state.value.selected ?: return
        if (_state.value.running || job?.isActive == true) return
        // Uma sessao antiga segura centenas de MB; solta antes de carregar outra.
        releaseSession()
        val options = _state.value
        _state.update {
            it.copy(running = true, cancelling = false, succeeded = false, log = emptyList(), stage = tr("Preparando"))
        }
        if (options.separateProcess) runInWorker(target, options.outputs) else runHere(target, options.outputs)
    }

    /**
     * Dump no processo ":dump". A analise de codigo depois carrega o ELF e o
     * metadata de novo neste processo, mas sem o custo de gerar as saidas.
     */
    private fun runInWorker(target: Il2CppTarget, outputs: DumpOutputs) {
        job = viewModelScope.launch {
            val output = withContext(Dispatchers.IO) { outputDirFor(target) }
            _state.update { it.copy(outputDir = output.absolutePath) }
            val worker = newWorkerClient(output)
            client = worker
            worker.start(target, output, outputs)
        }
    }

    /** Cliente do processo ":dump" que atualiza a tela com o que ele manda. */
    private fun newWorkerClient(output: File): DumpClient =
        DumpClient(getApplication(), object : DumpClient.Listener {
                override fun onStage(stage: String) = _state.update { it.copy(stage = stage) }

                override fun onLog(line: String) = appendLog(line)

                override fun onReplay(stage: String, lines: List<String>) = _state.update {
                    it.copy(stage = stage.ifEmpty { it.stage }, log = if (lines.isEmpty()) it.log else lines)
                }

                override fun onFinished(status: Int, message: String) {
                    if (message.isNotEmpty()) appendLog(message)
                    val stage = when (status) {
                        DumpService.STATUS_OK -> tr("Concluido")
                        DumpService.STATUS_CANCELLED -> tr("Cancelado")
                        DumpService.STATUS_NO_MEMORY -> tr("Sem memoria")
                        else -> tr("Falhou")
                    }
                    ended(stage, succeeded = status == DumpService.STATUS_OK)
                }

                override fun onWorkerDied(reason: String) {
                    appendLog("ERRO: $reason")
                    appendLog("o log ate aqui esta em ${File(output, "dump.log").absolutePath}")
                    appendLog("dica: desmarque o DummyDll ou o il2cpp.h, que sao as saidas que mais usam memoria")
                    ended(tr("Processo do dump morreu"), succeeded = false)
                }
            })

    init {
        // Perfis novos do Standoff publicados no repositorio (no maximo a cada 12 h).
        viewModelScope.launch(Dispatchers.IO) { runCatching { StandoffProfiles.refresh(getApplication()) } }
        checkUpdate(manual = false)
        // O app pode ter sido fechado com um dump rodando no outro processo: religa.
        viewModelScope.launch {
            val running = withContext(Dispatchers.IO) { DumpService.runningTarget(getApplication()) } ?: return@launch
            val (target, output) = running
            _state.update {
                it.copy(selected = target, running = true, stage = tr("Reconectando ao dump em andamento"), outputDir = output.absolutePath)
            }
            val worker = newWorkerClient(output)
            client = worker
            worker.attach()
        }
    }

    private fun ended(stage: String, succeeded: Boolean) {
        client = null
        _state.update { it.copy(running = false, cancelling = false, stage = stage, succeeded = succeeded) }
    }

    /** O dump antigo, neste processo. */
    private fun runHere(target: Il2CppTarget, outputs: DumpOutputs) {
        job = viewModelScope.launch {
            val output = withContext(Dispatchers.IO) { outputDirFor(target) }
            _state.update { it.copy(outputDir = output.absolutePath) }
            runCatching {
                withContext(Dispatchers.Default) {
                    val context = coroutineContext
                    DumpPipeline.run(
                        target = target,
                        outputDir = output,
                        cacheDir = getApplication<Application>().cacheDir,
                        dummyDllAttributes = readDummyDllAttributes(),
                        checkCancelled = { context.ensureActive() },
                        outputs = outputs,
                        historyDir = DumpPipeline.historyDirFor(getApplication<Application>().filesDir, target),
                        standoffProfile = ManualFiles.current(getApplication(), ManualFiles.PROFILE)?.let { File(it.path) },
                        profilesDir = StandoffProfiles.dir(getApplication()),
                        onStage = { stage ->
                            Log.i(TAG, "stage: $stage")
                            _state.update { it.copy(stage = stage) }
                        },
                        onLog = { line ->
                            Log.i(TAG, line)
                            appendLog(line)
                        }
                    )
                }
            }.onFailure { error ->
                if (error is CancellationException) {
                    appendLog("cancelado pelo usuario")
                    _state.update { it.copy(stage = tr("Cancelado")) }
                } else {
                    Log.e(TAG, "falhou", error)
                    appendLog(error.message ?: error.toString())
                    _state.update { it.copy(stage = tr("Falhou")) }
                }
            }.onSuccess {
                _state.update { it.copy(stage = tr("Concluido"), succeeded = true) }
            }
            _state.update { it.copy(running = false, cancelling = false) }
        }
    }

    /**
     * Guarda as ultimas [MAX_LOG_LINES] linhas. O log completo vai para o logcat;
     * a lista inteira era copiada a cada linha nova.
     */
    private fun appendLog(line: String) {
        _state.update {
            val next = if (it.log.size >= MAX_LOG_LINES) it.log.drop(it.log.size - MAX_LOG_LINES + 1) + line
            else it.log + line
            it.copy(log = next)
        }
    }

    // ---- Extracao de assets Unity ----

    /** Abre a tela e lista os arquivos Unity dos APKs do alvo selecionado. */
    fun openAssets() {
        val target = _state.value.selected ?: return
        // Os assets saem dos APKs; com arquivos soltos nao ha de onde.
        if (target.manual || target.isUnreal) return
        if (assetsJob?.isActive == true) return
        closeExtractor()
        _assets.value = AssetsState(open = true, busy = true, stage = tr("Listando os assets"), exportable = UnityAssetExtractor.EXPORTABLE_CLASSES)
        assetsCancelled = false
        assetsJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                val app = getApplication<Application>()
                // Com uma sessao carregada, os MonoBehaviours sem type tree saem em JSON
                // usando os campos do metadata IL2CPP.
                val resolver = session?.takeIf { it.target.packageName == target.packageName }
                    ?.let { Il2CppScriptResolver(it.executor) }
                if (resolver == null) assetLog("sem sessao IL2CPP carregada: MonoBehaviours sem type tree saem como .bin")
                val unity = UnityAssetExtractor(
                    cacheDir = File(app.cacheDir, "unity").apply { mkdirs() },
                    onLog = ::assetLog,
                    typeResolver = resolver,
                    checkCancelled = { if (assetsCancelled) throw CancellationException("cancelado pelo usuario") }
                )
                extractor = unity
                val apks = target.apks.ifEmpty { listOf(target.metadataSource) }.map { File(it) }
                val found = unity.listFromApks(apks)
                inventory = found
                found.problems.take(50).forEach(::assetLog)
                val exportable = UnityAssetExtractor.EXPORTABLE_CLASSES
                _assets.update {
                    it.copy(
                        busy = false, listed = true,
                        stage = tr("%s objetos em %s arquivos", found.assets.size, found.files.size),
                        unityVersion = found.unityVersion.orEmpty(),
                        classCounts = found.classCounts,
                        selected = found.classCounts.keys.filter { name -> name in exportable }.toSet()
                    )
                }
            } catch (cancelled: CancellationException) {
                _assets.update { it.copy(busy = false, stage = tr("Cancelado")) }
            } catch (noMemory: OutOfMemoryError) {
                _assets.update { it.copy(busy = false, stage = tr("Sem memoria para listar os assets")) }
            } catch (error: Throwable) {
                Log.e(TAG, "assets falhou", error)
                assetLog(error.message ?: error.toString())
                _assets.update { it.copy(busy = false, stage = tr("Falhou")) }
            }
        }
    }

    fun toggleAssetClass(name: String) = _assets.update {
        it.copy(selected = if (name in it.selected) it.selected - name else it.selected + name)
    }

    fun exportAssets() {
        val target = _state.value.selected ?: return
        val unity = extractor ?: return
        val found = inventory ?: return
        val filter = _assets.value.selected
        if (filter.isEmpty() || assetsJob?.isActive == true) return
        _assets.update { it.copy(busy = true, stage = tr("Exportando")) }
        assetsCancelled = false
        assetsJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                val dir = File(outputDirFor(target), "assets").apply { mkdirs() }
                _assets.update { it.copy(outputDir = dir.absolutePath) }
                val summary = unity.export(found, filter, dir)
                assetLog("exportados ${summary.exported}, falharam ${summary.failed}, pulados ${summary.skipped}, ${summary.bytesWritten} bytes")
                summary.exportedByClass.forEach { (name, n) -> assetLog("  $name: $n") }
                summary.errors.take(30).forEach { assetLog("  erro: $it") }
                _assets.update { it.copy(busy = false, stage = tr("Concluido: %s arquivos", summary.exported)) }
            } catch (cancelled: CancellationException) {
                _assets.update { it.copy(busy = false, stage = tr("Cancelado")) }
            } catch (noMemory: OutOfMemoryError) {
                _assets.update { it.copy(busy = false, stage = tr("Sem memoria durante a exportacao")) }
            } catch (error: Throwable) {
                Log.e(TAG, "export falhou", error)
                assetLog(error.message ?: error.toString())
                _assets.update { it.copy(busy = false, stage = tr("Falhou")) }
            }
        }
    }

    fun cancelAssets() {
        assetsCancelled = true
        assetsJob?.cancel()
    }

    fun closeAssets() {
        assetsCancelled = true
        val running = assetsJob
        running?.cancel()
        _assets.value = AssetsState()
        // Os arquivos temporarios so somem depois que o job parou de le-los.
        viewModelScope.launch {
            running?.join()
            closeExtractor()
        }
    }

    private fun closeExtractor() {
        runCatching { extractor?.close() }
        extractor = null
        inventory = null
    }

    private fun assetLog(line: String) {
        Log.i(TAG, line)
        _assets.update {
            val next = if (it.log.size >= MAX_LOG_LINES) it.log.drop(it.log.size - MAX_LOG_LINES + 1) + line else it.log + line
            it.copy(log = next)
        }
    }

    // ---- Analise de codigo (arm64) ----

    fun openAnalysis() {
        val target = _state.value.selected ?: return
        if (target.isUnreal) return
        if (_state.value.running) return
        if (session != null && session?.target?.packageName != target.packageName) releaseSession()
        _analysis.value = AnalysisState(open = true, busy = analyzer == null, status = tr("Preparando a analise"))
        analyzer?.let { ready ->
            _analysis.update { it.copy(busy = false, status = statusOf(ready)) }
            return
        }
        launchAnalysis {
            val current = session ?: loadSession(target)
            _analysis.update { it.copy(status = tr("Montando os indices de metodos")) }
            when (val opened = MethodAnalyzer.open(current.executor)) {
                is AnalyzerOpenResult.Unsupported -> _analysis.update { it.copy(busy = false, error = opened.reason) }
                is AnalyzerOpenResult.Ready -> {
                    analyzer = opened.analyzer
                    _analysis.update { it.copy(busy = false, status = statusOf(opened.analyzer)) }
                }
            }
        }
    }

    fun closeAnalysis() {
        analysisJob?.cancel()
        _analysis.update { AnalysisState() }
    }

    fun searchMethods(query: String) {
        val a = analyzer ?: return
        if (query.isBlank()) return
        launchAnalysis(tr("Buscando metodos")) {
            val found = a.findMethods(query.trim(), limit = 200)
            _analysis.update {
                it.copy(busy = false, methods = found, strings = emptyList(), listing = null, callers = null,
                    status = tr("%s metodos para \"%s\"", found.size, query) + if (found.size >= 200) tr(" (primeiros 200)") else "")
            }
        }
    }

    fun searchStrings(query: String) {
        val a = analyzer ?: return
        if (query.isBlank()) return
        launchAnalysis(tr("Indexando referencias a dados (so na primeira vez, pode demorar)")) {
            a.prepareDataIndex { done, total ->
                if (done % 4096 == 0) _analysis.update { it.copy(status = tr("Indexando dados: %s de %s metodos", done, total)) }
            }
            val found = a.stringReferences(query.trim(), ignoreCase = true, limit = 300)
            _analysis.update {
                it.copy(busy = false, strings = found, methods = emptyList(), listing = null, callers = null,
                    status = tr("%s usos de strings com \"%s\"", found.size, query))
            }
        }
    }

    fun showMethod(method: MethodRef) = showAddress(method.address)

    fun showAddress(address: Long) {
        val a = analyzer ?: return
        launchAnalysis(tr("Desmontando")) {
            val listing = a.disassemble(address)
            val title = listing.method?.name ?: "0x${hex(a.rva(address))}"
            val lines = listing.lines.map { line ->
                val base = "${hex(a.rva(line.address)).padStart(8, '0')}  ${line.text}"
                if (line.comment != null) "$base  ; ${line.comment}" else base
            }
            val notes = buildList {
                listing.method?.let { add("RVA 0x${hex(it.rva)}" + if (it.aliases > 0) ", corpo compartilhado com mais ${it.aliases}" else "") }
                add("${lines.size} instrucoes")
                if (listing.truncated) add("cortado no limite de instrucoes")
                listing.unreliableReason?.let { add("ATENCAO: $it") }
            }
            _analysis.update {
                it.copy(busy = false, status = "", callers = null,
                    listing = ListingView(listing.method, title, lines, notes.joinToString("  |  ")))
            }
        }
    }

    fun showCallers() {
        val a = analyzer ?: return
        val method = _analysis.value.listing?.method ?: return
        launchAnalysis(tr("Indexando chamadas (so na primeira vez)")) {
            a.prepareCallIndex { done, total ->
                if (done % 8192 == 0) _analysis.update { it.copy(status = tr("Indexando chamadas: %s de %s metodos", done, total)) }
            }
            val callers = a.callersOf(method.address)
            _analysis.update { it.copy(busy = false, status = tr("%s chamadas", callers.size), callers = callers) }
        }
    }

    fun closeListing() = _analysis.update { it.copy(listing = null, callers = null, status = "") }

    /** Grava a listagem aberta (com quem chama, se ja pedido) em disasm/ na pasta de saida. */
    fun exportListing() {
        val a = analyzer ?: return
        val current = session ?: return
        val method = _analysis.value.listing?.method ?: return
        launchAnalysis(tr("Exportando")) {
            val dir = File(current.outputDir, "disasm").apply { mkdirs() }
            val safe = method.name.map { c -> if (c.isLetterOrDigit() || c in "._$-") c else '_' }.joinToString("").take(120)
            val file = File(dir, "${safe}_${hex(method.rva)}.s")
            file.bufferedWriter().use { out ->
                ListingWriter(a).write(out, a.disassemble(method.address), _analysis.value.callers)
            }
            _analysis.update { it.copy(busy = false, status = tr("salvo em %s", file.absolutePath)) }
        }
    }

    /**
     * Carrega o ELF, o metadata e o binario neste processo, sem gerar saidas. O dump
     * em si roda no processo ":dump", entao a analise carrega o que precisa aqui.
     */
    private suspend fun loadSession(target: Il2CppTarget): DumpSession {
        val context = currentCoroutineContext()
        val output = withContext(Dispatchers.IO) { outputDirFor(target) }
        val loaded = DumpPipeline.run(
            target = target,
            outputDir = output,
            cacheDir = getApplication<Application>().cacheDir,
            onStage = { stage -> _analysis.update { it.copy(status = tr("Carregando: %s", trStage(stage))) } },
            onLog = { line -> Log.i(TAG, line) },
            checkCancelled = { context.ensureActive() },
            outputs = DumpOutputs(dumpCs = false, script = false, header = false, dummyDll = false),
            keepSession = true
        ) ?: error("a sessao nao foi criada")
        session = loaded
        _state.update { it.copy(sessionReady = true) }
        return loaded
    }

    private fun statusOf(a: MethodAnalyzer): String = "Pronto. Busque um metodo pelo nome (ex.: Player\$\$Update)."

    private fun launchAnalysis(status: String = "", body: suspend () -> Unit) {
        analysisJob?.cancel()
        if (status.isNotEmpty()) _analysis.update { it.copy(busy = true, status = status, error = "") }
        analysisJob = viewModelScope.launch(Dispatchers.Default) {
            try {
                body()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (noMemory: OutOfMemoryError) {
                _analysis.update { it.copy(busy = false, error = "sem memoria para esta analise") }
            } catch (error: Throwable) {
                Log.e(TAG, "analise falhou", error)
                _analysis.update { it.copy(busy = false, error = error.message ?: error.toString()) }
            }
        }
    }

    private fun hex(value: Long): String = java.lang.Long.toHexString(value).uppercase(Locale.ROOT)

    private fun releaseSession() {
        analysisJob?.cancel()
        analyzer = null
        session?.close()
        session = null
        _analysis.update { AnalysisState() }
        _state.update { it.copy(sessionReady = false) }
    }

    override fun onCleared() {
        // O dump no outro processo continua em primeiro plano; so a tela se desliga.
        client?.release()
        client = null
        assetsCancelled = true
        assetsJob?.cancel()
        closeExtractor()
        releaseSession()
        super.onCleared()
    }

    private companion object {
        const val TAG = "Il2CppDumper"
        const val MAX_LOG_LINES = 2000
    }

    private fun outputDirFor(target: Il2CppTarget): File {
        val base = getApplication<Application>().getExternalFilesDir(null)
            ?: getApplication<Application>().filesDir
        return File(base, target.packageName).apply { mkdirs() }
    }

    /**
     * O assembly que define os atributos do DummyDll. Ele nao e gerado: vai
     * junto no APK e e copiado para a saida, porque todos os outros assemblies
     * referenciam os cinco atributos dele.
     */
    private fun readDummyDllAttributes(): ByteArray? = runCatching {
        getApplication<Application>().assets.open("Il2CppDummyDll.dll").use { it.readBytes() }
    }.getOrElse {
        Log.w(TAG, "Il2CppDummyDll.dll ausente nos assets", it)
        null
    }
}
