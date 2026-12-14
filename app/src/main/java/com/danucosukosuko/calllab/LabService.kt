package com.danucosukosuko.calllab

import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.IBinder
import java.io.File

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Storage.init(this)
        Tts.init(this)
        Phone.init(this)
        LabService.channels(this)
        if (Cfg.autoAnswer) LabService.start(this)
    }
}

/** Servicio en primer plano: mantiene viva la cuenta SIP para contestar y durante las llamadas. */
class LabService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val hang = PendingIntent.getBroadcast(
            this, 1, Intent(this, ActionReceiver::class.java).setAction(ActionReceiver.HANGUP), PendingIntent.FLAG_IMMUTABLE
        )
        val text = when {
            Phone.call != null -> "Llamada en curso" + (Phone.runner?.currentNode?.let { " · [$it]" } ?: "")
            Cfg.autoAnswer -> "Contestador activo con «${Cfg.autoScript}»"
            else -> Phone.registration
        }
        val n = Notification.Builder(this, CH)
            .setSmallIcon(android.R.drawable.stat_sys_phone_call)
            .setContentTitle("CallLab")
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Colgar", hang).build())
            .build()
        startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        return START_STICKY
    }

    companion object {
        const val CH = "calllab"
        const val CH_SIM = "sim"

        fun channels(ctx: Context) {
            val nm = ctx.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CH, "CallLab activo", NotificationManager.IMPORTANCE_LOW))
            nm.createNotificationChannel(NotificationChannel(CH_SIM, "Modo SIM", NotificationManager.IMPORTANCE_HIGH))
        }

        fun start(ctx: Context) {
            try { ctx.startForegroundService(Intent(ctx, LabService::class.java)) } catch (_: Exception) { }
        }

        fun stop(ctx: Context) { ctx.stopService(Intent(ctx, LabService::class.java)) }
    }
}

class ActionReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, i: Intent) {
        when (i.action) {
            HANGUP -> { Phone.hangup(); SimMode.stop() }
            SIM_PLAY -> SimMode.play()
            SIM_STOP -> SimMode.stop()
        }
    }

    companion object {
        const val HANGUP = "com.danucosukosuko.calllab.HANGUP"
        const val SIM_PLAY = "com.danucosukosuko.calllab.SIM_PLAY"
        const val SIM_STOP = "com.danucosukosuko.calllab.SIM_STOP"
    }
}

/** Reproduce por el altavoz del móvil (para probar guiones y para el modo SIM). */
class LocalOutput(private val onHangup: () -> Unit = {}) : Output {
    private var mp: MediaPlayer? = null

    override fun play(file: File, onDone: () -> Unit) {
        stopPlayback()
        val p = MediaPlayer()
        p.setAudioAttributes(
            AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
        )
        try {
            p.setDataSource(file.absolutePath)
            p.setOnCompletionListener { onDone() }
            p.prepare(); p.start()
            mp = p
        } catch (e: Exception) {
            Log.add("⚠ No se pudo reproducir ${file.name}")
            p.release(); onDone()
        }
    }

    override fun stopPlayback() { mp?.let { try { it.stop() } catch (_: Exception) {}; it.release() }; mp = null }
    override fun sendDtmf(digits: String) { Log.add("(enviaría las teclas $digits)") }
    override fun hangup() { Log.add("(aquí colgaría)"); onHangup() }
}

/**
 * Modo SIM experimental: llama con la SIM y, cuando tú pulses "Reproducir",
 * suena el guion por el altavoz para que lo recoja el micro. No hay detección de teclas.
 */
object SimMode {
    private var script: Script? = null
    private var runner: Runner? = null

    fun call(ctx: Context, number: String, scriptName: String): String? {
        val s = try { ScriptParser.parse(Storage.loadScript(scriptName)) } catch (e: ScriptError) { return e.message }
        script = s
        try {
            ctx.startActivity(
                Intent(Intent.ACTION_CALL, android.net.Uri.fromParts("tel", number, null))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        } catch (e: SecurityException) { return "Falta el permiso de llamadas" }
        val play = PendingIntent.getBroadcast(ctx, 2, Intent(ctx, ActionReceiver::class.java).setAction(ActionReceiver.SIM_PLAY), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getBroadcast(ctx, 3, Intent(ctx, ActionReceiver::class.java).setAction(ActionReceiver.SIM_STOP), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(ctx, LabService.CH_SIM)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle("Modo SIM: «$scriptName»")
            .setContentText("Pon el ALTAVOZ y pulsa Reproducir cuando descuelguen")
            .addAction(Notification.Action.Builder(null, "▶ Reproducir", play).build())
            .addAction(Notification.Action.Builder(null, "■ Parar", stop).build())
            .setOngoing(true)
            .build()
        try { ctx.getSystemService(NotificationManager::class.java).notify(5, n) } catch (_: SecurityException) { }
        Log.add("📱 Modo SIM: llamando a $number")
        return null
    }

    fun play() {
        val s = script ?: return
        runner?.stop()
        runner = Runner(s, LocalOutput { stop() }).also { it.start() }
    }

    fun stop() {
        runner?.stop(); runner = null
        try { Storage.app.getSystemService(NotificationManager::class.java).cancel(5) } catch (_: Exception) { }
    }
}
