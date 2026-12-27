package com.feelime.ime.engine

import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DictionaryFileTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun verifiedReplacementOnly() {
        val target = File(folder.root, "index")
        target.writeText("old")
        val hash = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
        fun install(value: String) = DictionaryFile.install(target, 3, hash) { value.byteInputStream() }
        for (invalid in listOf("ab", "abd", "abcd")) {
            assertTrue(runCatching { install(invalid) }.isFailure)
            assertEquals("old", target.readText())
            assertFalse(File(folder.root, ".install.tmp").exists())
        }
        File(folder.root, ".install.tmp").writeText("abandoned")
        assertEquals("abc", install("abc").readText())
    }
}
