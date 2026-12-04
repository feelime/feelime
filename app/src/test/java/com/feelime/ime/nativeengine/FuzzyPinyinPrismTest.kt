package com.feelime.ime.nativeengine

import com.feelime.ime.engine.BaseDictFiles
import com.feelime.ime.engine.FuzzyPinyin
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Verifies all 5 fuzzy-pinyin groups (31 non-zero masks) have packaged prism
 * binaries registered in engine-data/MANIFEST.json, that BaseDictFiles builds
 * isolated algebra rules for each of the 5 bit groups (平翘舌, n/l, f/h, r/l,
 * 前后鼻音), and that the default fuzzy prism spelling table maps them cleanly.
 *
 * Replaces repetitive per-group UI toggling in device_input_prefs_verify.py;
 * the device gate keeps an end-to-end toggle + isolation + restore check.
 */
class FuzzyPinyinPrismTest {
    @Test
    fun allThirtyOneMasksArePackagedAndRegistered() {
        val rimeDir = repoDir("app/src/main/assets/engine-data/rime")
        val manifest = JSONObject(
            repoFile("app/src/main/assets/engine-data/MANIFEST.json").readText(),
        ).getJSONObject("files")

        assertEquals(31, FuzzyPinyin.MASK_ALL)
        for (mask in 1..FuzzyPinyin.MASK_ALL) {
            val fullName = "${BaseDictFiles.fuzzyVariant(mask)}.prism.bin"
            val t9Name = "${BaseDictFiles.fuzzyVariantOf(FuzzyPinyin.T9_SCHEMA_ID, mask)}.prism.bin"
            assertTrue("missing $fullName", File(rimeDir, fullName).length() > 0)
            assertTrue("unregistered rime/$fullName", manifest.has("rime/$fullName"))
            assertTrue("missing $t9Name", File(rimeDir, t9Name).length() > 0)
            assertTrue("unregistered rime/$t9Name", manifest.has("rime/$t9Name"))
        }
    }

    @Test
    fun fiveFuzzyGroupsExpandIndependentlyInVariantSchemas() {
        val template = repoFile("app/src/main/assets/engine-data/rime/luna_pinyin_fuzzy.schema.yaml")
            .readText()

        val m1 = BaseDictFiles.variantSchema(template, FuzzyPinyin.BIT_PINGQIAOSHE)
        val m2 = BaseDictFiles.variantSchema(template, FuzzyPinyin.BIT_NL)
        val m4 = BaseDictFiles.variantSchema(template, FuzzyPinyin.BIT_FH)
        val m8 = BaseDictFiles.variantSchema(template, FuzzyPinyin.BIT_RL)
        val m16 = BaseDictFiles.variantSchema(template, FuzzyPinyin.BIT_NASAL)

        assertTrue("bit 1 contains z/zh", m1.contains("derive/^([zcs])h/\$1/"))
        assertFalse("bit 1 excludes n/l", m1.contains("derive/^n/l/"))
        assertTrue("bit 2 contains n/l", m2.contains("derive/^n/l/"))
        assertFalse("bit 2 excludes z/zh", m2.contains("derive/^([zcs])h/\$1/"))
        assertTrue("bit 4 contains f/h", m4.contains("derive/^f/h/"))
        assertFalse("bit 4 excludes r/l", m4.contains("derive/^r/l/"))
        assertTrue("bit 8 contains r/l", m8.contains("derive/^r/l/"))
        assertFalse("bit 8 excludes f/h", m8.contains("derive/^f/h/"))
        assertTrue("bit 16 contains nasal", m16.contains("derive/an\$/ang/") && m16.contains("derive/eng\$/en/"))
        assertFalse("bit 16 excludes n/l", m16.contains("derive/^n/l/"))
    }

    @Test
    fun defaultFuzzyPrismTableMapsCoreGroups() {
        val map = mutableMapOf<String, MutableSet<String>>()
        var current = ""
        repoFile("app/src/main/assets/engine-data/rime/luna_pinyin_fuzzy.prism.txt")
            .useLines { lines ->
                lines.forEach { line ->
                    val fields = line.split('\t')
                    if (fields.size < 2) return@forEach
                    if (fields[0].isNotEmpty()) current = fields[0]
                    if (current.isNotEmpty()) {
                        map.getOrPut(current) { linkedSetOf() }.add(fields[1])
                    }
                }
            }

        assertTrue("n/l: nian -> lian", "lian" in (map["nian"] ?: emptySet()))
        assertTrue("平翘舌: zan -> zhan", "zhan" in (map["zan"] ?: emptySet()))
        assertTrue("前后鼻音: zhon -> zhong", "zhong" in (map["zhon"] ?: emptySet()))
    }

    private fun repoFile(path: String): File = locate(path, expectFile = true)
    private fun repoDir(path: String): File = locate(path, expectFile = false)

    private fun locate(path: String, expectFile: Boolean): File {
        val userDir = System.getProperty("user.dir") ?: error("user.dir is unavailable")
        var current = File(userDir).canonicalFile
        repeat(8) {
            val candidate = File(current, path)
            if (if (expectFile) candidate.isFile else candidate.isDirectory) return candidate
            current = current.parentFile ?: return@repeat
        }
        error("could not locate $path from ${System.getProperty("user.dir")}")
    }
}
