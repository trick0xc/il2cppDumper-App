package com.dhg0x.il2cppdumper

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.RemoteException
import java.io.File

/**
 * O lado da tela do [DumpService]. Todos os callbacks chegam na thread principal.
 * Se o processo do dump morre sem mandar o resultado, [Listener.onWorkerDied]
 * recebe o motivo que o sistema registrou.
 */
class DumpClient(private val context: Context, private val listener: Listener) {

    interface Listener {
        fun onStage(stage: String)
        fun onLog(line: String)
        /** Estado inicial ao conectar: etapa atual e o fim do log ate aqui. */
        fun onReplay(stage: String, lines: List<String>)
        fun onFinished(status: Int, message: String)
        fun onWorkerDied(reason: String)
    }

    private val handler = Handler(Looper.getMainLooper())
    private val incoming = Messenger(Handler(Looper.getMainLooper()) { message -> handle(message); true })
    private var service: Messenger? = null
    private var bound = false
    private var done = false
    private var startedAt = 0L

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            val remote = Messenger(binder ?: return)
            service = remote
            send(DumpService.MSG_REGISTER)
        }

        override fun onServiceDisconnected(name: ComponentName?) = died()

        override fun onBindingDied(name: ComponentName?) = died()

        override fun onNullBinding(name: ComponentName?) = died()
    }

    fun start(target: Il2CppTarget, outputDir: File, outputs: DumpOutputs) {
        startedAt = System.currentTimeMillis()
        done = false
        context.startForegroundService(DumpService.startIntent(context, target, outputDir, outputs))
        bound = context.bindService(Intent(context, DumpService::class.java), connection, Context.BIND_AUTO_CREATE)
        if (!bound) finish { listener.onWorkerDied("nao foi possivel ligar ao processo do dump") }
    }

    /** Liga num dump que ja esta rodando (o app foi fechado e aberto de novo). */
    fun attach() {
        startedAt = System.currentTimeMillis()
        done = false
        bound = context.bindService(Intent(context, DumpService::class.java), connection, 0)
        if (!bound) finish { listener.onWorkerDied("o dump em andamento nao respondeu") }
    }

    fun cancel() = send(DumpService.MSG_CANCEL)

    /** Desliga da tela. O dump continua em primeiro plano se ainda estiver rodando. */
    fun release() {
        done = true
        if (service != null) send(DumpService.MSG_UNREGISTER)
        unbind()
    }

    private fun handle(message: Message) {
        if (done) return
        val data = message.data ?: Bundle.EMPTY
        when (message.what) {
            DumpService.MSG_STATE -> {
                listener.onReplay(
                    data.getString(DumpService.KEY_STAGE).orEmpty(),
                    data.getStringArrayList(DumpService.KEY_LINES).orEmpty()
                )
                data.getBundle(DumpService.KEY_FINISHED)?.let(::finished)
            }
            DumpService.MSG_STAGE -> listener.onStage(data.getString(DumpService.KEY_STAGE).orEmpty())
            DumpService.MSG_LOG -> listener.onLog(data.getString(DumpService.KEY_LINE).orEmpty())
            DumpService.MSG_FINISHED -> finished(data)
        }
    }

    private fun finished(data: Bundle) = finish {
        listener.onFinished(
            data.getInt(DumpService.KEY_STATUS, DumpService.STATUS_FAILED),
            data.getString(DumpService.KEY_MESSAGE).orEmpty()
        )
    }

    private fun died() {
        if (done) return
        done = true
        service = null
        unbind()
        // O ApplicationExitInfo do processo morto demora um instante para ser gravado.
        handler.postDelayed({ listener.onWorkerDied(DumpService.describeExit(context, startedAt)) }, 700)
    }

    private inline fun finish(report: () -> Unit) {
        if (done) return
        done = true
        if (service != null) send(DumpService.MSG_UNREGISTER)
        unbind()
        report()
    }

    private fun unbind() {
        if (!bound) return
        bound = false
        runCatching { context.unbindService(connection) }
        service = null
    }

    private fun send(what: Int) {
        val remote = service ?: return
        try {
            remote.send(Message.obtain(null, what).apply { replyTo = incoming })
        } catch (gone: RemoteException) {
            died()
        }
    }
}
