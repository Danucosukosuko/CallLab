package com.danucosukosuko.calllab

import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Voz sintética: convierte texto en un WAV listo para meter en la llamada.
 * Usa el motor de voz del móvil (Google, Samsung…). Los resultados se guardan en caché.
 */
object Tts {
    private lateinit var app: Context
    private var tts: TextToSpeech? = null
    private var ready = false
    private var initDone = false
    private val pending = mutableListOf<() -> Unit>()
    private val callbacks = HashMap<String, Pair<File, (File?) -> Unit>>()
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()

    fun init(ctx: Context) {
        app = ctx.applicationContext
        tts = TextToSpeech(app) { status ->
            main.post {
                ready = status == TextToSpeech.SUCCESS
                initDone = true
                if (!ready) Log.add("⚠ No se pudo iniciar la voz sintética del móvil")
                pending.toList().forEach { it() }; pending.clear()
            }
        }
        tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String) {}
            override fun onDone(id: String) = finish(id, true)
            @Deprecated("Deprecated in Java")
            override fun onError(id: String) = finish(id, false)
            override fun onError(id: String, code: Int) = finish(id, false)
        })
    }

    private fun finish(id: String, ok: Boolean) {
        val (raw, cb) = synchronized(callbacks) { callbacks.remove(id) } ?: return
        if (!ok) { main.post { cb(null) }; return }
        // Normalizamos a 16 kHz mono en segundo plano
        worker.execute {
            val out = File(raw.parentFile, raw.name.removePrefix("raw_"))
            val result = try { AudioConv.convert(raw, out); out } catch (e: Exception) { null }
            raw.delete()
            main.post { cb(result) }
        }
    }

    private fun dir() = File(app.cacheDir, "tts").apply { mkdirs() }

    private fun key(text: String, voice: String, rate: Float, pitch: Float): String {
        val md = MessageDigest.getInstance("MD5").digest("$voice|$rate|$pitch|$text".toByteArray())
        return md.joinToString("") { "%02x".format(it) }
    }

    fun voices(): List<String> =
        tts?.availableLanguages?.map { it.toLanguageTag() }?.sorted() ?: emptyList()

    /** Genera (o recupera de caché) el audio del texto. cb recibe null si falla. */
    fun synth(text: String, voice: String, rate: Float, pitch: Float, cb: (File?) -> Unit) {
        val k = key(text, voice, rate, pitch)
        val done = File(dir(), "$k.wav")
        if (done.exists() && done.length() > 44) { cb(done); return }
        val go = go@{
            val t = tts
            if (!ready || t == null) { cb(null); return@go }
            t.language = Locale.forLanguageTag(voice)
            t.setSpeechRate(rate)
            t.setPitch(pitch)
            val raw = File(dir(), "raw_$k.wav")
            val id = "$k-${System.nanoTime()}"
            synchronized(callbacks) { callbacks[id] = raw to cb }
            if (t.synthesizeToFile(text, Bundle(), raw, id) != TextToSpeech.SUCCESS) {
                synchronized(callbacks) { callbacks.remove(id) }
                cb(null)
            }
        }
        if (!initDone) pending += go else go()
    }

    fun clearCache() { dir().listFiles()?.forEach { it.delete() } }
}
