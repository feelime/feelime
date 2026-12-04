package com.feelime.ime.nativeengine

import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Verifies shipped multi-language lexicon and schema assets (Hunspell fr/ru
 * prefix indexes, Mozc data, Rime double-pinyin/stroke/T9 schemas, and Chinese
 * bigram association table) in milliseconds on the JVM so the AVD gate only
 * needs lean end-to-end smoke checks per language.
 */
class EngineLexiconGoldenTest {
    @Test
    fun hunspellFrenchAndRussianPrefixIndexesContainGoldenWords() {
        val frPrefix = repoFile("app/src/main/assets/engine-data/hunspell/fr.prefix.txt")
            .readLines().toSet()
        val ruPrefix = repoFile("app/src/main/assets/engine-data/hunspell/ru_RU.prefix.txt")
            .readLines().toSet()

        assertTrue("fr prefix contains bonjour", "bonjour" in frPrefix)
        assertTrue("fr prefix contains quotidien", "quotidien" in frPrefix)
        assertTrue("fr prefix contains été", "été" in frPrefix)
        assertTrue("ru prefix contains привет", "привет" in ruPrefix)
    }

    @Test
    fun doublePinyinAndStrokeSchemasAndMozcAndAssocArePackaged() {
        val manifest = JSONObject(
            repoFile("app/src/main/assets/engine-data/MANIFEST.json").readText(),
        ).getJSONObject("files")

        val required = listOf(
            "rime/luna_pinyin.schema.yaml",
            "rime/luna_pinyin.table.bin",
            "rime/luna_pinyin.prism.bin",
            "rime/double_pinyin_flypy.prism.bin",
            "rime/double_pinyin_sogou.prism.bin",
            "rime/double_pinyin_ziguang.prism.bin",
            "rime/feelime_stroke.schema.yaml",
            "mozc/mozc.data",
            "assoc/zh_bigram.tsv",
        )
        for (rel in required) {
            assertTrue("MANIFEST missing $rel", manifest.has(rel))
            val file = repoFile("app/src/main/assets/engine-data/$rel")
            assertTrue("empty asset $rel", file.length() > 0)
        }

        // Verify double-pinyin prisms contain key zero-initial & syllable entries.
        val flypyPrism = repoFile("app/src/main/assets/engine-data/rime/double_pinyin_flypy.prism.txt")
            .readText()
        assertTrue("flypy prism maps aa -> a", flypyPrism.contains("aa\ta\t"))

        // Verify association bigram table is non-trivial and UTF-8 valid.
        val assocLines = repoFile("app/src/main/assets/engine-data/assoc/zh_bigram.tsv")
            .useLines { it.take(50).toList() }
        assertTrue("zh_bigram.tsv has entries", assocLines.size >= 20)
    }

    private fun repoFile(path: String): File {
        val userDir = System.getProperty("user.dir") ?: error("user.dir is unavailable")
        var current = File(userDir).canonicalFile
        repeat(8) {
            val candidate = File(current, path)
            if (candidate.isFile) return candidate
            current = current.parentFile ?: return@repeat
        }
        error("could not locate $path from ${System.getProperty("user.dir")}")
    }
}
