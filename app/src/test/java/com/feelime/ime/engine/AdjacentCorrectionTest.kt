package com.feelime.ime.engine

import org.junit.Assert.*
import org.junit.Test

class AdjacentCorrectionTest {
    private val gToH = Neighbor(2, 'h', 470)
    private val words = mapOf(
        "nigao" to PinyinChoice(5, "你搞", -13.71, true),
        "nihao" to PinyinChoice(5, "你好", -10.73, true),
    )

    @Test fun onlyStrongEvidenceCanTakeFirstPlace() {
        fun at(distance: Int) = AdjacentRanking.best("nigao", listOf(gToH.copy(offset = distance))) { words[it] }
        assertNull(at(290))
        assertFalse(at(400)!!.first)
        assertTrue(at(470)!!.first)
        assertEquals("你好", at(470)!!.text)
        assertFalse(AdjacentRanking.best("nigao", listOf(gToH), mapOf("你搞" to 1.5)) { words[it] }!!.first)
    }

    @Test fun localFrequencyProtectsTheOriginalAndRecoversNewWords() {
        val history = SelectionHistory(emptyMap<String, Long>(), { _, _, _ -> })
        repeat(5) { history.record("pinyin|nigao", "你搞") }
        fun best() = AdjacentRanking.best("nigao", listOf(gToH)) {
            AdjacentRanking.personal(words[it], "pinyin|$it", history, null)
        }
        assertNull(best())
        history.remove("pinyin|nigao", "你搞")
        repeat(3) { history.record("pinyin|nihao", "倪昊") }
        assertEquals("倪昊", best()!!.text)
        history.remove("pinyin|nihao", "倪昊")
        assertEquals("你好", best()!!.text)
    }

    @Test fun twoAdjacentMistakesCanBeRecoveredWithoutChangingValidEnglish() {
        val taps = listOf(Neighbor(0, 'h', 490), Neighbor(1, 'e', 490))
        val ranks = mapOf("hello" to 1, "gave" to 2, "have" to 3)
        assertEquals("Hello", AdjacentRanking.english("Grllo", taps, ranks, emptyMap())!!.text)
        assertNull(AdjacentRanking.english("gave", taps, ranks, emptyMap()))
        val keys = listOf(Neighbor(2, 'h', 485), Neighbor(3, 'a', 485))
        assertEquals("你好", AdjacentRanking.best("nigso", keys) { words[it] }!!.text)
        assertNull(AdjacentRanking.best("nigso", keys.take(1)) { words[it] })
        val fragmented = PinyinChoice(5, "你敢送", -26.0, false)
        val recovered = AdjacentRanking.best("nigso", keys) {
            if (it == "nigso") AdjacentRanking.liveHead(it, "你敢说哦", fragmented) else words[it]
        }
        assertEquals("你好", recovered!!.text)
        val protected = AdjacentRanking.liveHead("nigao", "倪高", words["nigao"])
        assertNull(AdjacentRanking.best("nigao", listOf(gToH)) {
            if (it == "nigao") protected else words[it]
        })
    }

    @Test fun limitAppliesToEachVariantAndBoundsQueries() {
        val taps = listOf(Neighbor(0, 'h', 497), Neighbor(1, 'e', 497), Neighbor(2, 'l', 497))
        for ((limit, budget) in listOf(1 to 3, 2 to 6, 3 to 7)) {
            var probes = 0
            AdjacentRanking.best("grklo", taps, limit = limit) { key ->
                if (key != "grklo") probes++
                assertTrue(key.zip("grklo").count { it.first != it.second } <= limit)
                null
            }
            assertEquals(budget, probes)
            val item = AdjacentRanking.english("grklo", taps, mapOf("hello" to 1), emptyMap(), limit)
            assertEquals(limit == 3, item?.text == "hello")
        }
    }

    @Test fun contextIsScopedToTheEditor() {
        val context = CorrectionContext()
        for (word in listOf("say", "hello", "say")) {
            word.forEach { context.commit(it.toString(), true) }
            context.commit(" ", true)
        }
        assertTrue(context.weights().getValue("hello") > 0)
        context.reset()
        assertTrue(context.weights().isEmpty())
    }
}
