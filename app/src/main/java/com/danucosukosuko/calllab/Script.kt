package com.danucosukosuko.calllab

import java.text.Normalizer
import java.util.Locale

/*
 * Lenguaje de guiones de CallLab (en español, una orden por línea):
 *
 *   voz: es-ES            (cabecera, opcional)
 *   velocidad: 1.0
 *   tono: 1.0
 *   espera: 8             (segundos que se esperan teclas por defecto)
 *
 *   [inicio]
 *   decir: Hola, pulsa 1 o 2
 *   audio: sintonia.wav
 *   pausa: 2
 *   enviar: 1234          (manda tonos DTMF al otro lado)
 *   recoger: 4            (recoge 4 teclas, o hasta # → {teclas})
 *   ir: otro_nodo
 *   colgar
 *   espera: 10            (cambia la espera de este nodo)
 *   1 -> nodo             (reglas: tecla o secuencia → nodo)
 *   cualquiera -> nodo
 *   otra -> nodo          (tecla que no encaja en ninguna regla)
 *   nada -> nodo          (no pulsa nada a tiempo)
 *
 * Variables en los textos: {tecla} {teclas} {numero} {hora} {fecha}
 * Comentarios: líneas que empiezan por //
 */

sealed class Step {
    abstract val line: Int
    data class Say(val text: String, override val line: Int) : Step()
    data class Play(val file: String, override val line: Int) : Step()
    data class Pause(val seconds: Double, override val line: Int) : Step()
    data class SendDtmf(val digits: String, override val line: Int) : Step()
    data class Collect(val count: Int, override val line: Int) : Step()
    data class Goto(val node: String, override val line: Int) : Step()
    data class Hangup(override val line: Int) : Step()
}

class Node(val name: String, val line: Int) {
    val steps = mutableListOf<Step>()
    val rules = LinkedHashMap<String, String>() // tecla/secuencia → nodo
    var anyKey: String? = null
    var invalid: String? = null
    var noInput: String? = null
    var timeout: Double? = null
    val hasKeyRules get() = rules.isNotEmpty() || anyKey != null
}

class Script(
    val nodes: LinkedHashMap<String, Node>,
    val voice: String,
    val rate: Float,
    val pitch: Float,
    val timeout: Double,
) {
    val first: Node? get() = nodes.values.firstOrNull()

    /** Todos los textos fijos (sin variables), para pre-generar la voz. */
    fun staticTexts(): List<String> = nodes.values.flatMap { n ->
        n.steps.filterIsInstance<Step.Say>().map { it.text }.filter { !it.contains('{') }
    }

    fun audioFiles(): List<String> = nodes.values.flatMap { n ->
        n.steps.filterIsInstance<Step.Play>().map { it.file }
    }
}

class ScriptError(val line: Int, msg: String) : Exception("Línea $line: $msg")

object ScriptParser {

    private fun norm(s: String): String =
        Normalizer.normalize(s.trim().lowercase(Locale.ROOT), Normalizer.Form.NFD)
            .replace(Regex("\\p{Mn}+"), "")

