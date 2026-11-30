package com.dhg0x.il2cppdumper

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.Process
import android.os.RemoteException
import android.util.Log
import java.io.File
import java.io.FileOutputStream
import java.io.PrintWriter
import kotlin.concurrent.thread
import kotlinx.coroutines.CancellationException

/**
 * Roda o dump no processo ":dump" (ver o manifesto). Um OutOfMemoryError ou o
 * low memory killer derrubam so este processo; a tela continua viva e mostra o
 * que aconteceu. Quando o dump termina o processo se mata, e toda a memoria que
 * o ELF, o metadata e os mapeamentos usaram volta para o sistema de uma vez.
 *
 * Protocolo (Messenger): o cliente manda [MSG_REGISTER] com replyTo e recebe
 * [MSG_STATE] com o que ja aconteceu, depois [MSG_STAGE], [MSG_LOG] e um
 * [MSG_FINISHED]. [MSG_CANCEL] pede para parar.
 */
class DumpService : Service() {

    private val handler = Handler(Looper.getMainLooper()) { message -> handle(message); true }
    private val messenger = Messenger(handler)

    // Tudo abaixo so e tocado na thread principal; o worker posta no handler.
    private val clients = mutableListOf<Messenger>()
    private val log = ArrayDeque<String>()
    private var stage = ""
    private var finished: Bundle? = null
    private var worker: Thread? = null
    private var lastStartId = 0

    @Volatile
    private var cancelled = false

