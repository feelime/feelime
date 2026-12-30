package com.feelime.ime.engine

import java.io.File
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SelectionSpellingsTest {
    private val word = "紫荆花园小区"
    private val full = "pinyin|zijinghuayuanxiaoqu"
    private val short = "pinyin|zjhyxq"
    private val forms = listOf(full, short, "pinyin|zijinghyxq", "pinyin|zi'jing'hua'yuan'xiao'qu",
        "ziranma_double_pinyin|zijyhwyrxcqu", "double_pinyin_flypy|zijkhxyrxnqu",
        "double_pinyin_sogou|zij;hwyrxcqu", "double_pinyin_ziguang|zij;hxylxbqu")
    private var day = 20000L
    private val twice = (day shl 32) + 2048L
    private fun history(initial: Map<String, Long> = emptyMap()) =
        SelectionHistory(initial, { _, _, _ -> }, { day }, SelectionSpellings(readings, codes))

    @Test fun oldEntriesWorkInAllDirectionsWithoutRewritingTheBackup() {
        for (source in forms) {
            val original = mapOf("$source|$word" to twice)
            val h = history(original)
            for (target in forms) {
                assertEquals("$source → $target", listOf(word), h.suggestions(target))
                assertTrue(h.preferred(target, word))
            }
            assertEquals(original, h.snapshot())
            for (other in listOf("pinyin|zjhyx", "pinyin|zjhyyq", "pinyin|zijinghyxqz",
                "double_pinyin_flypy|zijyhwyrxcqu", "kb_custom|zjhyxq", "t9|954997")) {
                assertTrue(other, h.suggestions(other).isEmpty())
            }
        }
    }

    @Test fun deletingTheOriginalSpellingAlsoForgetsContextLearnedThroughAnAlias() {
        val h = history()
        h.record(full, word)
        repeat(2) { h.prepare(short, word, "前往", true)!!.invoke() }
        assertEquals(word, h.contextualHead(short, listOf(word), "前往"))
        assertTrue(h.remove(full, word))
        h.record(full, word)
        assertNull(h.contextualHead(short, listOf(word), "前往"))
    }

    @Test fun receiptsScoresAndDeletionShareTheSourceEntry() {
        val h = history()
        val pending = h.prepare(full, word)!!
        assertTrue(h.suggestions(short).isEmpty())
        pending()
        assertFalse(h.preferred(short, word))
        h.prepare(forms.last(), word)!!.invoke()
        assertEquals(mapOf("$full|$word" to twice), h.snapshot())
        assertTrue(h.preferred(short, word))
        assertEquals(word, AdjacentRanking.personal(null, short, h, null)!!.text)
        day += 30
        assertFalse(h.preferred(short, word))
        val stale = h.prepare(short, word)!!
        assertTrue(h.remove(short, word))
        stale()
        assertTrue(h.snapshot().isEmpty())
        assertTrue(h.suggestions(full).isEmpty())
        h.replace(mapOf("$full|$word" to twice, "$short|$word" to twice))
        assertEquals(listOf(word), h.suggestions(forms.last()))
        assertEquals(2.0, h.strength(short, word), 0.001)
        assertTrue(h.removeMatching(forms.last()) { it == word })
        assertTrue(h.snapshot().isEmpty())
        h.reconnect(mapOf("$full|$word" to twice))
        assertEquals(listOf(word), h.suggestions(short))
        h.replace(emptyMap<String, Long>())
        assertTrue(h.suggestions(short).isEmpty())
    }

    @Test fun pronunciationsSeparatorsAndUnknownSpellingsStayIsolated() {
        val h = history()
        h.record("pinyin|chongqing", "重庆")
        for (keys in listOf("cq", "chq", "chong'q", "cqing")) {
            assertEquals(listOf("重庆"), h.suggestions("pinyin|$keys"))
        }
        for (keys in listOf("zhongqing", "zq", "ch'ongqing", "c''q", "cq'")) {
            assertTrue(h.suggestions("pinyin|$keys").isEmpty())
        }
        h.record("pinyin|zhongqing", "重庆")
        assertTrue(h.remove("pinyin|cq", "重庆"))
        assertEquals(listOf("重庆"), h.suggestions("pinyin|zq"))
        h.record("pinyin|xh", "银行")
        assertEquals(listOf("银行"), h.suggestions("pinyin|xh"))
        assertTrue(h.suggestions("pinyin|yh").isEmpty())
        h.record("pinyin|sh", "上海")
        assertTrue(h.suggestions("pinyin|shanghai").contains("上海"))
        h.record("pinyin|ni", "你")
        assertTrue(h.suggestions("pinyin|n").isEmpty())
        h.record("pinyin|jing", "荆")
        assertEquals(listOf("荆"), h.suggestions("double_pinyin_flypy|jk"))
        assertTrue(h.suggestions("pinyin|j").isEmpty())
        h.record("pinyin|dy", "都有")
        assertEquals(listOf("都有"), h.suggestions("pinyin|dy"))
        assertTrue(h.suggestions("pinyin|douyou").isEmpty())
        assertTrue(h.suggestions("pinyin|duyou").isEmpty())
        h.record("pinyin|ouyang", "欧阳")
        assertEquals(listOf("欧阳"), h.suggestions("ziranma_double_pinyin|byh"))
    }

    @Test fun evictionRemovesAliasesAndInvalidatesOutstandingReceipt() {
        val rows = linkedMapOf("$full|$word" to twice)
        repeat(SelectionHistory.LIMIT - 1) { rows["kb_$it|zi|紫"] = twice }
        val h = history(rows)
        val pending = h.prepare(short, word)!!
        assertEquals(listOf(word), h.suggestions(short))
        h.record("pinyin|nihao", "你好")
        pending()
        assertEquals(20_000, h.snapshot().size)
        assertTrue(h.suggestions(short).isEmpty())
        assertEquals(listOf("你好"), h.suggestions("pinyin|nh"))
        assertTrue(h.suggestions("t9|64").isEmpty())
    }

    @Test fun completePhraseSelectedInPartsIsRecalledAndDeletableByInitials() {
        val h = history()
        val base = object : CodeDecoder {
            override fun open() {}
            override fun close() {}
            override fun query(keys: String) = when (keys) {
                "zijinghuayuanxiaoqu" -> listOf(PinyinChoice(6, "紫荆", 0.0, true))
                "huayuanxiaoqu" -> listOf(PinyinChoice(7, "花园", 0.0, true))
                "xiaoqu" -> listOf(PinyinChoice(6, "小区", 0.0, true))
                "zjhyxq" -> listOf(PinyinChoice(6, "其他", 0.0, true))
                else -> emptyList()
            }
        }
        val engine = FeelimeTextEngine(LearnedDecoder(base, "pinyin") { h })
        val stamp = EngineStamp(1, 1, InputMode.PINYIN)
        fun send(cmd: EngineCommand): EngineEvent {
            val events = mutableListOf<EngineEvent>()
            engine.dispatch(EngineRequest(stamp, cmd)) { events.add(it) }
            return events.last()
        }
        fun type(keys: String) = keys.map { send(EngineCommand.Key(it.code, 0)) }.last()
        send(EngineCommand.Start)
        type(full.substringAfter('|'))
        repeat(2) { assertNull(send(EngineCommand.Space).state.commit) }
        val commit = send(EngineCommand.Space)
        assertEquals(word, commit.state.commit)
        engine.prepareLearning(commit)!!.invoke()
        val first = type("zjhyxq")
        assertEquals(listOf("其他", word), first.state.candidates.map { it.text })
        val choice = send(EngineCommand.Choose(first.revision, first.state.candidates.last().id))
        assertEquals(word, choice.state.commit)
        engine.prepareLearning(choice)!!.invoke()
        val next = type("zijinghyxq")
        assertEquals(word, next.state.candidates.first().text)
        send(EngineCommand.DeleteCandidate(next.state.candidates.first().id))
        assertTrue(h.snapshot().isEmpty())
    }

    companion object {
        private fun asset(name: String) = JSONObject(File("src/main/assets/$name.json").readText())
        private val readings by lazy { asset("char-pinyin") }
        private val codes by lazy { asset("custom-phrase-codes") }
    }
}
