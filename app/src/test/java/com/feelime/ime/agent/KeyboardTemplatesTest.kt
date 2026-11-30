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
                    val value = keys.opt(k) as? String ?: continue
                    value.forEach { letters.add(it) }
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
        val qwertyRows = rows(KeyboardTemplates.QWERTY)
        val third = qwertyRows.getJSONObject(2).getJSONArray("keys")
        val last = third.getJSONObject(third.length() - 1)
        assertEquals("backspace", last.getJSONObject("tap").getString("name"))
        val bottom = qwertyRows.getJSONObject(3).getJSONArray("keys")
        val byLabel = (0 until bottom.length()).associateBy {
            bottom.getJSONObject(it).getString("label")
        }
        assertEquals(" ",
            bottom.getJSONObject(byLabel.getValue("空格")).getJSONObject("tap")
                .getString("text"))
        assertEquals("enter",
            bottom.getJSONObject(byLabel.getValue("回车")).getJSONObject("tap")
                .getString("name"))
        assertEquals("system",
            bottom.getJSONObject(byLabel.getValue("123")).getJSONObject("tap")
                .getString("type"))
    }

    @Test
    fun qwertyTapsLowercaseSwipesUpSymbolsAndDownUppercase() {
        val q = key(KeyboardTemplates.QWERTY, 0, 0)
        assertEquals("q", q.getString("label"))
        assertEquals("q", q.getJSONObject("tap").getString("text"))
        assertEquals("1", q.getJSONObject("up").getString("text"))
        assertEquals("Q", q.getJSONObject("down").getString("text"))
        assertEquals(10, rows(KeyboardTemplates.QWERTY).getJSONObject(0)
            .getJSONArray("keys").length())
        assertEquals(9, rows(KeyboardTemplates.QWERTY).getJSONObject(1)
            .getJSONArray("keys").length())
        // 第三行：Shift + zxcvbnm + Backspace（参考内置 26 键）；
        // 第四行才是自带底行。
        assertEquals(9, rows(KeyboardTemplates.QWERTY).getJSONObject(2)
            .getJSONArray("keys").length())
        assertEquals(5, rows(KeyboardTemplates.QWERTY).getJSONObject(3)
            .getJSONArray("keys").length())
    }

    @Test
    fun blankTemplateStartsWithOneSpaceKey() {
        val only = key(KeyboardTemplates.BLANK, 0, 0)
        assertEquals("text", only.getJSONObject("tap").getString("type"))
        assertEquals(" ", only.getJSONObject("tap").getString("text"))
    }

    @Test
    fun directAndEngineTemplatesOwnTheirBottomRow() {
        listOf(
            KeyboardTemplates.QWERTY,
            KeyboardTemplates.PINYIN26,
            KeyboardTemplates.PINYIN14,
            KeyboardTemplates.DP26,
            KeyboardTemplates.DP14,
        ).forEach { kind ->
            assertEquals("$kind rows", 4, rows(kind).length())
            val bottom = rows(kind).getJSONObject(3).getJSONArray("keys")
            assertEquals("$kind bottom", 5, bottom.length())
        }
        // T9 是九宫格网格，底行仍由宿主提供。
        assertEquals(3, rows(KeyboardTemplates.T9).length())
    }
}
