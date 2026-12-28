package com.feelime.ime.engine

import org.junit.Assert.*
import org.junit.Test

class EngineRecoveryTest {
    private val stamp = EngineStamp(1, 2, InputMode.PINYIN)
    private open class Decoder : CodeDecoder {
        var closed = false
        override fun open() {}
        override fun close() { closed = true }
        override fun endsInPick(keys: String) = keys == "ni"
        override fun query(keys: String) = when (keys) {
            "ni", "ni'hao" -> listOf(PinyinChoice(2, "你", 1.0, true))
            else -> emptyList()
        }
    }

    private fun TextEngine.send(command: EngineCommand): EngineEvent {
        val events = mutableListOf<EngineEvent>()
        assertEquals(DispatchAck.Accepted, dispatch(EngineRequest(stamp, command)) { events.add(it) })
        assertTrue(events.none { it.phase == Phase.ERROR })
        return events.last()
    }

    private fun TextEngine.key(ch: Char) = send(EngineCommand.Key(ch.code, 0))

    @Test fun fallbackOwnsRevisionsAndClosesOnlyFailedSession() {
        val failed = object : Decoder() {
            override fun open() = throw UnsatisfiedLinkError()
        }
        val replacement = Decoder()
        var notices = 0
        val engine = StartupFallback("addon", { FeelimeTextEngine(failed) },
            { FeelimeTextEngine(replacement) }, { notices++ })
        assertEquals(Phase.READY, engine.send(EngineCommand.Start).phase)
        assertTrue(failed.closed)
        assertFalse(replacement.closed)
        assertEquals("addon", engine.schemaId())
        engine.key('n')
        val ready = engine.key('i')
        assertEquals("你", engine.send(EngineCommand.Choose(ready.revision, ready.state.candidates.single().id)).state.commit)
        engine.send(EngineCommand.Close)
        assertTrue(replacement.closed)
        assertEquals(1, notices)
    }

    @Test fun factoryFailureAndDoubleFailureTerminateOnce() {
        val events = mutableListOf<EngineEvent>()
        val failed = object : Decoder() {
            override fun open() = throw EngineFailure(EngineCode.ENGINE_DATA_MISMATCH)
        }
        val engine = StartupFallback(null, { error("factory failed") }, { FeelimeTextEngine(failed) },
            { error("no success notification") })
        engine.dispatch(EngineRequest(stamp, EngineCommand.Start)) { events.add(it) }
        assertEquals(listOf(Phase.LOADING, Phase.ERROR), events.map { it.phase })
        assertTrue(failed.closed)
    }

    @Test fun chinesePunctuationAtRestAndAfterComposition() {
        val engine = FeelimeTextEngine(Decoder())
        engine.send(EngineCommand.Start)
        val input = ",.?!:;()<>[]{}\\/^_|+-@"
        assertEquals("，。？！：；（）《》「」『』、、……——·+-@",
            input.map { engine.key(it).state.commit }.joinToString(""))
        engine.key('n')
        engine.key('i')
        assertEquals("你！", engine.key('!').state.commit)
        assertEquals("，", engine.key(',').state.commit)
    }

    @Test fun quotesBelongToTheSessionAndDoNotReplaceSpellingKeys() {
        val engine = FeelimeTextEngine(Decoder())
        engine.send(EngineCommand.Start)
        assertEquals("“", engine.key('"').state.commit)
        assertEquals("‘", engine.key('\'').state.commit)
        engine.key('x')
        engine.key('i')
        assertEquals("xi'", engine.key('\'').state.inputKeys)
        engine.send(EngineCommand.Backspace)
        engine.send(EngineCommand.EnterRaw)
        assertEquals("’", engine.key('\'').state.commit)
        assertEquals("”", engine.key('"').state.commit)
        assertEquals("“", engine.key('"').state.commit)
        val other = FeelimeTextEngine(object : Decoder() {
            override fun accepts(key: Char) = key == ';' || super.accepts(key)
        })
        other.send(EngineCommand.Start)
        assertEquals("“", other.key('"').state.commit)
        assertEquals(";", other.key(';').state.inputKeys)
    }

    @Test fun implicitSeparatorAndPartialSelectionUndo() {
        val engine = FeelimeTextEngine(Decoder())
        engine.send(EngineCommand.Start)
        engine.key('n')
        engine.key('i')
        assertEquals("ni'h", engine.key('h').state.rawInput)
        assertEquals("ni", engine.send(EngineCommand.Backspace).state.rawInput)
        engine.key('h')
        engine.key('a')
        val result = engine.key('o')
        val partial = engine.send(EngineCommand.Choose(result.revision, result.state.candidates.single().id))
        assertNull(partial.state.commit)
        assertTrue(partial.state.composing.startsWith("你"))
        val undone = engine.send(EngineCommand.Backspace)
        assertEquals("ni'hao", undone.state.rawInput)
        assertEquals("你", undone.state.candidates.single().text)
    }

    @Test fun restoredHistoryCancelsPendingReceipt() {
        val history = SelectionHistory(emptyMap<String, Long>(), { _, _, _ -> }, { 20000L })
        val pending = checkNotNull(history.prepare("pinyin|ni", "你"))
        history.replace(emptyMap<String, Long>())
        pending()
        assertTrue(history.snapshot().isEmpty())
    }

    @Test fun fuzzyAndGroupedSpellingsRetainExactPicker() {
        val source = "nan\tnan\t-\n".toByteArray()
        val strict = SpellingTable.build(source, 0, false)
        assertFalse(strict.decodeToString().contains("lan\t"))
        val fuzzy = SpellingTable.build(source, FuzzyPinyin.BIT_NL, true)
        assertTrue(fuzzy.decodeToString().contains("lan\tnan\tfuzzy"))
        val projected = SpellingTable.project(strict, "a".repeat(26), "X").decodeToString()
        assertTrue(projected.contains("Xnan\tnan\t-"))
    }

    @Test fun flypyShortCodePrecedesHeavyPrefixAndDuplicates() {
        val engine = FlypyDecoder { "...\n甲\tab\t1\n乙\tabcd\t90\n甲\tab\t2\n".byteInputStream() }
        engine.open()
        assertEquals(listOf("甲", "乙"), engine.query("ab").map { it.text })
        assertEquals("乙", engine.query("abcd").single().text)
        engine.close()
    }
}
