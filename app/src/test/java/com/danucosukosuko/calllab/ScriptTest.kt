package com.danucosukosuko.calllab

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ScriptTest {
    @Test fun templateParses() {
        val s = ScriptParser.parse(ScriptParser.TEMPLATE)
        assertEquals(listOf("inicio", "dedicatoria", "programacion", "no_valida", "despedida"), s.nodes.keys.toList())
        val inicio = s.nodes["inicio"]!!
        assertEquals("dedicatoria", inicio.rules["1"])
        assertEquals("despedida", inicio.noInput)
        assertEquals("no_valida", inicio.invalid)
        assertTrue(s.nodes["dedicatoria"]!!.steps[1] is Step.Collect)
    }

    @Test fun reportsMissingNode() {
        try { ScriptParser.parse("[a]\n1 -> b\n"); throw AssertionError("debería fallar") }
        catch (e: ScriptError) { assertTrue(e.message!!.contains("[b]")) }
    }

    @Test fun hashKeyRuleAndAccents() {
        val s = ScriptParser.parse("[Menú]\n# -> menu\n12# -> menu\nespera: 3\n")
        assertEquals(setOf("#", "12#"), s.nodes["menu"]!!.rules.keys)
        assertEquals(3.0, s.nodes["menu"]!!.timeout!!, 0.0)
    }
}
