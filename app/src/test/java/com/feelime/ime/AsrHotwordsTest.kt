package com.feelime.ime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class AsrHotwordsTest {
    private val tokens = File("src/modelAssets/full/asr-model/tokens.txt").readBytes()
    private val bpe = File("src/main/assets/asr-hotwords/bpe.vocab").readBytes()
    private val vocab = tokens.decodeToString().lines().map { it.substringBefore(' ') }.toSet()

    @Test fun rawMixedPhrasesReachNativeWithoutDoubleEncoding() {
        assertEquals("你好/HELLO/NEW YORK/GPU模式",
            AsrHotwords.encodeWords(listOf("你好", "hello", "New   York", "GPU模式"), vocab).streamText)
        assertEquals("", AsrHotwords.encodeWords(emptyList(), vocab).streamText)
        assertEquals("HELLO", AsrHotwords.encodeWords(listOf("hello", "HELLO"), vocab).streamText)
    }

    @Test fun unsupportedInputCannotEnterNativeProtocolParser() {
        for (word in listOf("你好/世界", "hello :99", "hello/#/world", "a\nb", "<unk>", "⌘⌥", "😀")) {
            assertThrows(IllegalArgumentException::class.java) { AsrHotwords.encodeWords(listOf(word), vocab) }
        }
    }

    @Test fun actualVocabularyAndShippedTokenizerMustMatchPinnedModel() {
        AsrHotwords.verifyResources(bpe, tokens)
        assertThrows(IllegalStateException::class.java) { AsrHotwords.verifyResources(bpe + 0, tokens) }
        assertThrows(IllegalStateException::class.java) { AsrHotwords.verifyResources(bpe, tokens + 0) }
    }

    @Test fun finalCorrectionIsPreservedWhenNoRecognizedHotwordIsLost() {
        assertEquals("你好，世界", AsrHotwords.selectFinalText("你好世介", "你好，世界", emptyList()))
        assertEquals("你好，世界", AsrHotwords.selectFinalText("你好世介", "你好，世界", listOf("微软")))
        assertEquals("New York is nice.", AsrHotwords.selectFinalText("NEWYORK IS NICE", "New York is nice.", listOf("NEW YORK")))
        assertEquals("使用语音识别。", AsrHotwords.selectFinalText("使用语 音识别", "使用语音识别。", listOf("语音识别")))
    }

    @Test fun recognizedHotwordSurvivesDestructiveFinalPass() {
        assertEquals("今天是礼拜二", AsrHotwords.selectFinalText("今天是礼拜二", "今天是李白二", listOf("礼拜")))
        assertEquals("NEW YORK IS NICE", AsrHotwords.selectFinalText("NEW YORK IS NICE", "New work is nice.", listOf("NEW YORK")))
        assertEquals("你好", AsrHotwords.selectFinalText("你好", "", listOf("你好")))
    }

    @Test fun latinWordFragmentsDoNotSuppressFinalCorrection() {
        assertEquals("The cathedral is old.", AsrHotwords.selectFinalText("THE CATHEDRAL IS OLD", "The cathedral is old.", listOf("CAT")))
        assertEquals("Categorize this.", AsrHotwords.selectFinalText("CATALOG THIS", "Categorize this.", listOf("CAT")))
    }

    @Test fun perWordWeightsSerializeIntoStreamProtocol() {
        val vocab = File("src/modelAssets/full/asr-model/tokens.txt").readBytes()
            .decodeToString().lineSequence().map { it.substringBefore(' ') }.toSet()
        val encoded = AsrHotwords.encodeWords(listOf("姚程:15", "星期一", "New York:7.5", "GPU : 2"), vocab)
        assertEquals("姚程 :15/星期一/NEW YORK :7.5/GPU :2", encoded.streamText)
        assertEquals(listOf("姚程", "星期一", "NEW YORK", "GPU"), encoded.phrases)
        // 05/5.0 规范化输出；同词同权重去重
        val normalized = AsrHotwords.encodeWords(listOf("姚程:05", "姚程 :5.0"), vocab)
        assertEquals("姚程 :5", normalized.streamText)
    }

    @Test fun weightedHotwordStillMatchesPlainPhraseInFinalPass() {
        // 权重条目的纯词形态仍参与终稿保留（双产物同一解析）
        assertEquals("姚程明天来开会", AsrHotwords.selectFinalText(
            "姚程明天来开会", "姚城明天来开会。", listOf("姚程")))
    }

    @Test fun hotweightSyntaxRejectsBadLines() {
        for (line in listOf("姚程:0", "姚程:21", "姚程:-1", "姚程:999", "姚程:", ":15",
                            "姚程:abc", "姚程:5:6", "姚程:1e1", "姚程:+5", "姚程:.5",
                            "姚程:5abc", "姚程：5：6")) {
            assertThrows(IllegalArgumentException::class.java) {
                AsrHotwords.parseHotwordLines(listOf(line))
            }
        }
        // 合法边界：1、20、一位小数
        AsrHotwords.parseHotwordLines(listOf("姚程:1", "星期一 :20", "GPU:7.5"))
    }

    @Test fun fullWidthColonIsAcceptedAsSeparator() {
        // 防呆：全角冒号按权重分隔符识别，规范化为英文冒号
        val parsed = AsrHotwords.parseHotwordLines(listOf("姚程：15", "星期一 ： 2.5"))
        assertEquals(15.0, parsed[0].weight)
        assertEquals(2.5, parsed[1].weight)
    }

    @Test fun hotweightConflictsAndLimitsReportOriginalLines() {
        val conflict = assertThrows(IllegalArgumentException::class.java) {
            AsrHotwords.parseHotwordLines(listOf("姚程:5", "别的词", "姚程:8"))
        }
        assertTrue(conflict.message!!.contains("第 3 行"))
        val full = assertThrows(IllegalArgumentException::class.java) {
            AsrHotwords.parseHotwordLines(List(51) { "词$it" })
        }
        assertTrue(full.message!!.contains("最多"))
        val long = assertThrows(IllegalArgumentException::class.java) {
            AsrHotwords.parseHotwordLines(listOf("a".repeat(31)))
        }
        assertTrue(long.message!!.contains("第 1 行"))
    }

    @Test fun parsePreservesOriginalLineNumbersAndLimits() {
        // 空行跳过但行号保持：第 3 行的错报第 3 行
        val e = assertThrows(IllegalArgumentException::class.java) {
            AsrHotwords.parseHotwordLines(listOf("星期一", "", "姚程:0"))
        }
        assertTrue(e.message!!.contains("第 3 行"))
        // 50 行上限按非空行计（去重前）
        val many = (1..50).map { "词$it" }
        AsrHotwords.parseHotwordLines(many)
        val over = assertThrows(IllegalArgumentException::class.java) {
            AsrHotwords.parseHotwordLines(many + listOf("", "第52个词"))
        }
        assertTrue(over.message!!.contains("最多"))
        // 原始行首尾 tab 属于输入内容：控制字符检查在原始行上执行
        val tabbed = assertThrows(IllegalArgumentException::class.java) {
            AsrHotwords.parseHotwordLines(listOf("姚程\t:5"))
        }
        // \t 被 trim 掉后词合法——但 ISO control 检查应看原始行
        // （本实现 value 原文检查，\t 是 ISO control → 拒绝）
        assertTrue(tabbed.message!!.contains("分隔符"))
    }

    @Test fun weightedLongWordSurvivesTheReadPath() {
        // 30 字词 + :15 保存合法；读取端不得按整行长度丢弃
        val word = "a".repeat(30)
        val parsed = AsrHotwords.parseHotwordLines(listOf("$word:15"))
        assertEquals(word.uppercase(), parsed[0].word)  // 词规范化含大写化
        assertEquals(15.0, parsed[0].weight)
    }

    // ---- X-ASR (#124) pretokenization ----

    // 仿 X-ASR 的 sentencepiece 结构：CJK 一字一 piece（▁+字），英文全大写
    // 词首（▁HE）+ 大写 subword（LL/O）。与发布频道的非 punct tokenizer 一致。
    private val xasrVocab = setOf(
        "▁天", "▁气", "▁下", "▁雨", "▁姚", "▁程", "▁雾", "▁星", "▁期", "▁",
        "▁F", "▁C", "▁G", "▁P", "▁HE", "▁WE", "▁DEAD", "▁TODAY",
        "E", "EL", "I", "X", "LI", "HA", "T", "TH", "U", "B", "LL", "O", "A", "ER", "Y", "ON", "LINE", "DE", "CLA",
    )

    @Test fun xasrCjkIsOnePiecePerHanzi() {
        assertEquals("▁天 ▁气", AsrHotwords.encodeXasrPhrase("天气", xasrVocab))
        assertEquals("▁下 ▁雨", AsrHotwords.encodeXasrPhrase("下雨", xasrVocab))
        assertEquals("▁姚 ▁程", AsrHotwords.encodeXasrPhrase("姚程", xasrVocab))
    }

    @Test fun xasrUppercaseLatinRunIsCutByGreedyLongestPrefix() {
        assertEquals("▁F EL I X", AsrHotwords.encodeXasrPhrase("FELIX", xasrVocab))
        assertEquals("▁HE LL O", AsrHotwords.encodeXasrPhrase("HELLO", xasrVocab))
    }

    @Test fun xasrMixedRunsAndDroppedGlyphs() {
        assertEquals("▁姚 ▁程 ▁F EL I X", AsrHotwords.encodeXasrPhrase("姚程FELIX", xasrVocab))
        // 凇 无 piece：跳过，剩下的 雾 仍编码
        assertEquals("▁雾", AsrHotwords.encodeXasrPhrase("雾凇", xasrVocab))
        // 数字无 piece：跳过
        assertEquals("▁F EL I X", AsrHotwords.encodeXasrPhrase("FELIX2", xasrVocab))
        // 全不支持字符（裸 ▁ 也是无内容的词首 piece）：空 phrase
        assertEquals("", AsrHotwords.encodeXasrPhrase("123", xasrVocab))
    }

    @Test fun xasrUppercasesAndSerializesWeight() {
        // parseHotwordLines 统一大写化：X-ASR 的英文 piece 全是大写（▁HE + LL/O），
        // 大写化后 greedy 才能命中词首/subword。
        val encoded = AsrHotwords.encodeXasrWords(listOf("天气:15", "Felix"), xasrVocab)
        assertEquals("▁天 ▁气 :15/▁F EL I X", encoded.streamText)
        assertEquals(listOf("天气", "FELIX"), encoded.phrases)
    }
}
