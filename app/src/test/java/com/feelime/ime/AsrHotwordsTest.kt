package com.feelime.ime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class AsrHotwordsTest {
    private val tokens = File(System.getProperty("feelime.modelsDir") ?: "src/modelAssets/full", "asr-model/tokens.txt").readBytes()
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

    // X-ASR protocol on the pinned sherpa-onnx 1.13.6: native BPE encoding.
    private val xasrVocab = setOf("▁天", "▁气", "▁下", "▁雨", "▁姚", "▁程", "▁雾")

    @Test fun caseSensitiveModelSupportsSavedCapsAndExplicitMixedCaseNames() {
        assertEquals(listOf("CLAUDE", "claude", "Claude"), AsrHotwords.xasrSpellings("CLAUDE"))
        assertTrue("ChatGPT" in AsrHotwords.xasrSpellings("ChatGPT"))
        assertEquals(listOf("Don't Panic", "don't panic", "Don't panic", "DON'T PANIC"),
            AsrHotwords.xasrSpellings("Don't Panic"))
        val parsed = AsrHotwords.parseHotwordLines(listOf("ChatGPT:12", "chatgpt:12"))
        assertEquals("ChatGPT", parsed.single().spelling)
        assertEquals("CHATGPT", parsed.single().word)
    }

    @Test fun nativePunctuationVocabularyMatchesBothPinnedModels() {
        val bytes = File("src/main/assets/" + AsrHotwords.XASR_BPE_ASSET).readBytes()
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }
        assertEquals(AsrHotwords.XASR_BPE_SHA256, digest)
        val manifest = ModelManifest.parse(File("../models/manifest.json").readText())
        for (role in listOf("asr-xasr-streaming", "asr-xasr-final")) {
            assertEquals(AsrHotwords.XASR_TOKENS_SHA256,
                manifest.byRole(role)!!.files.single { it.path.endsWith("/tokens.txt") }.sha256)
        }
    }

    @Test fun xasrSeparatesHanziButKeepsEnglishWordsForNativeBpe() {
        assertEquals("天 气", AsrHotwords.encodeXasrPhrase("天气", xasrVocab))
        assertEquals("姚 程 FELIX", AsrHotwords.encodeXasrPhrase("姚程FELIX", xasrVocab))
        assertEquals("HELLO WORLD", AsrHotwords.encodeXasrPhrase("HELLO WORLD", xasrVocab))
        val encoded = AsrHotwords.encodeXasrWords(listOf("天气:15", "hello"), xasrVocab)
        assertEquals("天 气 :15/hello/Hello/HELLO", encoded.streamText)
        assertEquals(listOf("天气", "HELLO"), encoded.phrases)
    }

    @Test fun xasrRejectsUnsupportedGlyphsInsteadOfBiasingAPartialWord() {
        for (word in listOf("雾凇", "FELIX2", "123", "😀")) {
            assertThrows(IllegalArgumentException::class.java) { AsrHotwords.encodeXasrPhrase(word, xasrVocab) }
        }
    }

    @Test fun xasrLatinWeightsStayMonotonicAndBoundedWhileChineseWeightsArePreserved() {
        val scores = (10..200).map { AsrHotwords.xasrWeight("HELLO", it / 10.0) }
        assertTrue(scores.zipWithNext().all { (a, b) -> b > a })
        assertTrue(scores.all { it > 0 && it < 5 })
        assertEquals("hello :4.3/Hello :4.3/HELLO :4.3/天 气 :12", AsrHotwords.encodeXasrWords(
            listOf("hello:12", "天气:12"), xasrVocab).streamText)
        assertEquals("hello :4.6/Hello :4.6/HELLO :4.6", AsrHotwords.encodeXasrWords(listOf("hello:15"), xasrVocab).streamText)
        assertEquals("hello :4.8/Hello :4.8/HELLO :4.8", AsrHotwords.encodeXasrWords(listOf("hello:20"), xasrVocab).streamText)
        assertEquals(12.0, AsrHotwords.xasrWeight("天气", 12.0), 0.0)
        assertTrue(AsrHotwords.xasrWeight("天气HELLO", 20.0) < 5.0)
        // DEFAULT uses its existing native weight scale.
        assertEquals("HELLO :15", AsrHotwords.encodeWords(listOf("hello:15"),
            setOf("▁H", "▁E", "▁L", "▁O")).streamText)
    }

    @Test fun contextualFinalCanCorrectAFalseStreamingHotword() {
        val streaming = "我的编号是天齐八"
        val final = "我的编号是一七八"
        assertEquals(final, AsrHotwords.selectFinalText(streaming, final, listOf("天齐"), finalHasHotwords = true))
        assertEquals(streaming, AsrHotwords.selectFinalText(streaming, final, listOf("天齐")))
        assertEquals(streaming, AsrHotwords.selectFinalText(streaming, "", listOf("天齐"), finalHasHotwords = true))
    }

    @Test fun exportProductionHotwordProtocolForPinnedNativeCompatibilityTest() {
        val vocab = File("src/main/assets/asr-hotwords/xasr-punct-bpe.vocab").readLines()
            .map { it.substringBefore('\t') }.toSet()
        val output = File("build/asr-xasr-hotwords.txt")
        output.parentFile!!.mkdirs()
        output.writeText(AsrHotwords.encodeXasrWords(listOf("天气:15", "hello:7", "电脑"), vocab).streamText)
        assertEquals("天 气 :15/hello :3.4/Hello :3.4/HELLO :3.4/电 脑", output.readText())
        // Optional private regression set: never store user audio/phrases in git.
        System.getenv("FEELIME_ASR_HOTWORDS_FILE")?.let { path ->
            File("build/asr-xasr-private-hotwords.txt").writeText(
                AsrHotwords.encodeXasrWords(File(path).readLines(), vocab).streamText)
        }
    }
}
