package com.feelime.ime.agent

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class KeyboardTemplatesTest {

    private fun rows(kind: String) = KeyboardTemplates.layout(kind)
        .getJSONArray("rows")

    private fun key(kind: String, row: Int, index: Int): JSONObject =
        rows(kind).getJSONObject(row).getJSONArray("keys").getJSONObject(index)

    @Test
    fun everyTemplatePassesTheInstallerValidator() {
        KeyboardTemplates.kinds.forEach { kind ->
            val layout = KeyboardTemplates.layout(kind)
            if (kind in KeyboardTemplates.engineKinds) {
                assertEquals(1, layout.getInt("formatVersion"))
                com.feelime.ime.engine.EngineKeyboardLayout.validate(
                    layout, KeyboardTemplates.inputMode(kind),
                )
            } else {
                assertEquals(2, layout.getInt("formatVersion"))
                com.feelime.ime.engine.DirectKeyboardLayout.validate(layout)
            }
        }
    }

    @Test
    fun pinyinTemplatesUseTheEngineModes() {
        assertEquals("pinyin", KeyboardTemplates.inputMode(KeyboardTemplates.PINYIN26))
        assertEquals("pinyin", KeyboardTemplates.inputMode(KeyboardTemplates.PINYIN14))
        assertEquals("double-pinyin", KeyboardTemplates.inputMode(KeyboardTemplates.DP26))
        assertEquals("double-pinyin", KeyboardTemplates.inputMode(KeyboardTemplates.DP14))
        assertEquals("t9", KeyboardTemplates.inputMode(KeyboardTemplates.T9))
        assertEquals("direct", KeyboardTemplates.inputMode(KeyboardTemplates.QWERTY))
    }

    @Test
    fun engineTemplatesCoverEveryLetterOnce() {
        listOf(
            KeyboardTemplates.T9,
            KeyboardTemplates.PINYIN26,
            KeyboardTemplates.PINYIN14,
            KeyboardTemplates.DP26,
            KeyboardTemplates.DP14,
        ).forEach { kind ->
            val rows = KeyboardTemplates.layout(kind).getJSONArray("rows")
            val letters = HashSet<Char>()
            for (r in 0 until rows.length()) {
                val keys = rows.getJSONObject(r).getJSONArray("keys")
                for (k in 0 until keys.length()) {
                    keys.getString(k).forEach { letters.add(it) }
                }
            }
            assertEquals(26, letters.size)
        }
    }

    @Test
    fun groupedTemplatesNameTheirEnginePackage() {
        assertEquals(
            KeyboardTemplates.ENGINE_BASE_PINYIN14,
            KeyboardTemplates.engineBase(KeyboardTemplates.PINYIN14),
        )
        assertEquals(
            KeyboardTemplates.ENGINE_BASE_DP14,
            KeyboardTemplates.engineBase(KeyboardTemplates.DP14),
        )
        assertEquals("", KeyboardTemplates.engineBase(KeyboardTemplates.PINYIN26))
        assertEquals("", KeyboardTemplates.engineBase(KeyboardTemplates.DP26))
        assertEquals(
            listOf("qw", "er", "ty", "ui", "op", "as", "df", "gh", "jk", "l", "zx", "cv", "bn", "m"),
            KeyboardTemplates.engineGroups(
                KeyboardTemplates.layout(KeyboardTemplates.PINYIN14),
            ),
        )
    }

    @Test
    fun fourteenKeyEngineTemplateCarriesLiteralAlts() {
        val layout = KeyboardTemplates.layout(KeyboardTemplates.DP14)
        val alts = layout.getJSONObject("alts")
        assertEquals("0", alts.getString("q"))
        assertEquals("?", alts.getString("m"))
    }

    @Test
    fun t9TemplateUsesTheEightDigitGroups() {
        val rows = rows(KeyboardTemplates.T9)
        assertEquals(3, rows.length())
        val groups = ArrayList<String>()
        for (r in 0 until rows.length()) {
            val keys = rows.getJSONObject(r).getJSONArray("keys")
            for (k in 0 until keys.length()) groups += keys.getString(k)
        }
        assertEquals(
            com.feelime.ime.engine.EngineKeyboardLayout.T9_GROUPS,
            groups,
        )
    }

    @Test
    fun letterTemplatesKeepSpaceBackspaceAndEnter() {
        listOf(
            KeyboardTemplates.QWERTY,
        ).forEach { kind ->
            val keys = rows(kind).getJSONObject(rows(kind).length() - 1)
                .getJSONArray("keys")
            val byLabel = (0 until keys.length()).associateBy {
                keys.getJSONObject(it).getString("label")
            }
            assertEquals(" ",
                keys.getJSONObject(byLabel.getValue("空格")).getJSONObject("tap")
                    .getString("text"))
            assertEquals("backspace",
                keys.getJSONObject(byLabel.getValue("退格")).getJSONObject("tap")
                    .getString("name"))
            assertEquals("enter",
                keys.getJSONObject(byLabel.getValue("回车")).getJSONObject("tap")
                    .getString("name"))
        }
    }

    @Test
    fun qwertyTapsLowercaseAndSwipesUppercase() {
        val q = key(KeyboardTemplates.QWERTY, 0, 0)
        assertEquals("q", q.getString("label"))
        assertEquals("q", q.getJSONObject("tap").getString("text"))
        assertEquals("Q", q.getJSONObject("up").getString("text"))
        assertEquals(10, rows(KeyboardTemplates.QWERTY).getJSONObject(0)
            .getJSONArray("keys").length())
        assertEquals(9, rows(KeyboardTemplates.QWERTY).getJSONObject(1)
            .getJSONArray("keys").length())
        assertEquals(10, rows(KeyboardTemplates.QWERTY).getJSONObject(2)
            .getJSONArray("keys").length())
    }

    @Test
    fun blankTemplateStartsWithOneUnboundKey() {
        val only = key(KeyboardTemplates.BLANK, 0, 0)
        assertEquals("none", only.getJSONObject("tap").getString("type"))
    }
}
