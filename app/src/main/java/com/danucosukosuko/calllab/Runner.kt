package com.danucosukosuko.calllab

import android.os.Handler
import android.os.Looper
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** A dónde va el audio del guion: una llamada SIP, el altavoz del móvil… */
interface Output {
    fun play(file: java.io.File, onDone: () -> Unit)
    fun stopPlayback()
    fun sendDtmf(digits: String)
    fun hangup()
}

/**
 * Ejecuta un guion: reproduce voz y audios, escucha las teclas y salta entre nodos.
 * Todo corre en el hilo principal.
 */
class Runner(
    private val script: Script,
    private val out: Output,
    private val vars: MutableMap<String, String> = mutableMapOf(),
    private val onNode: (String) -> Unit = {},
    private val onEnd: () -> Unit = {},
) {
    private val h = Handler(Looper.getMainLooper())
    private var gen = 0
    private var node: Node? = null
    private var idx = 0
    private var buffer = ""
    private var collect: Pair<Int, StringBuilder>? = null
    private var waitingKeys = false
    private var finished = false
    private var timer: Runnable? = null
    private var visits = 0

    val currentNode: String? get() = node?.name

    fun start() {
        vars.putIfAbsent("numero", "")
        val first = script.first ?: return finish("guion vacío")
        enter(first.name)
    }

    fun stop() {
        if (finished) return
        finished = true
        gen++
        cancelTimer()
        out.stopPlayback()
        Log.add("■ Guion detenido")
    }

    private fun finish(why: String) {
        if (finished) return
        finished = true
        gen++
        cancelTimer()
        Log.add("■ Fin del guion ($why)")
        onEnd()
    }

    private fun enter(name: String) {
        if (finished) return
        val n = script.nodes[name] ?: return finish("no existe [$name]")
        // Protección contra bucles infinitos sin pausas
        if (++visits > 500) return finish("demasiados saltos")
        gen++
        cancelTimer()
        out.stopPlayback()
        node = n; idx = 0; buffer = ""; collect = null; waitingKeys = false
        Log.add("→ [${n.name}]")
        onNode(n.name)
        next()
    }

    private fun next() {
        if (finished) return
        val n = node ?: return
        val g = gen
        if (idx >= n.steps.size) return endOfNode(n)
        when (val s = n.steps[idx++]) {
            is Step.Say -> {
                val text = fill(s.text)
                Log.add("🗣 $text")
                Tts.synth(text, script.voice, script.rate, script.pitch) { f ->
                    if (g != gen) return@synth
                    if (f == null) { Log.add("⚠ No se pudo generar la voz (línea ${s.line})"); next() }
                    else out.play(f) { if (g == gen) next() }
                }
            }
            is Step.Play -> {
                val f = Storage.audio(s.file)
                if (f == null) { Log.add("⚠ No encuentro el audio «${s.file}» (línea ${s.line})"); next() }
                else { Log.add("🔊 ${f.name}"); out.play(f) { if (g == gen) next() } }
            }
            is Step.Pause -> stepLater((s.seconds * 1000).toLong()) { if (g == gen) next() }
            is Step.SendDtmf -> {
                Log.add("⌨ Enviando teclas ${s.digits}")
                out.sendDtmf(s.digits)
                stepLater(300L * s.digits.length + 300) { if (g == gen) next() }
            }
            is Step.Collect -> {
                collect = s.count to StringBuilder()
                armTimeout { endCollect() }
            }
            is Step.Goto -> enter(s.node)
            is Step.Hangup -> { finish("colgar"); out.hangup() }
        }
    }

    private fun endCollect() {
        val c = collect ?: return
        collect = null
        cancelTimer()
        vars["teclas"] = c.second.toString()
        Log.add("✔ Recogido: «${c.second}»")
        next()
    }

    private fun endOfNode(n: Node) {
        when {
            n.hasKeyRules -> {
                waitingKeys = true
                armTimeout { onTimeout() }
            }
            n.noInput != null -> enter(n.noInput!!)
            else -> { finish("fin del nodo [${n.name}]"); out.hangup() }
        }
    }

    private fun onTimeout() {
        val n = node ?: return
        Log.add("⏱ Sin respuesta")
        if (n.noInput != null) enter(n.noInput!!) else { finish("sin respuesta"); out.hangup() }
    }

    /** Llega una tecla del otro lado (o del teclado de prueba). */
    fun onDigit(c: Char) {
        if (finished) return
        Log.add("☎ Tecla $c")
        vars["tecla"] = c.toString()
        val col = collect
        if (col != null) {
            if (c == '#') { endCollect(); return }
            col.second.append(c)
            if (col.second.length >= col.first) endCollect() else armTimeout { endCollect() }
            return
        }
        val n = node ?: return
        if (!n.hasKeyRules) return
        buffer += c
        val exact = n.rules[buffer]
        when {
            exact != null -> { vars["tecla"] = buffer; enter(exact) }
            n.rules.keys.any { it.startsWith(buffer) } -> {
                // Secuencia a medias: le damos unos segundos para seguir marcando
                armTimeout { if (n.invalid != null) enter(n.invalid!!) else onTimeout() }
            }
            n.anyKey != null -> { vars["tecla"] = buffer; enter(n.anyKey!!) }
            n.invalid != null -> enter(n.invalid!!)
            else -> { buffer = ""; if (waitingKeys) armTimeout { onTimeout() } }
        }
    }

    private fun fill(t: String): String {
        val now = Date()
        val v = HashMap(vars)
        v["hora"] = SimpleDateFormat("H:mm", Locale("es", "ES")).format(now)
        v["fecha"] = SimpleDateFormat("EEEE d 'de' MMMM", Locale("es", "ES")).format(now)
        var r = t
        for ((k, value) in v) r = r.replace("{$k}", value.toSpokenDigits())
        return r
    }

    /** "1234" → "1 2 3 4" para que la voz lo lea cifra a cifra. */
    private fun String.toSpokenDigits(): String =
        if (length > 2 && all { it.isDigit() || it == '*' || it == '#' }) toList().joinToString(" ") else this

    private fun timeoutMs(): Long = (((node?.timeout ?: script.timeout).coerceAtLeast(1.0)) * 1000).toLong()

    private fun armTimeout(action: () -> Unit) {
        val g = gen
        later(timeoutMs()) { if (g == gen) action() }
    }

    /** Temporizador de espera de teclas (se rearma con cada tecla). */
    private fun later(ms: Long, action: () -> Unit) {
        timer?.let { h.removeCallbacks(it) }
        val r = Runnable { timer = null; action() }
        timer = r
        h.postDelayed(r, ms)
    }

    /** Temporizador de los pasos (pausas, envío de teclas): independiente del de teclas. */
    private var stepTimer: Runnable? = null
    private fun stepLater(ms: Long, action: () -> Unit) {
        stepTimer?.let { h.removeCallbacks(it) }
        val r = Runnable { stepTimer = null; action() }
        stepTimer = r
        h.postDelayed(r, ms)
    }

    private fun cancelTimer() {
        timer?.let { h.removeCallbacks(it) }; timer = null
        stepTimer?.let { h.removeCallbacks(it) }; stepTimer = null
    }
}
