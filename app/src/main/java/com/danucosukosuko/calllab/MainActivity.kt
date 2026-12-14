package com.danucosukosuko.calllab

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.GridLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import com.danucosukosuko.calllab.Ui.dp
import java.io.File
import java.util.concurrent.Executors
import org.linphone.core.Call

class MainActivity : Activity() {

    private enum class Tab(val label: String) { CALL("Llamar"), SCRIPTS("Guiones"), AUDIOS("Audios"), SETTINGS("Ajustes"), LOG("Registro") }

    private var tab = Tab.CALL
    private lateinit var tabBar: LinearLayout
    private lateinit var content: LinearLayout
    private val h = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private var preview: MediaPlayer? = null

    // Vistas dinámicas de la pestaña Llamar
    private var regText: TextView? = null
    private var callPanel: LinearLayout? = null
    private var callState: TextView? = null
    private var callLog: TextView? = null
    private var speakerBtn: android.widget.Button? = null
    private var listenBtn: android.widget.Button? = null
    private var logView: TextView? = null

    private val phoneListener: () -> Unit = { refreshCall() }
    private val logListener: () -> Unit = { refreshCall(); logView?.text = Log.text() }
    private val ticker = object : Runnable { override fun run() { refreshCall(); h.postDelayed(this, 1000) } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Ui.BG)
            setPadding(0, dp(24), 0, 0)
        }
        root.addView(Ui.text(this, "CallLab", 26f, Ui.TEXT, true).apply { setPadding(dp(16), 0, dp(16), dp(8)) })
        tabBar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(12), 0, dp(12), dp(8)) }
        root.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(tabBar) })
        content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(8), dp(16), dp(32)) }
        root.addView(ScrollView(this).apply { addView(content) }, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)

        val perms = mutableListOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.CALL_PHONE)
        if (Build.VERSION.SDK_INT >= 33) perms += Manifest.permission.POST_NOTIFICATIONS
        val missing = perms.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) requestPermissions(missing.toTypedArray(), 1)
        show(Tab.CALL)
    }

    override fun onResume() {
        super.onResume()
        Phone.listen(phoneListener); Log.listen(logListener); h.post(ticker)
        if (tab == Tab.SCRIPTS || tab == Tab.AUDIOS) show(tab)
    }

    override fun onPause() {
        Phone.unlisten(phoneListener); Log.unlisten(logListener); h.removeCallbacks(ticker)
        preview?.release(); preview = null
        super.onPause()
    }

    private fun show(t: Tab) {
        tab = t
        tabBar.removeAllViews()
        for (x in Tab.values()) {
            tabBar.addView(Ui.button(this, x.label, if (x == t) Ui.ORANGE else Ui.CARD, 14f) { show(x) },
                LinearLayout.LayoutParams(-2, dp(40)).apply { marginEnd = dp(6) })
        }
        content.removeAllViews()
        regText = null; callPanel = null; logView = null
        when (t) {
            Tab.CALL -> buildCall()
            Tab.SCRIPTS -> buildScripts()
            Tab.AUDIOS -> buildAudios()
            Tab.SETTINGS -> buildSettings()
            Tab.LOG -> buildLog()
        }
    }

    // ================= Helpers =================

    private fun card(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = Ui.rounded(this@MainActivity, Ui.CARD, 16)
        setPadding(dp(14), dp(12), dp(14), dp(12))
    }.also { content.addView(it, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) }) }

    private fun field(hint: String, value: String = "", type: Int = InputType.TYPE_CLASS_TEXT) = EditText(this).apply {
        setText(value); this.hint = hint
        setTextColor(Ui.TEXT); setHintTextColor(Ui.MUTED)
        inputType = type
        background = Ui.rounded(this@MainActivity, Ui.BG, 10)
        setPadding(dp(12), dp(10), dp(12), dp(10))
    }

    private fun lp(top: Int = 8, h: Int = -2) = LinearLayout.LayoutParams(-1, h).apply { topMargin = dp(top) }

    private fun switch(label: String, value: Boolean, onChange: (Boolean) -> Unit) = Switch(this).apply {
        text = label; isChecked = value; setTextColor(Ui.TEXT); textSize = 15f
        setOnCheckedChangeListener { _, b -> onChange(b) }
    }

    private fun chooseScript(allowNone: Boolean, onPick: (String?) -> Unit) {
        val list = Storage.scripts()
        val items = (if (allowNone) listOf("(ninguno: lo controlo yo)") else emptyList()) + list
        AlertDialog.Builder(this).setTitle("Elige un guion")
            .setItems(items.toTypedArray()) { _, i -> onPick(if (allowNone && i == 0) null else items[i]) }
            .show()
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    // ================= Llamar =================

    private fun buildCall() {
        val st = card()
        regText = Ui.text(this, Phone.registration, 15f, Ui.TEXT, true)
        st.addView(regText)
        val ip = Phone.localIp()
        st.addView(Ui.text(this, if (ip.isNotEmpty()) "Tu IP (para llamadas directas en la WiFi): $ip" else "Sin red local", 13f, Ui.MUTED))

        // --- Panel de llamada en curso ---
        val panel = card().apply { background = Ui.rounded(this@MainActivity, 0xFF1F3B2E.toInt(), 16) }
        callPanel = panel
        callState = Ui.text(this, "", 17f, Ui.TEXT, true); panel.addView(callState)
        val row1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row1.addView(Ui.button(this, "Colgar", Ui.RED) { Phone.hangup() }, LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginEnd = dp(6) })
        speakerBtn = Ui.button(this, "Altavoz", Ui.CARD) { Phone.setSpeaker(!Phone.isSpeaker()) }
        row1.addView(speakerBtn, LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginEnd = dp(6) })
        listenBtn = Ui.button(this, "Escuchar", Ui.CARD) { Phone.setListen(!Phone.isListening()) }
        row1.addView(listenBtn, LinearLayout.LayoutParams(0, dp(48), 1f))
        panel.addView(row1, lp(10))
        val row2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row2.addView(Ui.button(this, "▶ Lanzar guion", Ui.BLUE) {
            chooseScript(false) { it?.let { n -> Phone.runScript(n) } }
        }, LinearLayout.LayoutParams(0, dp(46), 1f).apply { marginEnd = dp(6) })
        row2.addView(Ui.button(this, "■ Parar guion", Ui.CARD) { Phone.stopScript() }, LinearLayout.LayoutParams(0, dp(46), 1f))
        panel.addView(row2, lp(8))

        // Decir algo a mano con voz sintética
        val sayRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val sayField = field("Escribe y se dice en la llamada…")
        sayRow.addView(sayField, LinearLayout.LayoutParams(0, -2, 1f))
        sayRow.addView(Ui.button(this, "Decir", Ui.ORANGE) {
            val t = sayField.text.toString(); if (t.isNotBlank()) { Phone.sayNow(t); sayField.setText("") }
        }, LinearLayout.LayoutParams(dp(80), dp(48)).apply { marginStart = dp(6) })
        panel.addView(sayRow, lp(10))

        // Botonera de audios
        val audios = Storage.audios()
        if (audios.isNotEmpty()) {
            panel.addView(Ui.text(this, "Audios", 13f, Ui.MUTED), lp(10))
            val g = GridLayout(this).apply { columnCount = 2 }
            for (f in audios) g.addView(Ui.button(this, f.nameWithoutExtension, Ui.CARD, 13f) { Phone.playNow(f) },
                GridLayout.LayoutParams(GridLayout.spec(GridLayout.UNDEFINED), GridLayout.spec(GridLayout.UNDEFINED, 1f)).apply {
                    width = 0; height = dp(42); setMargins(dp(3), dp(3), dp(3), dp(3))
                })
            panel.addView(g, lp(4))
        }

        // Teclado para enviar tonos
        panel.addView(Ui.text(this, "Enviar teclas", 13f, Ui.MUTED), lp(10))
        val kp = GridLayout(this).apply { columnCount = 6 }
        for (k in "123456789*0#") kp.addView(Ui.button(this, k.toString(), Ui.CARD, 16f) { Phone.sendDtmf(k.toString()) },
            GridLayout.LayoutParams(GridLayout.spec(GridLayout.UNDEFINED), GridLayout.spec(GridLayout.UNDEFINED, 1f)).apply {
                width = 0; height = dp(42); setMargins(dp(2), dp(2), dp(2), dp(2))
            })
        panel.addView(kp, lp(4))
        callLog = TextView(this).apply { textSize = 12f; setTextColor(Ui.MUTED); typeface = Typeface.MONOSPACE }
        panel.addView(callLog, lp(10))

        // --- Nueva llamada ---
        val c = card()
        c.addView(Ui.text(this, "Nueva llamada", 18f, Ui.TEXT, true))
        val modes = listOf("sip" to "Cuenta SIP", "ip" to "IP directa", "sim" to "SIM (exp.)")
        val modeRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val target = field("", Cfg.lastNumber, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        val modeHelp = Ui.text(this, "", 13f, Ui.MUTED)
        fun paintModes() {
            modeRow.removeAllViews()
            for ((id, label) in modes) modeRow.addView(Ui.button(this, label, if (Cfg.mode == id) Ui.ORANGE else Ui.BG, 13f) {
                Cfg.mode = id; paintModes()
            }, LinearLayout.LayoutParams(0, dp(42), 1f).apply { marginEnd = dp(4) })
            target.hint = when (Cfg.mode) { "ip" -> "IP del otro móvil, ej. 192.168.1.40"; "sim" -> "Número de teléfono"; else -> "Número o sip:usuario@dominio" }
            modeHelp.text = when (Cfg.mode) {
                "ip" -> "Llama a otro móvil con CallLab en la misma WiFi. Gratis y sin cuenta: ideal para probar."
                "sim" -> "Experimental: llama con tu SIM. Pon el altavoz y pulsa ▶ en la notificación cuando descuelguen. No detecta teclas."
                else -> "Llama a cualquier teléfono a través de tu operador VoIP (configúralo en Ajustes)."
            }
        }
        paintModes()
        c.addView(modeRow, lp(8))
        c.addView(modeHelp, lp(6))
        c.addView(target, lp(8))
        val scriptBtn = Ui.button(this, "", Ui.BG, 14f) {}
        fun paintScript() { scriptBtn.text = "Guion: " + Cfg.outScript.ifBlank { "ninguno (control manual)" } + "  ▾" }
        scriptBtn.setOnClickListener { chooseScript(true) { Cfg.outScript = it ?: ""; paintScript() } }
        paintScript()
        c.addView(scriptBtn, lp(8, dp(44)))
        c.addView(Ui.button(this, "Llamar", Ui.GREEN, 18f) {
            val t = target.text.toString().trim()
            Cfg.lastNumber = t
            val script = Cfg.outScript.ifBlank { null }
            val err = when (Cfg.mode) {
                "sim" -> if (script == null) "En modo SIM tienes que elegir un guion" else SimMode.call(this, t, script)
                "ip" -> Phone.dial(t, script, direct = true)
                else -> Phone.dial(t, script, direct = false)
            }
            if (err != null) toast(err)
        }, lp(10, dp(54)))

        // --- Contestador ---
        val a = card()
        a.addView(Ui.text(this, "Contestador automático", 18f, Ui.TEXT, true))
        a.addView(Ui.text(this, "Contesta las llamadas que entren por SIP o por IP y ejecuta un guion (centralita, encuestas, bots…).", 13f, Ui.MUTED))
        val autoBtn = Ui.button(this, "", Ui.BG, 14f) {}
        fun paintAuto() { autoBtn.text = "Guion: " + Cfg.autoScript.ifBlank { "elige uno" } + "  ▾" }
        autoBtn.setOnClickListener { chooseScript(false) { Cfg.autoScript = it ?: ""; paintAuto() } }
        paintAuto()
        a.addView(switch("Activado", Cfg.autoAnswer) {
            if (it && Cfg.autoScript.isBlank()) toast("Elige antes un guion")
            Cfg.autoAnswer = it
            if (it) LabService.start(this) else if (Phone.call == null) LabService.stop(this)
        }, lp(8))
        a.addView(autoBtn, lp(8, dp(44)))
        val delay = field("Segundos antes de contestar", Cfg.autoDelay.toString(), InputType.TYPE_CLASS_NUMBER)
        delay.setOnFocusChangeListener { _, f -> if (!f) Cfg.autoDelay = delay.text.toString().toIntOrNull()?.coerceIn(0, 60) ?: 2 }
        a.addView(Ui.text(this, "Segundos de espera antes de descolgar", 13f, Ui.MUTED), lp(8))
        a.addView(delay, lp(4))

        // --- Opciones de audio ---
        val o = card()
        o.addView(Ui.text(this, "Audio", 18f, Ui.TEXT, true))
        o.addView(switch("Usar también el micrófono", Cfg.useMic) { Phone.setUseMic(it) }, lp(8))
        o.addView(Ui.text(this, "Apagado: el otro lado solo oye los audios y la voz sintética.", 13f, Ui.MUTED))
        o.addView(switch("Grabar las llamadas", Cfg.record) { Cfg.record = it }, lp(8))
        o.addView(Ui.text(this, "Se guardan en Música/CallLab. Avisa a quien llames si grabas.", 13f, Ui.MUTED))

        refreshCall()
    }

    private fun refreshCall() {
        regText?.text = Phone.registration
        val panel = callPanel ?: return
        val call = Phone.call
        panel.visibility = if (call == null) View.GONE else View.VISIBLE
        if (call == null) return
        val who = call.remoteAddress.displayName ?: call.remoteAddress.username ?: call.remoteAddress.asStringUriOnly()
        val st = when (call.state) {
            Call.State.IncomingReceived -> "📲 Entrante"
            Call.State.OutgoingInit, Call.State.OutgoingProgress -> "Llamando…"
            Call.State.OutgoingRinging, Call.State.OutgoingEarlyMedia -> "Sonando…"
            Call.State.StreamsRunning, Call.State.Connected -> "En curso · ${call.duration / 60}:${"%02d".format(call.duration % 60)}"
            Call.State.Paused, Call.State.PausedByRemote -> "En espera"
            else -> call.state.name
        }
        val node = Phone.runner?.currentNode?.let { "\nGuion «${Phone.currentScriptName}» → [$it]" } ?: ""
        callState?.text = "$who\n$st$node"
        speakerBtn?.background = Ui.rounded(this, if (Phone.isSpeaker()) Ui.BLUE else Ui.CARD, 14)
        listenBtn?.background = Ui.rounded(this, if (Phone.isListening()) Ui.BLUE else Ui.CARD, 14)
        callLog?.text = Log.text().lines().take(8).joinToString("\n")
        if (call.state == Call.State.IncomingReceived && !Cfg.autoAnswer) {
            callState?.append("\n(pulsa Lanzar guion o contesta abajo)")
            if (panel.findViewWithTag<View>("answer") == null) {
                panel.addView(Ui.button(this, "Contestar", Ui.GREEN) { Phone.answer(call) }.apply { tag = "answer" }, 1, lp(8, dp(48)))
            }
        } else panel.findViewWithTag<View>("answer")?.let { panel.removeView(it) }
    }

    // ================= Guiones =================

    private fun buildScripts() {
        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        top.addView(Ui.button(this, "+ Nuevo guion", Ui.ORANGE) { newScript() }, LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginEnd = dp(6) })
        top.addView(Ui.button(this, "Cómo se escriben", Ui.CARD) { EditorActivity.showHelp(this) }, LinearLayout.LayoutParams(0, dp(48), 1f))
        content.addView(top, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) })
        for (name in Storage.scripts()) {
            val c = card()
            c.addView(Ui.text(this, name, 17f, Ui.TEXT, true))
            val status = try { val s = ScriptParser.parse(Storage.loadScript(name)); "✔ ${s.nodes.size} nodos" } catch (e: ScriptError) { "⚠ ${e.message}" }
            c.addView(Ui.text(this, status, 13f, if (status.startsWith("✔")) Ui.MUTED else Ui.ORANGE))
            val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            r.addView(Ui.button(this, "Editar", Ui.BG, 14f) { EditorActivity.open(this, name, false) }, LinearLayout.LayoutParams(0, dp(42), 1f).apply { marginEnd = dp(4) })
            r.addView(Ui.button(this, "Probar aquí", Ui.BLUE, 14f) { EditorActivity.open(this, name, true) }, LinearLayout.LayoutParams(0, dp(42), 1f).apply { marginEnd = dp(4) })
            r.addView(Ui.button(this, "Borrar", Ui.BG, 14f) {
                AlertDialog.Builder(this).setMessage("¿Borrar «$name»?")
                    .setPositiveButton("Borrar") { _, _ -> Storage.deleteScript(name); show(Tab.SCRIPTS) }
                    .setNegativeButton("Cancelar", null).show()
            }, LinearLayout.LayoutParams(0, dp(42), 1f))
            c.addView(r, lp(8))
        }
    }

    private fun newScript() {
        val f = field("Nombre del guion")
        AlertDialog.Builder(this).setTitle("Nuevo guion").setView(f)
            .setPositiveButton("Crear") { _, _ ->
                val name = Storage.safe(f.text.toString())
                Storage.saveScript(name, "voz: es-ES\nespera: 8\n\n[inicio]\ndecir: Hola, esto es CallLab.\ncolgar\n")
                EditorActivity.open(this, name, false)
            }.setNegativeButton("Cancelar", null).show()
    }

    // ================= Audios =================

    private fun buildAudios() {
        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        top.addView(Ui.button(this, "+ Importar audio", Ui.ORANGE) {
            @Suppress("DEPRECATION")
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).setType("audio/*").addCategory(Intent.CATEGORY_OPENABLE), REQ_AUDIO)
        }, LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginEnd = dp(6) })
        top.addView(Ui.button(this, "+ Crear con voz", Ui.BLUE) { ttsToAudio() }, LinearLayout.LayoutParams(0, dp(48), 1f))
        content.addView(top, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
        content.addView(Ui.text(this, "Úsalos en los guiones con «audio: nombre» o desde la botonera durante la llamada. Se convierten solos a un formato apto para llamadas.", 13f, Ui.MUTED),
            LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) })
        val list = Storage.audios()
        if (list.isEmpty()) content.addView(Ui.text(this, "Todavía no hay audios.", 15f, Ui.MUTED))
        for (f in list) {
            val c = card()
            val secs = (f.length() - 44) / (AudioConv.RATE * 2)
            c.addView(Ui.text(this, f.nameWithoutExtension, 16f, Ui.TEXT, true))
            c.addView(Ui.text(this, "${secs / 60}:${"%02d".format(secs % 60)}", 13f, Ui.MUTED))
            val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            r.addView(Ui.button(this, "▶ Escuchar", Ui.BG, 14f) {
                preview?.release()
                preview = MediaPlayer().apply { setDataSource(f.absolutePath); prepare(); start() }
            }, LinearLayout.LayoutParams(0, dp(40), 1f).apply { marginEnd = dp(4) })
            r.addView(Ui.button(this, "Borrar", Ui.BG, 14f) {
                AlertDialog.Builder(this).setMessage("¿Borrar «${f.nameWithoutExtension}»?")
                    .setPositiveButton("Borrar") { _, _ -> f.delete(); show(Tab.AUDIOS) }
                    .setNegativeButton("Cancelar", null).show()
            }, LinearLayout.LayoutParams(0, dp(40), 1f))
            c.addView(r, lp(8))
        }
    }

    private fun ttsToAudio() {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0) }
        val name = field("Nombre (ej. bienvenida)")
        val text = field("Texto que dirá la voz").apply { minLines = 3 }
        box.addView(name); box.addView(text, lp(8))
        AlertDialog.Builder(this).setTitle("Crear audio con voz sintética").setView(box)
            .setPositiveButton("Crear") { _, _ ->
                val t = text.text.toString(); val n = Storage.safe(name.text.toString().ifBlank { t.take(20) })
                if (t.isBlank()) return@setPositiveButton
                Tts.synth(t, "es-ES", 1f, 1f) { f ->
                    if (f == null) toast("No se pudo generar la voz")
                    else { f.copyTo(File(Storage.audiosDir(), "$n.wav"), true); toast("Audio «$n» creado"); if (tab == Tab.AUDIOS) show(Tab.AUDIOS) }
                }
            }.setNegativeButton("Cancelar", null).show()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data ?: return
        if (requestCode != REQ_AUDIO || resultCode != RESULT_OK) return
        val display = displayName(uri).substringBeforeLast('.')
        val out = File(Storage.audiosDir(), Storage.safe(display) + ".wav")
        toast("Convirtiendo «$display»…")
        io.execute {
            val err = try { AudioConv.convert(this, uri, out); null } catch (e: Exception) { out.delete(); e.message ?: "error" }
            runOnUiThread {
                if (err == null) { toast("Audio «${out.nameWithoutExtension}» listo"); Log.add("🎵 Importado ${out.name}") }
                else toast("No se pudo convertir: $err")
                if (tab == Tab.AUDIOS) show(Tab.AUDIOS)
            }
        }
    }

    private fun displayName(uri: Uri): String {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) return it.getString(0) ?: "audio"
        }
        return "audio"
    }

    // ================= Ajustes =================

    private fun buildSettings() {
        val c = card()
        c.addView(Ui.text(this, "Cuenta SIP", 18f, Ui.TEXT, true))
        c.addView(Ui.text(this, "Los datos te los da tu operador VoIP (Zadarma, Netelip, Vozelia, la centralita de la emisora…).", 13f, Ui.MUTED))
        val user = field("Usuario SIP", Cfg.sipUser)
        val pass = field("Contraseña", Cfg.sipPass, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        val domain = field("Dominio / servidor (ej. sip.zadarma.com)", Cfg.sipDomain, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        val proxy = field("Proxy (opcional)", Cfg.sipProxy, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        val name = field("Nombre que verán (opcional)", Cfg.displayName)
        for (v in listOf(user, pass, domain, proxy, name)) c.addView(v, lp(8))
        val tr = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun paintTr() {
            tr.removeAllViews()
            for (t in listOf("UDP", "TCP", "TLS")) tr.addView(Ui.button(this, t, if (Cfg.sipTransport == t) Ui.ORANGE else Ui.BG, 14f) {
                Cfg.sipTransport = t; paintTr()
            }, LinearLayout.LayoutParams(0, dp(40), 1f).apply { marginEnd = dp(4) })
        }
        paintTr()
        c.addView(Ui.text(this, "Transporte", 13f, Ui.MUTED), lp(10))
        c.addView(tr, lp(4))
        c.addView(Ui.button(this, "Guardar y conectar", Ui.GREEN) {
            Cfg.sipUser = user.text.toString(); Cfg.sipPass = pass.text.toString()
            Cfg.sipDomain = domain.text.toString(); Cfg.sipProxy = proxy.text.toString()
            Cfg.displayName = name.text.toString()
            Phone.applyAccount(); toast("Guardado. Mira el estado en la pestaña Llamar.")
        }, lp(12, dp(50)))

        val v = card()
        v.addView(Ui.text(this, "Voz sintética", 18f, Ui.TEXT, true))
        v.addView(Ui.text(this, "Usa el motor de voz del móvil. Para cambiar de voz o instalar más: Ajustes de Android → Accesibilidad → Salida de texto a voz. En cada guion puedes poner «voz: es-ES», «voz: en-US»…", 13f, Ui.MUTED))
        val test = field("Texto de prueba", "Hola, esto es una prueba de CallLab.")
        v.addView(test, lp(8))
        v.addView(Ui.button(this, "▶ Oír", Ui.BLUE) {
            Tts.synth(test.text.toString(), "es-ES", 1f, 1f) { f -> if (f != null) LocalOutput().play(f) {} else toast("No hay voz disponible") }
        }, lp(8, dp(44)))
        v.addView(Ui.button(this, "Borrar caché de voz", Ui.BG) { Tts.clearCache(); toast("Caché borrada") }, lp(8, dp(44)))
        val langs = Tts.voices()
        if (langs.isNotEmpty()) v.addView(Ui.text(this, "Idiomas instalados: " + langs.joinToString(", "), 12f, Ui.MUTED), lp(8))
    }

    // ================= Registro =================

    private fun buildLog() {
        val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        r.addView(Ui.button(this, "Copiar", Ui.CARD) {
            getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("CallLab", Log.text())); toast("Copiado")
        }, LinearLayout.LayoutParams(0, dp(44), 1f).apply { marginEnd = dp(6) })
        r.addView(Ui.button(this, "Borrar", Ui.CARD) { Log.clear() }, LinearLayout.LayoutParams(0, dp(44), 1f))
        content.addView(r)
        logView = TextView(this).apply {
            textSize = 12f; setTextColor(Ui.TEXT); typeface = Typeface.MONOSPACE; setTextIsSelectable(true)
            text = Log.text().ifBlank { "Aquí aparecerá todo: llamadas, teclas recibidas, nodos del guion…" }
            gravity = Gravity.START
        }
        content.addView(logView, lp(12))
    }

    companion object { private const val REQ_AUDIO = 7 }
}
