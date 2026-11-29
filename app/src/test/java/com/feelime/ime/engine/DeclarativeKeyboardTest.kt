package com.feelime.ime.engine

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** v3 声明式键盘的纯函数：分组投影、schema 改写、schema id 命名。 */
class DeclarativeKeyboardTest {

    @Test
    fun pickAliasesAreNotRecognizedAsUppercaseEnglishInAnyShippedScheme() {
        for (base in listOf("luna_pinyin", "ziranma_double_pinyin", "double_pinyin_flypy",
                            "double_pinyin_sogou", "double_pinyin_ziguang")) {
            val plain = java.io.File("src/main/assets/engine-data/rime/$base.schema.yaml")
            val source = if (plain.isFile) plain.readText() else
                java.util.zip.GZIPInputStream(java.io.File(plain.path + ".gz").inputStream()).bufferedReader().use { it.readText() }
            val out = DeclarativeKeyboard.rewriteSchema(source, "kb_test_v3_pinyin")
            val rule = out.lineSequence().first { it.trimStart().startsWith("uppercase:") }
                .substringAfter("uppercase:").trim().removeSurrounding("\"")
            val pattern = Regex(rule)
            assertTrue(base, !pattern.matches("Xni'gao"))
            assertTrue(base, !pattern.matches("Xni'Xhao"))
            assertTrue(base, pattern.matches("ABC"))
            assertTrue(base, pattern.matches("You"))
        }
    }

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
    fun rewriteSchemaPointsCustomPhraseAtTheLayoutCopy() {
        // 字面码不随布局投影时，14 键上自造词（hao 实际发 gao）永远查不到。
        // 生成 schema 的 custom_phrase 指向按布局投影的副本，全局表不动。
        val source = """
            custom_phrase:
              db_class: stabledb
              user_dict: custom_phrase
              initial_quality: 1
            schema:
              schema_id: luna_pinyin
            speller:
              alphabet: zyxwvutsrqponmlkjihgfedcba
            translator:
              dictionary: luna_pinyin
              user_dict: feelime_dp
        """.trimIndent() + "\n"
        val out = DeclarativeKeyboard.rewriteSchema(source, "kb_test_v3_pinyin")
        assertTrue(out.contains("  user_dict: custom_phrase_kb_test_v3_pinyin\n"))
        // 翻译器的学习词库不能被一起改掉。
        assertTrue(out.contains("  user_dict: feelime_dp\n"))
    }

    @Test
    fun pickPrefixOnlyForKeyboardsThatReallyShipAliases() {
        fun addon(format: Int, builtin: Boolean): InstalledKeyboard {
            val variant = KeyboardVariant(
                scheme = "pinyin", schemaId = "luna_pinyin",
                schemaFile = "", prismFile = "",
                schemaSha256 = "", prismSha256 = "", builtin = builtin,
            )
            return InstalledKeyboard(
                id = "test", versionCode = 1, versionName = "1.0.0",
                nameZh = "测试", nameEn = "Test", shortZh = "测", shortEn = "T",
                inputMode = InputMode.PINYIN,
                variants = linkedMapOf("pinyin" to variant),
                rows = JSONArray(), formatVersion = format,
                dir = java.io.File("/tmp"), source = "agent", signature = "none",
                installedAt = 0,
            )
        }
        assertEquals("X", DeclarativeKeyboard.pickPrefix(addon(3, builtin = false)))
        assertEquals("vv", DeclarativeKeyboard.pickPrefix(addon(1, builtin = false)))
        // v1 builtin 26 键重排引用原 schema：没有 vv 别名，必须留空。
        assertEquals(null, DeclarativeKeyboard.pickPrefix(addon(1, builtin = true)))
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
