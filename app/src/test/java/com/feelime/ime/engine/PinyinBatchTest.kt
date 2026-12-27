package com.feelime.ime.engine

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class PinyinBatchTest {
    private fun entry(keys: Int = 1, single: Int = 1, text: String = "你", score: Float = -1.25f,
                      length: Int = text.toByteArray().size): ByteArray {
        val bytes = text.toByteArray()
        return ByteBuffer.allocate(12 + bytes.size).order(ByteOrder.LITTLE_ENDIAN)
            .putShort(keys.toShort()).putShort(single.toShort()).putInt(length).putFloat(score)
            .put(bytes).array()
    }

    @Test fun readsUnalignedHeaderAndSupplementaryText() {
        assertEquals(emptyList<PinyinChoice>(), PinyinDecoder.parseChoices(byteArrayOf()))
        val batch = entry() + entry(256, 0, "𠀀好", 0.125f)
        assertEquals(listOf(PinyinChoice(1, "你", -1.25, true), PinyinChoice(256, "𠀀好", 0.125, false)),
            PinyinDecoder.parseChoices(batch))
    }

    @Test fun rejectsBrokenBatchEvenAfterValidEntry() {
        for (broken in listOf(entry(0), entry(257), entry(single = 2), entry(length = -1),
            entry(length = 0), entry(length = Int.MAX_VALUE), entry(score = Float.NaN),
            entry(score = Float.POSITIVE_INFINITY), entry().copyOf(11), entry().copyOf(14))) {
            assertThrows(IllegalStateException::class.java) { PinyinDecoder.parseChoices(entry() + broken) }
        }
    }
}