    fun parse(src: String): Script {
        val nodes = LinkedHashMap<String, Node>()
        var voice = "es-ES"
        var rate = 1.0f
        var pitch = 1.0f
        var timeout = 8.0
        var cur: Node? = null

        src.lines().forEachIndexed { idx, raw ->
            val ln = idx + 1
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("//")) return@forEachIndexed

            // Nodo
            if (line.startsWith("[") && line.endsWith("]")) {
                val name = norm(line.substring(1, line.length - 1))
                if (name.isEmpty()) throw ScriptError(ln, "el nodo no tiene nombre")
                if (nodes.containsKey(name)) throw ScriptError(ln, "el nodo [$name] está repetido")
                cur = Node(name, ln).also { nodes[name] = it }
                return@forEachIndexed
            }

            // Regla: "1 -> nodo"
            if (line.contains("->")) {
                val n = cur ?: throw ScriptError(ln, "las reglas tienen que ir dentro de un [nodo]")
                val (k, v) = line.split("->", limit = 2).map { it.trim() }
                val target = norm(v)
                if (target.isEmpty()) throw ScriptError(ln, "falta el nodo de destino")
                when (norm(k)) {
                    "cualquiera", "cualquier tecla" -> n.anyKey = target
                    "otra", "otra tecla", "invalida", "error" -> n.invalid = target
                    "nada", "sin respuesta", "tiempo", "timeout" -> n.noInput = target
                    else -> {
                        val key = k.replace(" ", "")
                        if (key.isEmpty() || !key.all { it in "0123456789*#" }) {
                            throw ScriptError(ln, "«$k» no es una tecla válida (usa 0-9, * o #)")
                        }
                        n.rules[key] = target
                    }
                }
                return@forEachIndexed
            }

            val colon = line.indexOf(':')
            val cmd = norm(if (colon >= 0) line.substring(0, colon) else line)
            val arg = if (colon >= 0) line.substring(colon + 1).trim() else ""

            fun num(): Double = arg.replace(',', '.').toDoubleOrNull()
                ?: throw ScriptError(ln, "«$arg» no es un número")

            val node = cur
            if (node == null) {
                when (cmd) {
                    "voz" -> voice = arg
                    "velocidad" -> rate = num().toFloat()
                    "tono" -> pitch = num().toFloat()
                    "espera" -> timeout = num()
                    else -> throw ScriptError(ln, "antes del primer [nodo] solo puede ir voz, velocidad, tono o espera")
                }
                return@forEachIndexed
            }

            val step: Step? = when (cmd) {
                "decir", "di", "texto" -> {
                    if (arg.isEmpty()) throw ScriptError(ln, "falta el texto que decir")
                    Step.Say(arg, ln)
                }
                "audio", "reproducir", "sonido" -> {
                    if (arg.isEmpty()) throw ScriptError(ln, "falta el nombre del audio")
                    Step.Play(arg, ln)
                }
                "pausa", "silencio" -> Step.Pause(num(), ln)
                "enviar", "enviar teclas", "marcar" -> {
                    if (!arg.all { it in "0123456789*#ABCD," }) throw ScriptError(ln, "solo se pueden enviar 0-9, *, # o comas")
                    Step.SendDtmf(arg, ln)
                }
                "recoger", "recoger teclas" -> Step.Collect(num().toInt().coerceIn(1, 30), ln)
                "ir", "ir a", "saltar", "goto" -> Step.Goto(norm(arg), ln)
                "colgar", "fin" -> Step.Hangup(ln)
                "espera", "esperar" -> { node.timeout = num(); null }
                else -> throw ScriptError(ln, "no entiendo «${line.take(30)}»")
            }
            if (step != null) node.steps += step
        }

        if (nodes.isEmpty()) throw ScriptError(1, "el guion no tiene ningún [nodo]")

        // Comprobar que todos los destinos existen
        for (n in nodes.values) {
            val targets = n.rules.values + listOfNotNull(n.anyKey, n.invalid, n.noInput) +
                n.steps.filterIsInstance<Step.Goto>().map { it.node }
            for (t in targets) if (!nodes.containsKey(t)) throw ScriptError(n.line, "en [${n.name}] se usa el nodo [$t], que no existe")
        }
        return Script(nodes, voice, rate, pitch, timeout)
    }

    const val TEMPLATE = """// Guion de ejemplo: centralita de la emisora
// Cada [nodo] es una "pantalla" de la centralita.
voz: es-ES
velocidad: 1.0
espera: 8

[inicio]
decir: Hola, has llamado a la radio. Son las {hora}.
decir: Pulsa 1 para dedicar una canción. Pulsa 2 para escuchar la programación. Pulsa 9 para repetir.
1 -> dedicatoria
2 -> programacion
9 -> inicio
otra -> no_valida
nada -> despedida

[dedicatoria]
decir: Marca el número de canción y pulsa almohadilla.
recoger: 3
decir: Has elegido la canción {teclas}. ¡Gracias!
ir: despedida

[programacion]
decir: De lunes a viernes, por la mañana, música de los ochenta y noventa.
pausa: 1
ir: inicio

[no_valida]
decir: Esa opción no existe.
ir: inicio

[despedida]
decir: Gracias por llamar. ¡Hasta pronto!
colgar
"""
}
