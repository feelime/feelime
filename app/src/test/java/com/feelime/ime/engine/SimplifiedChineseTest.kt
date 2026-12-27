package com.feelime.ime.engine

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class SimplifiedChineseTest {
    private val table = SimplifiedChinese { name ->
        File("src/main/assets/engine-data/rime/opencc", name).bufferedReader()
    }

    @Test fun longestMatchAndSupplementaryCharacters() {
        assertEquals("乾隆年间干燥不了解瞭望", table.convert("乾隆年間乾燥不瞭解瞭望"))
        assertEquals("A𠀾𬤊🌕头发", table.convert("A𠁞𬤊🌕頭髮"))
        assertEquals("想像", table.convert("想像"))
        val simple = "你好🌕Feelime"
        assertSame(simple, table.convert(simple))
    }

    private class Fake : CodeDecoder {
        override fun open() {}
        override fun close() {}
        override fun query(keys: String) = listOf(
            PinyinChoice(2, "髮", 3.0, true),
            PinyinChoice(2, "發", 2.0, true),
            PinyinChoice(1, "发", 1.0, true),
        )
        override fun moreChoices() = listOf(PinyinChoice(2, "罰", 0.0, true))
    }

    @Test fun firstScoreWinsWithoutHidingAPartialChoice() {
        val decoder = SimplifiedDecoder(Fake()) { table }
        decoder.open()
        assertEquals(listOf(PinyinChoice(2, "发", 3.0, true), PinyinChoice(1, "发", 1.0, true)),
            decoder.query("fa"))
        assertEquals("罚", decoder.moreChoices().single().text)
        decoder.close()
    }

    @Test fun forgetRemovesOriginalSpellingsOnlyForCurrentCode() {
        val history = SelectionHistory(emptyMap<String, Long>(), { _, _, _ -> })
        for (word in listOf("髮", "發", "发")) history.record("py|fa", word)
        history.record("py|f", "發")
        val decoder = SimplifiedDecoder(LearnedDecoder(Fake(), "py") { history }) { table }
        decoder.open()
        assertEquals("发", decoder.query("fa").first().text)
        assertTrue(decoder.forget("fa") { it == "发" })
        assertTrue(history.suggestions("py|fa").isEmpty())
        assertEquals(listOf("發"), history.suggestions("py|f"))
        decoder.prepareLearning("fa", "发")!!.invoke()
        assertEquals(listOf("发"), history.suggestions("py|fa"))
        decoder.close()
    }
}
