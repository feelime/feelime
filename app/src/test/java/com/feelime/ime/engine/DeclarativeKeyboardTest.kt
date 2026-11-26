package com.feelime.ime.engine

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** v3 声明式键盘的纯函数：分组投影、schema 改写、schema id 命名。 */
class DeclarativeKeyboardTest {

    private fun rows(vararg row: List<String>): JSONArray {
        val out = JSONArray()
        row.forEach { keys ->
            out.put(JSONObject().put("keys", JSONArray(keys)))
        }
        return out
    }

    @Test
    fun mappingUsesTheFirstLetterOfEachGroup() {
        val layout = rows(
            listOf("qw", "er", "ty", "ui", "op"),
            listOf("as", "df", "gh", "jk", "l"),
            listOf("zx", "cv", "bn", "m"),
        )
        assertEquals("abcdedggujjlmbooqeatucqztz", DeclarativeKeyboard.mapping(layout))
    }

    @Test
    fun mappingSupportsThreeLetterGroups() {
        val layout = rows(
            listOf("qwe", "rty", "uio", "p"),
            listOf("asd", "fgh", "jkl", "zxc", "vbn", "m"),
        )
        val map = DeclarativeKeyboard.mapping(layout)
        assertEquals(26, map.length)
        assertEquals('a', map[0]) // a in asd
        assertEquals('z', map[2]) // c in zxc
        assertEquals('q', map[16]) // q in qwe
        assertEquals('z', map[25]) // z in zxc
        assertEquals('m', map[12]) // m is a single-letter key
    }

    @Test
    fun mappingRejects_missingOrDuplicateLetters() {
        val missing = rows(listOf("ab"), listOf("c"))
        try {
            DeclarativeKeyboard.mapping(missing)
            throw AssertionError("expected BAD_LAYOUT")
        } catch (error: AddonException) {
            assertEquals("BAD_LAYOUT", error.code)
        }
        val duplicate = rows(
            "abcdefghijklmnopqrstuvwxyz".map { it.toString() } + listOf("a"),
        )
        try {
            DeclarativeKeyboard.mapping(duplicate)
            throw AssertionError("expected BAD_LAYOUT")
        } catch (error: AddonException) {
            assertEquals("BAD_LAYOUT", error.code)
        }
    }

    @Test
    fun schemaIdIsDerivedFromPackageVersionAndScheme() {
        val id = DeclarativeKeyboard.schemaId("org.feelime.custom.abc", 7, "flypy")
        assertTrue(id.startsWith("kb_"))
        assertTrue(id.endsWith("_v7_flypy"))
        assertEquals(id, DeclarativeKeyboard.schemaId("org.feelime.custom.abc", 7, "flypy"))
    }

    @Test
    fun baseForOnlyAcceptsTheShippedSchemes() {
        assertEquals("luna_pinyin", DeclarativeKeyboard.baseFor(InputMode.PINYIN, "pinyin"))
        assertEquals(null, DeclarativeKeyboard.baseFor(InputMode.PINYIN, "flypy"))
        assertEquals(
            "double_pinyin_flypy",
            DeclarativeKeyboard.baseFor(InputMode.DOUBLE_PINYIN, "flypy"),
        )
        assertEquals(null, DeclarativeKeyboard.baseFor(InputMode.DOUBLE_PINYIN, "pinyin"))
        assertEquals(null, DeclarativeKeyboard.baseFor(InputMode.T9, "t9"))
    }

    @Test
    fun ownsSchemaMatchesTheGeneratedNameForEveryVariant() {
        val addon = InstalledKeyboard(
            id = "org.feelime.custom.test",
            versionCode = 4,
            versionName = "1.0.4",
            nameZh = "测试",
            nameEn = "Test",
            shortZh = "测",
            shortEn = "T",
            inputMode = InputMode.DOUBLE_PINYIN,
            variants = linkedMapOf(
                "ziranma" to KeyboardVariant("ziranma", "", "", "", "", ""),
                "flypy" to KeyboardVariant("flypy", "", "", "", "", ""),
            ),
            rows = JSONArray(),
            formatVersion = 3,
            dir = java.io.File("/tmp"),
            source = "agent",
            signature = "none",
            installedAt = 0,
        )
        assertEquals(
            DeclarativeKeyboard.schemaId("org.feelime.custom.test", 4, "flypy"),
            DeclarativeKeyboard.schemaId(addon, "flypy"),
        )
        assertTrue(DeclarativeKeyboard.ownsSchema(addon, DeclarativeKeyboard.schemaId(addon, "ziranma")))
        assertTrue(!DeclarativeKeyboard.ownsSchema(addon, "kb_other_v4_flypy"))
        assertTrue(!DeclarativeKeyboard.ownsSchema(addon, null))
    }

    @Test
    fun rewriteSchemaMovesSchemaIdAndAddsThePickPrefix() {
        val source = """
            schema:
              schema_id: luna_pinyin
              name: 朙月拼音
            speller:
              alphabet: zyxwvutsrqponmlkjihgfedcba
              delimiter: " '"
            translator:
              dictionary: luna_pinyin
              preedit_format:
                - "xform/([nl])v/${'$'}1ü/"
        """.trimIndent() + "\n"
        val out = DeclarativeKeyboard.rewriteSchema(source, "kb_test_v1_pinyin")
        assertTrue(out.contains("  schema_id: kb_test_v1_pinyin\n"))
        assertTrue(out.contains("  dictionary: luna_pinyin\n  prism: kb_test_v1_pinyin\n"))
        assertTrue(out.contains("  alphabet: \"zyxwvutsrqponmlkjihgfedcbaX\"\n"))
        assertTrue(out.contains("  preedit_format:\n"))
    }

    @Test
    fun rewriteSchemaAddsThePickPrefixToExplicitInitials() {
        val source = """
            schema:
              schema_id: double_pinyin_sogou
            speller:
              alphabet: "zyxwvutsrqponmlkjihgfedcba;"
              initials: zyxwvutsrqponmlkjihgfedcba
            translator:
              dictionary: luna_pinyin
              prism: double_pinyin_sogou
        """.trimIndent() + "\n"
        val out = DeclarativeKeyboard.rewriteSchema(source, "kb_test_v3_sogou")
        assertTrue(out.contains("  alphabet: \"zyxwvutsrqponmlkjihgfedcba;X\"\n"))
        assertTrue(out.contains("  initials: \"zyxwvutsrqponmlkjihgfedcbaX\"\n"))
    }

    @Test
    fun rewriteSchemaReplacesAnExistingPrismReference() {
        val source = """
            schema:
              schema_id: double_pinyin_flypy
            speller:
              alphabet: zyxwvutsrqponmlkjihgfedcba
            translator:
              dictionary: luna_pinyin
              prism: double_pinyin_flypy
        """.trimIndent() + "\n"
        val out = DeclarativeKeyboard.rewriteSchema(source, "kb_test_v2_flypy")
        assertTrue(out.contains("  prism: kb_test_v2_flypy\n"))
        assertEquals(1, Regex("prism:").findAll(out).count())
    }
}