    override fun onBind(intent: Intent?): IBinder = messenger.binder

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // startForegroundService exige startForeground em poucos segundos, mesmo
        // que este pedido seja ignorado.
        goForeground(stage.ifEmpty { "Preparando" })
        lastStartId = startId
        // Um pedido enquanto um dump roda e ignorado; o cliente recebe o dump atual.
        if (intent == null || worker?.isAlive == true) return START_NOT_STICKY
        cancelled = false
        finished = null
        log.clear()
        stage = ""
        val target = readTarget(intent)
        if (target == null) {
            finish(STATUS_FAILED, "pedido de dump sem alvo", "")
            return START_NOT_STICKY
        }
        val outputDir = File(intent.getStringExtra(EXTRA_OUTPUT_DIR) ?: return START_NOT_STICKY)
        // Marcador para a tela se religar se o app for fechado no meio do dump.
        runCatching { marker(this).writeText(intent.toUri(Intent.URI_INTENT_SCHEME)) }
        val outputs = DumpOutputs(
            dumpCs = intent.getBooleanExtra(EXTRA_DUMP_CS, true),
            script = intent.getBooleanExtra(EXTRA_SCRIPT, true),
            header = intent.getBooleanExtra(EXTRA_HEADER, true),
            dummyDll = intent.getBooleanExtra(EXTRA_DUMMY_DLL, true),
            lowMemory = intent.getBooleanExtra(EXTRA_LOW_MEMORY, false)
        )
        worker = thread(name = "dump", isDaemon = false) { work(target, outputDir, outputs) }
        return START_NOT_STICKY
    }

    private fun work(target: Il2CppTarget, outputDir: File, outputs: DumpOutputs) {
        outputDir.mkdirs()
        // O log tambem vai para o disco, linha a linha: se o processo morrer, o que
        // aconteceu ate ali continua em dump.log.
        val file = runCatching { PrintWriter(FileOutputStream(File(outputDir, "dump.log")), true) }.getOrNull()
        val onLog: (String) -> Unit = { line ->
            Log.i(TAG, line)
            file?.println(line)
            handler.post { addLog(line) }
        }
        var status = STATUS_OK
        var message = ""
        try {
            DumpPipeline.run(
                target = target,
                outputDir = outputDir,
                cacheDir = cacheDir,
                dummyDllAttributes = readDummyDllAttributes(),
                checkCancelled = { if (cancelled) throw CancellationException("cancelado pelo usuario") },
                outputs = outputs,
                historyDir = DumpPipeline.historyDirFor(filesDir, target),
                standoffProfile = ManualFiles.current(this, ManualFiles.PROFILE)?.let { File(it.path) },
                profilesDir = StandoffProfiles.dir(this),
                onStage = { name ->
                    Log.i(TAG, "stage: $name")
                    file?.println("== $name")
                    handler.post { setStage(name) }
                },
                onLog = onLog
            )
        } catch (stop: CancellationException) {
            status = STATUS_CANCELLED
            message = "cancelado pelo usuario"
        } catch (noMemory: DumpOutOfMemoryException) {
            status = STATUS_NO_MEMORY
            message = noMemory.message.orEmpty()
        } catch (noMemory: OutOfMemoryError) {
            status = STATUS_NO_MEMORY
            message = "sem memoria"
        } catch (error: Throwable) {
            Log.e(TAG, "dump falhou", error)
            status = STATUS_FAILED
            message = error.message ?: error.toString()
        }
        if (message.isNotEmpty()) file?.println(message)
        file?.close()
        handler.post { finish(status, message, outputDir.absolutePath) }
    }

    private fun handle(message: Message) {
        when (message.what) {
            MSG_REGISTER -> message.replyTo?.let { client ->
                clients += client
                send(client, MSG_STATE, Bundle().apply {
                    putString(KEY_STAGE, stage)
                    // Um Bundle passa pelo binder (limite ~1 MB): so o fim do log.
                    putStringArrayList(KEY_LINES, ArrayList(log.toList().takeLast(REPLAY_LINES)))
                    finished?.let { putBundle(KEY_FINISHED, it) }
                })
            }
            MSG_UNREGISTER -> clients.remove(message.replyTo)
            MSG_CANCEL -> {
                cancelled = true
                setStage("Cancelando...")
            }
        }
    }

    private fun addLog(line: String) {
        if (log.size >= MAX_LOG_LINES) log.removeFirst()
        log.addLast(line)
        broadcast(MSG_LOG) { putString(KEY_LINE, line) }
    }

    private fun setStage(name: String) {
        stage = name
        goForeground(name)
        broadcast(MSG_STAGE) { putString(KEY_STAGE, name) }
    }

    private fun finish(status: Int, message: String, outputDir: String) {
        val result = Bundle().apply {
            putInt(KEY_STATUS, status)
            putString(KEY_MESSAGE, message)
            putString(KEY_OUTPUT_DIR, outputDir)
        }
        finished = result
        runCatching { marker(this).delete() }
        broadcast(MSG_FINISHED) { putAll(result) }
        stopForeground(STOP_FOREGROUND_REMOVE)
        notifyDone(status, message)
        // Com clientes ligados o servico so morre quando eles se desligam. Pelo id:
        // um pedido novo que ja chegou nao e derrubado junto.
        stopSelfResult(lastStartId)
    }

    override fun onDestroy() {
        super.onDestroy()
        // O processo existe so para o dump. Matar devolve na hora tudo o que ele
        // alocou (heap, nativo, paginas sujas dos mapeamentos).
        // Na hora, e nao depois: um pedido novo cairia num processo prestes a morrer;
        // assim o sistema sobe um processo novo para ele.
        if (worker?.isAlive != true) Process.killProcess(Process.myPid())
    }

    private fun broadcast(what: Int, fill: Bundle.() -> Unit) {
        val data = Bundle().apply(fill)
        for (client in clients.toList()) send(client, what, data)
    }

    private fun send(client: Messenger, what: Int, data: Bundle) {
        try {
            client.send(Message.obtain(null, what).apply { this.data = data })
        } catch (gone: RemoteException) {
            clients.remove(client)
        }
    }

    private fun goForeground(text: String) {
        val notification = notification("Dumpando", text, ongoing = true)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_RUNNING, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIFICATION_RUNNING, notification)
        }
    }

    private fun notifyDone(status: Int, message: String) {
        val title = when (status) {
            STATUS_OK -> "Dump concluido"
            STATUS_CANCELLED -> "Dump cancelado"
            STATUS_NO_MEMORY -> "Dump sem memoria"
            else -> "Dump falhou"
        }
        runCatching {
            notifications().notify(NOTIFICATION_DONE, notification(title, message, ongoing = false))
        }
    }

    private fun notification(title: String, text: String, ongoing: Boolean): Notification {
        val manager = notifications()
        if (manager.getNotificationChannel(CHANNEL) == null) {
            manager.createNotificationChannel(NotificationChannel(CHANNEL, "Dump", NotificationManager.IMPORTANCE_LOW))
        }
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_search)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(ongoing)
            .setAutoCancel(!ongoing)
            .build()
    }

    private fun notifications(): NotificationManager =
        getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    private fun readDummyDllAttributes(): ByteArray? = runCatching {
        assets.open("Il2CppDummyDll.dll").use { it.readBytes() }
    }.getOrElse {
        Log.w(TAG, "Il2CppDummyDll.dll ausente nos assets", it)
        null
    }

    companion object {
        private const val TAG = "Il2CppDumper"
        private const val CHANNEL = "dump"
        private const val NOTIFICATION_RUNNING = 1
        private const val NOTIFICATION_DONE = 2
        private const val MAX_LOG_LINES = 2000
        private const val REPLAY_LINES = 500

        const val MSG_REGISTER = 1
        const val MSG_UNREGISTER = 2
        const val MSG_CANCEL = 3
        const val MSG_STATE = 10
        const val MSG_STAGE = 11
        const val MSG_LOG = 12
        const val MSG_FINISHED = 13

        const val STATUS_OK = 0
        const val STATUS_CANCELLED = 1
        const val STATUS_FAILED = 2
        const val STATUS_NO_MEMORY = 3

        const val KEY_STAGE = "stage"
        const val KEY_LINE = "line"
        const val KEY_LINES = "lines"
        const val KEY_FINISHED = "finished"
        const val KEY_STATUS = "status"
        const val KEY_MESSAGE = "message"
        const val KEY_OUTPUT_DIR = "outputDir"

        private const val EXTRA_OUTPUT_DIR = "outputDir"
        private const val EXTRA_DUMP_CS = "dumpCs"
        private const val EXTRA_SCRIPT = "script"
        private const val EXTRA_HEADER = "header"
        private const val EXTRA_DUMMY_DLL = "dummyDll"
        private const val EXTRA_LOW_MEMORY = "lowMemory"

        fun startIntent(context: Context, target: Il2CppTarget, outputDir: File, outputs: DumpOutputs): Intent =
            Intent(context, DumpService::class.java).apply {
                putExtra("t.packageName", target.packageName)
                putExtra("t.label", target.label)
                putExtra("t.versionName", target.versionName)
                putExtra("t.abi", target.abi)
                putExtra("t.libraryPath", target.libraryPath)
                putExtra("t.librarySource", target.librarySource)
                putExtra("t.libraryName", target.libraryName)
                putExtra("t.libraryReason", target.libraryReason)
                putExtra("t.librarySize", target.librarySize)
                putExtra("t.metadataSource", target.metadataSource)
                putExtra("t.metadataEntry", target.metadataEntry)
                putStringArrayListExtra("t.apks", ArrayList(target.apks))
                putExtra("t.metadataEmbedded", target.metadataEmbedded)
                putExtra("t.il2cppMerged", target.il2cppMerged)
                putExtra("t.manual", target.manual)
                putExtra("t.engine", target.engine)
                putExtra("t.dumpBase", target.dumpBase)
                putExtra("t.codeRegistration", target.codeRegistration)
                putExtra("t.metadataRegistration", target.metadataRegistration)
                putExtra(EXTRA_OUTPUT_DIR, outputDir.absolutePath)
                putExtra(EXTRA_DUMP_CS, outputs.dumpCs)
                putExtra(EXTRA_SCRIPT, outputs.script)
                putExtra(EXTRA_HEADER, outputs.header)
                putExtra(EXTRA_DUMMY_DLL, outputs.dummyDll)
                putExtra(EXTRA_LOW_MEMORY, outputs.lowMemory)
            }

        private fun marker(context: Context) = File(context.filesDir, "dump-em-andamento.uri")

        /**
         * O alvo do dump que esta rodando agora no processo ":dump", se houver. O
         * marcador sozinho nao basta (o processo pode ter morrido): o servico tem
         * que estar de pe.
         */
        fun runningTarget(context: Context): Pair<Il2CppTarget, File>? {
            val file = marker(context)
            if (!file.isFile) return null
            val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            @Suppress("DEPRECATION")
            val alive = manager.getRunningServices(Int.MAX_VALUE).any { it.service.className == DumpService::class.java.name }
            if (!alive) {
                file.delete()
                return null
            }
            val intent = runCatching { Intent.parseUri(file.readText(), Intent.URI_INTENT_SCHEME) }.getOrNull() ?: return null
            val target = readTarget(intent) ?: return null
            val output = File(intent.getStringExtra(EXTRA_OUTPUT_DIR) ?: return null)
            return target to output
        }

        private fun readTarget(intent: Intent): Il2CppTarget? {
            fun s(key: String) = intent.getStringExtra("t.$key")
            return Il2CppTarget(
                packageName = s("packageName") ?: return null,
                label = s("label").orEmpty(),
                versionName = s("versionName").orEmpty(),
                abi = s("abi").orEmpty(),
                libraryPath = s("libraryPath") ?: return null,
                librarySource = s("librarySource").orEmpty(),
                libraryName = s("libraryName").orEmpty(),
                libraryReason = s("libraryReason").orEmpty(),
                librarySize = intent.getLongExtra("t.librarySize", 0L),
                metadataSource = s("metadataSource") ?: return null,
                metadataEntry = s("metadataEntry").orEmpty(),
                apks = intent.getStringArrayListExtra("t.apks").orEmpty(),
                metadataEmbedded = intent.getBooleanExtra("t.metadataEmbedded", false),
                il2cppMerged = intent.getBooleanExtra("t.il2cppMerged", false),
                manual = intent.getBooleanExtra("t.manual", false),
                engine = intent.getStringExtra("t.engine") ?: ENGINE_IL2CPP,
                dumpBase = intent.getLongExtra("t.dumpBase", 0L),
                codeRegistration = intent.getLongExtra("t.codeRegistration", 0L),
                metadataRegistration = intent.getLongExtra("t.metadataRegistration", 0L)
            )
        }

        /**
         * Por que o processo do dump morreu, segundo o sistema (Android 11+). O
         * registro pode demorar um pouco para aparecer depois da morte.
         */
        fun describeExit(context: Context, since: Long): String {
            val fallback = "o processo do dump foi encerrado pelo sistema, quase sempre por falta de memoria"
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return fallback
            val manager = context.getSystemService(ActivityManager::class.java) ?: return fallback
            val info = runCatching {
                manager.getHistoricalProcessExitReasons(context.packageName, 0, 10)
                    .firstOrNull { it.processName.endsWith(":dump") && it.timestamp >= since }
            }.getOrNull() ?: return fallback
            val reason = when (info.reason) {
                ApplicationExitInfo.REASON_LOW_MEMORY -> "o sistema ficou sem memoria e matou o processo do dump"
                ApplicationExitInfo.REASON_CRASH -> "o processo do dump travou (Java): ${info.description.orEmpty()}"
                ApplicationExitInfo.REASON_CRASH_NATIVE -> "o processo do dump travou (nativo): ${info.description.orEmpty()}"
                ApplicationExitInfo.REASON_SIGNALED -> "o processo do dump recebeu o sinal ${info.status} (o low memory killer usa SIGKILL)"
                ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "o sistema matou o processo do dump por uso excessivo de recursos"
                else -> "o processo do dump terminou (motivo ${info.reason}: ${info.description.orEmpty()})"
            }
            return "$reason; PSS ${info.pss / 1024} MB, RSS ${info.rss / 1024} MB no fim"
        }
    }
}
