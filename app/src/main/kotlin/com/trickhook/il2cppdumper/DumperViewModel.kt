package com.trickhook.il2cppdumper

import android.app.Application
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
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
    val selected: Il2CppTarget? = null,
    val stage: String = "",
    val log: List<String> = emptyList(),
    val outputDir: String = "",
    /** true entre o pedido de cancelamento e o dump realmente parar. */
    val cancelling: Boolean = false,
    val scanError: String = ""
)

class DumperViewModel(application: Application) : AndroidViewModel(application) {

    private val _state = MutableStateFlow(DumperState())
    val state: StateFlow<DumperState> = _state.asStateFlow()

    private var job: Job? = null

    private var scannedOnce = false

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
            _state.update {
                it.copy(
                    scanning = false,
                    targets = found.getOrDefault(it.targets),
                    scanError = found.exceptionOrNull()?.let { e -> "falha na varredura: ${e.message ?: e}" }.orEmpty()
                )
            }
        }
    }

    fun select(target: Il2CppTarget) = _state.update { it.copy(selected = target) }

    fun clearSelection() = _state.update { it.copy(selected = null) }

    fun reset() = _state.update { it.copy(log = emptyList(), stage = "", selected = null) }

    /**
     * Pede para parar. O dump so e dado como parado quando o job termina de fato:
     * liberar "Dumpar" antes disso deixava dois dumps escrevendo no mesmo staging
     * e na mesma pasta de saida.
     */
    fun cancel() {
        val current = job ?: return
        if (!current.isActive) return
        current.cancel()
        _state.update { it.copy(cancelling = true, stage = "Cancelando...") }
    }

    fun run() {
        val target = _state.value.selected ?: return
        if (_state.value.running || job?.isActive == true) return
        _state.update { it.copy(running = true, cancelling = false, log = emptyList(), stage = "Preparando") }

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
                    _state.update { it.copy(stage = "Cancelado") }
                } else {
                    Log.e(TAG, "falhou", error)
                    appendLog(error.message ?: error.toString())
                    _state.update { it.copy(stage = "Falhou") }
                }
            }.onSuccess {
                _state.update { it.copy(stage = "Concluido") }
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
