package com.feelime.ime.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test

class WordContextTest {
    private val history = SelectionHistory(emptyMap<String, Long>(), { _, _, _ -> }, { 100L })

    private class Base : CodeDecoder {
        override fun open() {}
        override fun close() {}
        override fun accepts(key: Char) = key.isLetterOrDigit()
        override fun query(keys: String): List<PinyinChoice> = when (keys) {
            "" -> emptyList()
            "a" -> listOf(PinyinChoice(1, "提出", 1.0, true))
            "b" -> listOf(PinyinChoice(1, "人生", 1.0, true))
            "ayiyi" -> listOf(PinyinChoice(1, "提出", 1.0, true))
            else -> listOf("意义", "异议").map { PinyinChoice(keys.length, it, 1.0, true) }
        }
    }

    private inner class Input(val mode: InputMode, val personalized: Boolean = true) {
        val host = RecordingEditor()
        var reads = 0
        var deferred: MutableList<(String) -> Unit>? = null
        var accepted = true
        lateinit var last: EngineEvent
        val port = object : EditorPort by host {
            override fun takeLearningReceipt() = accepted
            override fun requestWordLeft(wordStart: Int, deliver: (String) -> Unit) {
                reads++
                deferred?.add(deliver) ?: host.requestWordLeft(wordStart, deliver)
            }
        }
        val c = TextInputCoordinator(port, { last = it }, { _, _ ->
            val base = Base()
            val decoder = if (personalized) LearnedDecoder(base, mode.name) { history } else base
            StartupFallback(null, { FeelimeTextEngine(PhraseDecoder(decoder) { null }) }, { null }, {})
        })

        fun start(text: String = "", sensitive: Boolean = false, terminal: Boolean = false) {
            host.text = text
            host.caret = text.length
            c.onEditorStarted(sensitive, terminal, text.length)
            c.selectMode(mode)
        }

        fun type(keys: String): String {
            keys.forEach { c.key(it.code) }
            return last.state.candidates.first().text
        }

        fun pick(word: String) {
            c.choose(last.revision, last.state.candidates.first { it.text == word }.id)
        }
    }

    @Test fun switchesHomophonesAcrossSchemesAndSegmentedInput() {
        for ((mode, keys) in listOf(InputMode.PINYIN to "yiyi", InputMode.DOUBLE_PINYIN to "yi", InputMode.T9 to "9494")) {
            with(Input(mode)) {
                start()
                repeat(2) {
                    type("a")
                    c.space()
                    type(keys)
                    pick("异议")
                }
                repeat(3) {
                    type("b")
                    c.space()
                    type(keys)
                    pick("意义")
                }
                start("提出")
                val before = reads
                assertEquals("异议", type(keys))
                assertEquals(before + 1, reads)
                start("人生")
                assertEquals("意义", type(keys))
                start("发出")
                assertEquals("意义", type(keys))
                start("提出。")
                assertEquals("意义", type(keys))
                if (mode == InputMode.PINYIN) {
                    start()
                    type("ayiyi")
                    pick("提出")
                    assertEquals("异议", last.state.candidates.first().text)
                    c.backspace()
                    assertEquals("提出", last.state.candidates.first().text)
                }
            }
        }
    }

    @Test fun snapshotStopsBeforeMirroredPreeditRegardlessOfDeliveryOrder() {
        assertEquals("对此提出", leftOfWord("对此提出", 0, 4, 4))
        assertEquals("对此提出", leftOfWord("对此提出yiyi", 0, 8, 4))
        assertEquals("对此提出", leftOfWord("对此提出yi", 30, 6, 34))
        assertEquals("", leftOfWord("对此提出y", -1, 5, 4))
        assertEquals("", leftOfWord("对此提出y", 0, 2, 4))
        assertEquals("文".repeat(24), leftOfWord("文".repeat(40) + "y", 0, 41, 40))
    }

    @Test fun delayedContextOnlyAffectsLaterKeysOfTheSameWord() {
        with(Input(InputMode.PINYIN)) {
            start()
            repeat(2) {
                type("a")
                c.space()
                type("yiyi")
                pick("异议")
            }
            repeat(4) { history.record("PINYIN|yiyi", "意义") }
            val pending = mutableListOf<(String) -> Unit>()
            deferred = pending
            start("提出")
            assertEquals("意义", type("y"))
            val displayed = last
            pending.removeAt(0)("提出")
            assertTrue(displayed === last)
            assertEquals("异议", type("iyi"))

            start("提出")
            type("y")
            c.clearComposing()
            type("y")
            pending.removeAt(0)("提出")
            assertEquals("意义", type("iyi"))
            start("人生")
            type("y")
            pending.removeAt(0)("提出")
            assertEquals("意义", type("iyi"))
            c.clearComposing()
            type("y")
            c.onExternalEditorMutation()
            pending.last()("提出")
            assertEquals("意义", type("iyi"))
        }
    }

