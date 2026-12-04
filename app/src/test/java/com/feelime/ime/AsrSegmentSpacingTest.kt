package com.feelime.ime

import org.junit.Assert.assertEquals
import org.junit.Test

class AsrSegmentSpacingTest {
    @Test
    fun separatesAdjacentEnglishLettersAndDigits() {
        assertEquals(" Today", AsrSegmentSpacing.forNext("Monday", "Today"))
        assertEquals(" 3", AsrSegmentSpacing.forNext("v2", "3"))
    }

    @Test
    fun keepsChineseSegmentsAdjacent() {
        assertEquals("今天", AsrSegmentSpacing.forNext("昨天是", "今天"))
        assertEquals("Today", AsrSegmentSpacing.forNext("昨天是", "Today"))
    }

    @Test
    fun respectsExistingSpaceAndPunctuation() {
        assertEquals(" Today", AsrSegmentSpacing.forNext("Monday", " Today"))
        assertEquals("Today", AsrSegmentSpacing.forNext("Monday ", "Today"))
        assertEquals("Today", AsrSegmentSpacing.forNext("Monday.", "Today"))
        assertEquals("Today", AsrSegmentSpacing.forNext("Monday,", "Today"))
    }

    @Test
    fun emptySegmentsPassThrough() {
        assertEquals("", AsrSegmentSpacing.forNext("Monday", ""))
        assertEquals("Today", AsrSegmentSpacing.forNext("", "Today"))
    }

    @Test
    fun compactsOnlySingleLetterSpacesNextToChineseOrDigits() {
        val raw = "东风路 A 幢15号，身份证 123456 X，英文 USB 设备，I am ready，读 I’m。"
        val expected = "东风路A幢15号，身份证 123456X，英文 USB 设备，I am ready，读 I’m。"
        assertEquals(expected, AsrSegmentSpacing.forNext("", raw, compactLetters = true))
        assertEquals(raw, AsrSegmentSpacing.forNext("", raw))
    }

    @Test
    fun compactsSingleLettersAtSegmentBoundariesWithoutJoiningEnglishWords() {
        assertEquals("X", AsrSegmentSpacing.forNext("123456", "X", compactLetters = true))
        assertEquals("123", AsrSegmentSpacing.forNext("编号 X", "123", compactLetters = true))
        assertEquals(" USB", AsrSegmentSpacing.forNext("123456", "USB", compactLetters = true))
        assertEquals(" X", AsrSegmentSpacing.forNext("Type", "X", compactLetters = true))
        assertEquals(" X", AsrSegmentSpacing.forNext("123456", "X"))
    }

    @Test
    fun partialUpdatesAndFinalUseTheUnprefixedSegment() {
        assertEquals(" Today", AsrSegmentSpacing.forNext("Monday", "Today"))
        assertEquals(" Today is", AsrSegmentSpacing.forNext("Monday", "Today is"))
        assertEquals(" Today", AsrSegmentSpacing.forNext("Monday", "Today"))
        // A final correction can change the first character; its own first
        // character decides the boundary rather than the earlier partial.
        assertEquals(" 2day", AsrSegmentSpacing.forNext("Monday", "2day"))
        assertEquals("昨天", AsrSegmentSpacing.forNext("Monday", "昨天"))
    }
}
