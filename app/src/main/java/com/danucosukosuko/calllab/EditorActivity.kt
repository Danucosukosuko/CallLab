package com.danucosukosuko.calllab

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.danucosukosuko.calllab.Ui.dp

/** Editor de guiones con comprobación y modo de prueba (teclado en pantalla + altavoz). */
class EditorActivity : Activity() {

    private lateinit var name: String
    private lateinit var editor: EditText
    private lateinit var status: TextView
    private lateinit var testPanel: LinearLayout
    private lateinit var testNode: TextView
    private lateinit var testLog: TextView
    private var runner: Runner? = null
    private var out: LocalOutput? = null
    private val logL: () -> Unit = { if (::testLog.isInitialized) testLog.text = Log.text().lines().take(10).joinToString("\n") }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        name = intent.getStringExtra("name") ?: "sin_nombre"
        val pad = dp(14)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setBackgroundColor(Ui.BG); setPadding(pad, dp(24), pad, pad)
        }
        root.addView(Ui.text(this, name, 22f, Ui.TEXT, true))

        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun b(label: String, color: Int, fn: () -> Unit) =
            bar.addView(Ui.button(this, label, color, 13f, fn), LinearLayout.LayoutParams(0, dp(42), 1f).apply { marginEnd = dp(4) })
        b("Guardar", Ui.GREEN) { save(true) }
        b("Probar", Ui.BLUE) { startTest() }
        b("+ Audio", Ui.CARD) { insertAudio() }
        b("Ayuda", Ui.CARD) { showHelp(this) }
        root.addView(bar, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })

        status = Ui.text(this, "", 13f, Ui.MUTED).apply { setPadding(0, dp(6), 0, dp(6)) }
        root.addView(status)

        // Panel de prueba
        testPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; visibility = View.GONE
            background = Ui.rounded(this@EditorActivity, 0xFF1F3B2E.toInt(), 14); setPadding(dp(10), dp(10), dp(10), dp(10))
        }
        testNode = Ui.text(this, "", 15f, Ui.TEXT, true)
        testPanel.addView(testNode)
        testPanel.addView(Ui.text(this, "Pulsa teclas como si fueras quien llama:", 12f, Ui.MUTED))
        val kp = GridLayout(this).apply { columnCount = 6 }
        for (k in "123456789*0#") kp.addView(Ui.button(this, k.toString(), Ui.CARD, 16f) { runner?.onDigit(k) },
            GridLayout.LayoutParams(GridLayout.spec(GridLayout.UNDEFINED), GridLayout.spec(GridLayout.UNDEFINED, 1f)).apply {
                width = 0; height = dp(42); setMargins(dp(2), dp(2), dp(2), dp(2))
            })
        testPanel.addView(kp)
        testPanel.addView(Ui.button(this, "■ Parar prueba", Ui.RED, 14f) { stopTest() }, LinearLayout.LayoutParams(-1, dp(40)).apply { topMargin = dp(6) })
        testLog = TextView(this).apply { textSize = 11f; setTextColor(Ui.MUTED); typeface = Typeface.MONOSPACE }
        testPanel.addView(testLog)
        root.addView(testPanel, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })

        editor = EditText(this).apply {
            setText(Storage.loadScript(name))
            typeface = Typeface.MONOSPACE; textSize = 14f
            setTextColor(Ui.TEXT); gravity = Gravity.TOP or Gravity.START
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            background = Ui.rounded(this@EditorActivity, Ui.CARD, 12)
            setPadding(dp(10), dp(10), dp(10), dp(10))
            setHorizontallyScrolling(false)
        }
        root.addView(ScrollView(this).apply { addView(editor) }, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        check()
        if (intent.getBooleanExtra("test", false)) startTest()
    }

    override fun onResume() { super.onResume(); Log.listen(logL) }
    override fun onPause() { save(false); Log.unlisten(logL); stopTest(); super.onPause() }

    private fun check(): Script? = try {
        ScriptParser.parse(editor.text.toString()).also {
            status.text = "✔ Correcto: ${it.nodes.size} nodos"; status.setTextColor(Ui.MUTED)
            val missing = it.audioFiles().filter { f -> Storage.audio(f) == null }
            if (missing.isNotEmpty()) { status.text = "⚠ Faltan audios: ${missing.joinToString()}"; status.setTextColor(Ui.ORANGE) }
        }
    } catch (e: ScriptError) {
        status.text = "⚠ ${e.message}"; status.setTextColor(Ui.ORANGE); null
    }

    private fun save(toast: Boolean) {
        Storage.saveScript(name, editor.text.toString())
        val s = check()
        if (toast) Toast.makeText(this, if (s != null) "Guardado" else "Guardado (con errores)", Toast.LENGTH_SHORT).show()
        // Pre-generamos la voz de los textos fijos para que en la llamada no haya esperas
        s?.staticTexts()?.forEach { Tts.synth(it, s.voice, s.rate, s.pitch) {} }
    }

    private fun startTest() {
        val s = check() ?: return
        stopTest()
        testPanel.visibility = View.VISIBLE
        val o = LocalOutput { testNode.text = "Prueba terminada (colgado)" }
        out = o
        Log.add("🧪 Probando «$name»")
        runner = Runner(s, o, mutableMapOf("numero" to "600123456"),
            onNode = { testNode.text = "Nodo actual: [$it]" },
            onEnd = { testNode.text = "Prueba terminada" }).also { it.start() }
    }

    private fun stopTest() {
        runner?.stop(); runner = null
        out?.stopPlayback(); out = null
    }

    private fun insertAudio() {
        val list = Storage.audios()
        if (list.isEmpty()) { Toast.makeText(this, "Importa antes audios en la pestaña Audios", Toast.LENGTH_LONG).show(); return }
        AlertDialog.Builder(this).setTitle("Insertar audio")
            .setItems(list.map { it.nameWithoutExtension }.toTypedArray()) { _, i ->
                val line = "audio: ${list[i].nameWithoutExtension}\n"
                val pos = editor.selectionStart.coerceAtLeast(0)
                val t = editor.text
                val atLineStart = pos == 0 || t[pos - 1] == '\n'
                t.insert(pos, if (atLineStart) line else "\n$line")
            }.show()
    }

    companion object {
        fun open(ctx: Context, name: String, test: Boolean) =
            ctx.startActivity(Intent(ctx, EditorActivity::class.java).putExtra("name", name).putExtra("test", test))

        fun showHelp(ctx: Context) {
            val tv = TextView(ctx).apply {
                typeface = Typeface.MONOSPACE; textSize = 12f; setTextIsSelectable(true)
                setPadding(ctx.dp(18), ctx.dp(10), ctx.dp(18), ctx.dp(10))
                text = HELP
            }
            AlertDialog.Builder(ctx).setTitle("Cómo se escriben los guiones")
                .setView(ScrollView(ctx).apply { addView(tv) })
                .setPositiveButton("Entendido", null).show()
        }

        private const val HELP = """Un guion es una lista de [nodos].
La llamada empieza en el primero.

CABECERA (opcional, arriba del todo)
  voz: es-ES        idioma de la voz
  velocidad: 1.0    0.5 lenta … 2.0 rápida
  tono: 1.0
  espera: 8         segundos esperando tecla

DENTRO DE UN NODO
  decir: texto      voz sintética
  audio: nombre     un audio importado
  pausa: 2          silencio (segundos)
  enviar: 123#      manda tonos al otro lado
  recoger: 4        guarda 4 teclas (o hasta #)
                    en {teclas}
  ir: nodo          salta a otro nodo
  colgar
  espera: 15        espera de este nodo

REGLAS (se pueden pulsar en cualquier
momento, aunque esté sonando algo)
  1 -> ventas
  123 -> secreto    secuencias de teclas
  cualquiera -> x   cualquier tecla
  otra -> error     tecla sin regla
  nada -> adios     no pulsa nada a tiempo

Si un nodo acaba sin reglas ni «ir»,
se cuelga.

VARIABLES EN LOS TEXTOS
  {tecla}  {teclas}  {numero}
  {hora}   {fecha}

COMENTARIOS
  // esto no se ejecuta

EJEMPLO
  [inicio]
  decir: Pulsa 1 para sí, 2 para no.
  1 -> si
  2 -> no
  nada -> inicio

  [si]
  audio: aplausos
  colgar

  [no]
  decir: Vaya. ¡Adiós!
  colgar
"""
    }
}
