package com.danucosukosuko.calllab

import android.content.ContentValues
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Archivos de la app: guiones, audios importados y grabaciones. */
object Storage {
    lateinit var app: Context

    fun init(ctx: Context) {
        app = ctx.applicationContext
        if (scriptsDir().listFiles().isNullOrEmpty()) saveScript("Centralita de ejemplo", ScriptParser.TEMPLATE)
    }

    fun scriptsDir() = File(app.filesDir, "guiones").apply { mkdirs() }
    fun audiosDir() = File(app.filesDir, "audios").apply { mkdirs() }
    fun recordingsDir() = File(app.filesDir, "grabaciones").apply { mkdirs() }

    fun scripts(): List<String> =
        scriptsDir().listFiles()?.filter { it.extension == "txt" }?.map { it.nameWithoutExtension }?.sorted() ?: emptyList()

    fun loadScript(name: String): String = File(scriptsDir(), "$name.txt").takeIf { it.exists() }?.readText() ?: ""
    fun saveScript(name: String, text: String) = File(scriptsDir(), "${safe(name)}.txt").writeText(text)
    fun deleteScript(name: String) = File(scriptsDir(), "$name.txt").delete()

    fun audios(): List<File> = audiosDir().listFiles()?.filter { it.extension == "wav" }?.sortedBy { it.name } ?: emptyList()

    /** Busca un audio por nombre, con o sin extensión, sin importar mayúsculas. */
    fun audio(name: String): File? {
        val base = name.trim().substringBeforeLast('.').lowercase(Locale.ROOT)
        return audios().firstOrNull { it.nameWithoutExtension.lowercase(Locale.ROOT) == base }
    }

    fun safe(name: String) = name.trim().replace(Regex("[^\\p{L}\\p{N} _-]"), "_").ifBlank { "sin_nombre" }

    fun newRecordingFile(peer: String): File {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).format(Date())
        return File(recordingsDir(), "llamada_${stamp}_${safe(peer).take(20)}.wav")
    }

    /** Copia una grabación a Música/CallLab para que se vea desde cualquier app de archivos. */
    fun publishRecording(f: File) {
        if (!f.exists() || f.length() <= 44) return
        Thread {
            try {
                val cv = ContentValues().apply {
                    put(MediaStore.Audio.Media.DISPLAY_NAME, f.name)
                    put(MediaStore.Audio.Media.MIME_TYPE, "audio/wav")
                    put(MediaStore.Audio.Media.RELATIVE_PATH, "Music/CallLab")
                }
                val uri = app.contentResolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, cv) ?: return@Thread
                app.contentResolver.openOutputStream(uri)?.use { os -> f.inputStream().use { it.copyTo(os) } }
                Handler(Looper.getMainLooper()).post { Log.add("💾 Grabación guardada en Música/CallLab/${f.name}") }
            } catch (e: Exception) {
                Handler(Looper.getMainLooper()).post { Log.add("⚠ No se pudo guardar la grabación: ${e.message}") }
            }
        }.start()
    }
}

/** Ajustes de la cuenta SIP y del comportamiento. */
object Cfg {
    private val p get() = Storage.app.getSharedPreferences("cfg", Context.MODE_PRIVATE)
    private fun s(k: String, d: String = "") = p.getString(k, d) ?: d
    private fun put(k: String, v: Any) = p.edit().apply {
        when (v) { is String -> putString(k, v); is Boolean -> putBoolean(k, v); is Int -> putInt(k, v) }
    }.apply()

    var sipUser: String get() = s("sip_user"); set(v) = put("sip_user", v)
    var sipPass: String get() = s("sip_pass"); set(v) = put("sip_pass", v)
    var sipDomain: String get() = s("sip_domain"); set(v) = put("sip_domain", v)
    var sipProxy: String get() = s("sip_proxy"); set(v) = put("sip_proxy", v)
    var sipTransport: String get() = s("sip_transport", "UDP"); set(v) = put("sip_transport", v)
    var displayName: String get() = s("display_name", "CallLab"); set(v) = put("display_name", v)

    var mode: String get() = s("mode", "sip"); set(v) = put("mode", v) // sip | ip | sim
    var lastNumber: String get() = s("last_number"); set(v) = put("last_number", v)
    var outScript: String get() = s("out_script"); set(v) = put("out_script", v)

    var autoAnswer: Boolean get() = p.getBoolean("auto_answer", false); set(v) = put("auto_answer", v)
    var autoScript: String get() = s("auto_script"); set(v) = put("auto_script", v)
    var autoDelay: Int get() = p.getInt("auto_delay", 2); set(v) = put("auto_delay", v)

    var useMic: Boolean get() = p.getBoolean("use_mic", false); set(v) = put("use_mic", v)
    var record: Boolean get() = p.getBoolean("record", false); set(v) = put("record", v)
}

/** Registro de eventos que se ve en pantalla. */
object Log {
    private val lines = ArrayDeque<String>()
    private val listeners = mutableSetOf<() -> Unit>()
    private val fmt = SimpleDateFormat("HH:mm:ss", Locale.ROOT)

    fun add(msg: String) {
        synchronized(lines) {
            lines.addLast("${fmt.format(Date())}  $msg")
            while (lines.size > 400) lines.removeFirst()
        }
        Handler(Looper.getMainLooper()).post { listeners.toList().forEach { it() } }
    }

    fun text(): String = synchronized(lines) { lines.reversed().joinToString("\n") }
    fun clear() { synchronized(lines) { lines.clear() }; add("Registro borrado") }
    fun listen(l: () -> Unit) { listeners += l }
    fun unlisten(l: () -> Unit) { listeners -= l }
}
