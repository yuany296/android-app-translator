package com.manga.translator.translate

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GlossaryPromptTest {
    private val client = OpenAiVisionClient()

    @Test
    fun buildGlossaryLine_returnsNullWhenEmpty() {
        assertNull(client.buildGlossaryLine(emptyList()))
    }

    @Test
    fun buildGlossaryLine_returnsNullWhenAllBlank() {
        assertNull(
            client.buildGlossaryLine(
                listOf(GlossaryTerm("  ", "  "), GlossaryTerm("", "x"))
            )
        )
    }

    @Test
    fun buildGlossaryLine_formatsMappings() {
        val line = client.buildGlossaryLine(
            listOf(GlossaryTerm("Eren", "艾伦"), GlossaryTerm("Levi", "利威尔"))
        )
        assertTrue(line!!.contains("Eren=艾伦"))
        assertTrue(line.contains("Levi=利威尔"))
        assertTrue(line.startsWith("Use the following glossary mappings strictly"))
    }

    @Test
    fun buildGlossaryLine_skipsBlankPairsButKeepsValidOnes() {
        val line = client.buildGlossaryLine(
            listOf(GlossaryTerm("A", "  "), GlossaryTerm("B", "乙"))
        )
        assertTrue(line!!.contains("B=乙"))
        assertTrue(!line.contains("A="))
    }

    // ---- 备注（2026-11-12）：`source=target (note)` 渲染 + 指令行 ----

    @Test
    fun buildGlossaryLine_rendersNoteInParentheses() {
        val line = client.buildGlossaryLine(
            listOf(GlossaryTerm("레오나르도", "莱昂纳多", note = "女，称 莱小姐"))
        )
        assertTrue(line!!.contains("레오나르도=莱昂纳多 (女，称 莱小姐)"))
        // 有备注时补一条「备注可能含性别/称谓指引，要遵守」。
        assertTrue(line.contains("gender, honorifics, or usage"))
    }

    @Test
    fun buildGlossaryLine_withoutNoteKeepsLegacyFormat() {
        val line = client.buildGlossaryLine(listOf(GlossaryTerm("Eren", "艾伦")))
        // 无备注：老格式原样，不追加备注指令行。
        assertTrue(line!!.endsWith("Eren=艾伦"))
        assertTrue(!line.contains("gender, honorifics"))
    }

    @Test
    fun buildGlossaryLine_blankNoteIsTreatedAsAbsent() {
        val line = client.buildGlossaryLine(
            listOf(GlossaryTerm("Eren", "艾伦", note = "   "))
        )
        assertTrue(line!!.contains("Eren=艾伦"))
        assertTrue(!line.contains("("))
    }

    @Test
    fun buildGlossaryLine_noteIsTrimmed() {
        val line = client.buildGlossaryLine(
            listOf(GlossaryTerm("레오나르도", "莱昂纳多", note = "  女  "))
        )
        assertTrue(line!!.contains("(女)"))
    }
}