    @Test fun externalAndRejectedCommitsCannotTrainContext() {
        with(Input(InputMode.PINYIN)) {
            repeat(3) {
                start("提出")
                type("yiyi")
                pick("异议")
                start()
                type("a")
                accepted = false
                c.space()
                accepted = true
                type("yiyi")
                pick("异议")
            }
            repeat(7) { history.record("PINYIN|yiyi", "意义") }
            start("提出")
            assertEquals("意义", type("yiyi"))
        }
    }

    @Test fun restrictedEditorsAndPlainDecodersNeverRead() {
        for (personalized in listOf(false, true)) with(Input(InputMode.PINYIN, personalized)) {
            start("已有", terminal = personalized)
            type("a")
            start("密码", sensitive = true)
            c.key('a'.code)
            assertEquals(0, reads)
        }
    }

    @Test fun deletingAnAcceptedWordCancelsItsContextReceipt() {
        val host = RecordingEditor().apply { sendDeleteKeyDeletesCodePoint = true }
        val timers = mutableListOf<() -> Unit>()
        lateinit var last: EngineEvent
        val port = object : EditorPort by host {
            override fun takeLearningReceipt() = true
        }
        val c = TextInputCoordinator(port, { last = it }, { _, _ ->
            FeelimeTextEngine(LearnedDecoder(Base(), "py") { history })
        }, delayPoster = { ms, run ->
            if (ms == 1500L) timers.add(run)
            val cancel: () -> Unit = {}
            cancel
        })
        c.onEditorStarted(false)
        c.selectMode(InputMode.PINYIN)
        repeat(2) {
            val start = host.caret
            c.key('a'.code)
            c.space()
            c.onEditorSelectionChanged(start, start, start + 2, start + 2)
            "yiyi".forEach { c.key(it.code) }
            c.choose(last.revision, last.state.candidates.first { it.text == "异议" }.id)
            c.onEditorSelectionChanged(start + 2, start + 2, start + 4, start + 4)
            c.backspace()
            c.onEditorSelectionChanged(start + 4, start + 4, start + 3, start + 3)
            timers.last()()
        }
        history.record("py|yiyi", "异议")
        assertNull(history.contextualHead("py|yiyi", listOf("异议"), "提出"))
        assertEquals(1024L, history.snapshot().getValue("py|yiyi|异议") and 0xffffffffL)
    }

    @Test fun weightingUndoForgetAndRestore() {
        val code = "py|a"
        fun head() = history.contextualHead(code, history.suggestions(code), "提出")
        repeat(5) { history.prepare(code, "异议", "提出", false)!!.invoke() }
        assertNull(head())
        history.prepare(code, "异议", "提出", true) // abandoned receipt
        assertNull(head())
        history.prepare(code, "异议", "提出", true)!!.invoke()
        assertEquals("异议", head())
        assertEquals(setOf("py|a|异议"), history.snapshot().keys)
        history.remove(code, "异议")
        history.record(code, "异议")
        assertNull(head())
        repeat(2) { history.prepare(code, "异议", "提出", true)!!.invoke() }
        history.replace(history.snapshot())
        assertNull(head())
        assertEquals("天𠀀", hanTail("前天𠀀"))
        assertEquals("天", hanTail("昨，天"))
    }

    @Test fun deletionReceiptSurvivesRecompositionOfTheSameLabel() {
        val base = object : CodeDecoder by Base() {
            override fun query(keys: String) = if (keys.isEmpty()) emptyList()
                else listOf(PinyinChoice(keys.length, "回报进展", 1.0, false))
        }
        val engine = FeelimeTextEngine(LearnedDecoder(base, "zrm") { history })
        val stamp = EngineStamp(1, 1, InputMode.DOUBLE_PINYIN)
        lateinit var last: EngineEvent
        fun send(c: EngineCommand) {
            engine.dispatch(EngineRequest(stamp, c)) { last = it }
        }
        send(EngineCommand.Start)
        history.record("zrm|hvbkjnvj", "回报进展")
        "hvbkjnvj".forEach { send(EngineCommand.Key(it.code, 0)) }
        send(EngineCommand.DeleteHighlighted)
        assertTrue(last.state.learnedDeleted)
        assertTrue(history.snapshot().isEmpty())
        assertEquals("回报进展", last.state.candidates.first().text)
        send(EngineCommand.DeleteHighlighted)
        assertFalse(last.state.learnedDeleted)
        assertEquals(EngineCode.NOT_DELETABLE, last.code)
    }
}
