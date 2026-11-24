package com.feelime.ime.agent

import com.feelime.ime.engine.AddonException
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** 分组布局与引擎来源：分组被 schema 编译固定，不能被布局编辑改掉。 */
class KeyboardDraftEngineTest {

    private fun draft(
        layout: JSONObject,
        inputMode: String = "pinyin",
        engineBase: String = "",
        engineGroups: List<String> = emptyList(),
    ) = KeyboardDraft(
        draftId = "draft-engine-test",
        rev = 1,
        nameZh = "测试",
        nameEn = "Test",
        shortZh = "测",
        shortEn = "T",
        versionCode = 1,
        layout = layout,
        undo = null,
        inputMode = inputMode,
        engineBase = engineBase,
        engineGroups = engineGroups,
    )

    private fun groupedLayout(keys: List<String> = GROUP14): JSONObject {
        val rows = JSONArray()
        rows.put(JSONObject().put("keys", JSONArray(keys.take(5))))
        rows.put(JSONObject().put("keys", JSONArray(keys.subList(5, 10))))
        rows.put(JSONObject().put("keys", JSONArray(keys.drop(10))))
        return JSONObject().put("formatVersion", 1).put("rows", rows)
    }

    @Test
    fun groupedDraftRejectsSplittingAGroup() {
        val groups = KeyboardTemplates.engineGroups(groupedLayout())
        val split = GROUP14.toMutableList().also { it[0] = "q" }
        // "qw" -> "q" 会漏掉 w；把 w 挪到别的键同样改变分组。
        split.add("w")
        val error = assertThrows(AddonException::class.java) {
            draft(
                groupedLayout(split),
                engineBase = KeyboardTemplates.ENGINE_BASE_PINYIN14,
                engineGroups = groups,
            ).validateLayout()
        }
        assertEquals("BAD_LAYOUT", error.code)
    }

    @Test
    fun groupedDraftAllowsReorderingKeys() {
        val groups = KeyboardTemplates.engineGroups(groupedLayout())
        val reordered = GROUP14.reversed()
        val normalized = draft(
            groupedLayout(reordered),
            engineBase = KeyboardTemplates.ENGINE_BASE_PINYIN14,
            engineGroups = groups,
        ).validateLayout()
        val rows = normalized.getJSONArray("rows")
        assertEquals(3, rows.length())
        assertEquals(14, (0 until rows.length()).sumOf { r ->
            rows.getJSONObject(r).getJSONArray("keys").length()
        })
    }

    @Test
    fun stockSchemaRejectsGroupedKeys() {
        val error = assertThrows(AddonException::class.java) {
            draft(groupedLayout(), inputMode = "pinyin").validateLayout()
        }
        assertEquals("BAD_LAYOUT", error.code)
    }

    private fun letterLayout(): JSONObject {
        val letters = "qwertyuiopasdfghjklzxcvbnm".map { it.toString() }
        val rows = JSONArray()
        rows.put(JSONObject().put("keys", JSONArray(letters.take(10))))
        rows.put(JSONObject().put("keys", JSONArray(letters.subList(10, 19))))
        rows.put(JSONObject().put("keys", JSONArray(letters.drop(19))))
        return JSONObject().put("formatVersion", 1).put("rows", rows)
    }

    @Test
    fun stockSchemaAcceptsSingleLetterPermutation() {
        draft(letterLayout(), inputMode = "pinyin").validateLayout()
    }

    @Test
    fun legacyGroupedDraftInfersItsEngineBase() {
        val json = JSONObject()
            .put("draftId", "draft-legacy-grouped")
            .put("rev", 3)
            .put("inputMode", "double-pinyin")
            .put("layout", groupedLayout())
        val parsed = KeyboardDraft.fromJson(json)
        assertEquals(KeyboardTemplates.ENGINE_BASE_DP14, parsed.engineBase)
        assertEquals(GROUP14.sorted(), parsed.engineGroups.sorted())
        parsed.validateLayout()
    }

    @Test
    fun legacySingleLetterDraftStaysOnStockSchema() {
        val json = JSONObject()
            .put("draftId", "draft-legacy-26")
            .put("rev", 1)
            .put("inputMode", "pinyin")
            .put("layout", letterLayout())
        val parsed = KeyboardDraft.fromJson(json)
        assertEquals("", parsed.engineBase)
        assertEquals(emptyList<String>(), parsed.engineGroups)
    }

    @Test
    fun t9DraftAllowsReorderingButNotRegrouping() {
        val layout = KeyboardTemplates.layout(KeyboardTemplates.T9)
        val groups = com.feelime.ime.engine.EngineKeyboardLayout.groups(layout)
        val reordered = JSONObject(layout.toString())
        val rows = reordered.getJSONArray("rows")
        val first = JSONObject(rows.getJSONObject(0).toString())
        val second = JSONObject(rows.getJSONObject(1).toString())
        rows.put(0, second)
        rows.put(1, first)
        draft(reordered, inputMode = "t9").validateLayout()

        val split = JSONObject(layout.toString())
        split.getJSONArray("rows").getJSONObject(0).getJSONArray("keys")
            .put(0, "ab")
            .put(1, "cdef")
        val error = assertThrows(AddonException::class.java) {
            draft(split, inputMode = "t9").validateLayout()
        }
        assertEquals("BAD_LAYOUT", error.code)
        assertEquals(8, groups.size)
    }

    @Test
    fun t9DraftRoundTripsThroughJson() {
        val source = draft(
            KeyboardTemplates.layout(KeyboardTemplates.T9),
            inputMode = "t9",
        )
        val restored = KeyboardDraft.fromJson(source.toJson())
        assertEquals("t9", restored.inputMode)
        assertEquals("", restored.engineBase)
        restored.validateLayout()
    }

    @Test
    fun engineBaseAndGroupsSurviveJsonRoundTrip() {
        val source = draft(
            groupedLayout(),
            engineBase = KeyboardTemplates.ENGINE_BASE_DP14,
            engineGroups = GROUP14,
        )
        val restored = KeyboardDraft.fromJson(source.toJson())
        assertEquals(source.engineBase, restored.engineBase)
        assertEquals(source.engineGroups, restored.engineGroups)
    }

    private companion object {
        val GROUP14 = listOf(
            "qw", "er", "ty", "ui", "op",
            "as", "df", "gh", "jk", "l",
            "zx", "cv", "bn", "m",
        )
    }
}
