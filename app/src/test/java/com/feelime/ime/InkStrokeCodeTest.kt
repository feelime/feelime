package com.feelime.ime

import com.feelime.ime.HandwritingInk.InkPoint
import org.junit.Assert.*
import org.junit.Test

class InkStrokeCodeTest {
    private val origin = InkPoint(10f, 10f)
    private fun line(x: Int, y: Int) = listOf(origin, InkPoint(10f + x, 10f + y))
    private val earth = listOf(line(39, -3), line(1, 27), line(60, -12))

    @Test fun separateStrokesAndCorners() {
        assertEquals("hshhshhsh", InkStrokeCode.encode(earth + earth + earth))
        val turn = line(30, 0) + InkPoint(40f, 45f)
        assertEquals("hshpnz", InkStrokeCode.encode(earth + listOf(line(-12, 30), line(14, 24), turn)))
        assertNull(InkStrokeCode.encode(earth))
        assertNull(InkStrokeCode.encode(earth + earth + listOf(listOf(origin))))
        assertNull(InkStrokeCode.encode(earth + earth + listOf(line(-12, 0))))
    }

    @Test fun exactSupplementPreservesHeadAndBudget() {
        val model = List(8) { InkCandidate(it.toString(), 1f / (it + 1)) }
        assertSame(model, InkStrokeCode.supplement(model, null))
        val result = InkStrokeCode.supplement(model, listOf("垚"))
        assertEquals(model.take(3), result.take(3))
        assertEquals("垚", result[3].text)
        assertEquals(model.subList(3, 7), result.drop(4))
    }
}
