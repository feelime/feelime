package com.feelime.ime.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DomainDictStoreTest {
    @Test
    fun catalogIdsAreUniqueAndPenaltiesAreNonNegative() {
        val ids = DomainDictStore.CATALOG.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
        assertTrue(ids.containsAll(listOf("tech", "medical", "stem", "culture", "places", "food", "acg")))
        for (pack in DomainDictStore.CATALOG) {
            assertTrue("penalty >= 0 for ${pack.id}", pack.penalty >= 0f)
            assertTrue("upstreamPaths non-empty for ${pack.id}", pack.upstreamPaths.isNotEmpty())
            assertTrue("approxKb > 0 for ${pack.id}", pack.approxKb > 0)
            assertNotNull(DomainDictStore.findPack(pack.id))
        }
        // ACG pack carries stronger down-weighting than general professional domains
        val acg = DomainDictStore.findPack("acg")!!
        val tech = DomainDictStore.findPack("tech")!!
        assertTrue(acg.penalty > tech.penalty)
    }
}
