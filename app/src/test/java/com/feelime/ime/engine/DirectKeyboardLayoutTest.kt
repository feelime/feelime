package com.feelime.ime.engine

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class DirectKeyboardLayoutTest {

    private fun key(id: String = "thanks", label: String = "谢谢") = JSONObject()
        .put("id", id)
        .put("label", label)
        .put("tap", JSONObject().put("type", "text").put("text", label))

    private fun layout(vararg keys: JSONObject): JSONObject = JSONObject()
        .put("formatVersion", 2)
        .put(
            "rows",
            JSONArray().put(
                JSONObject().put("id", "r1").put("keys", JSONArray().apply { keys.forEach { put(it) } }),
            ),
        )

    @Test
    fun preservesSafeAppearanceAndExplicitGestureOptOut() {
        val styled = key().put("style",JSONObject().put("fontSize",14).put("fontFamily","monospace")
            .put("color",JSONObject().put("light","#123456").put("dark","#ABCDEF")))
            .put("inheritGestures",false).put("horizontalGesture","none").put("icon","backspace")
        val normalized=DirectKeyboardLayout.validate(layout(styled)).getJSONObject(0).getJSONArray("keys").getJSONObject(0)
        assertEquals(false,normalized.getBoolean("inheritGestures"))
        assertEquals("#abcdef",normalized.getJSONObject("style").getJSONObject("color").getString("dark"))
        assertThrows(AddonException::class.java) { DirectKeyboardLayout.validate(layout(key().put("style",JSONObject().put("backgroundColor","url(http://example.com)")))) }
        assertThrows(AddonException::class.java) { DirectKeyboardLayout.validate(layout(key().put("style",JSONObject().put("fontSize",2)))) }
    }

    @Test
    fun acceptsExistingCustomKeyOperationsButRejectsExecutablePayloads() {
        val action=JSONObject().put("type","sequence").put("steps",JSONArray()
            .put(JSONObject().put("text","hello"))
            .put(JSONObject().put("combo",JSONArray().put("Ctrl").put("C")))
            .put(JSONObject().put("panel","clipboard")))
        DirectKeyboardLayout.validate(layout(key().put("hold",action)))
        for (uri in listOf("javascript:alert(1)","file:///tmp/a")) {
            val bad=JSONObject().put("type","sequence").put("steps",JSONArray().put(JSONObject().put("open",uri)))
            assertThrows(AddonException::class.java) { DirectKeyboardLayout.validate(layout(key().put("hold",bad))) }
        }
    }

    @Test
    fun acceptsStarterShapeAndDefaultsWidth() {
        val rows = DirectKeyboardLayout.validate(layout(key()))
        val key = rows.getJSONObject(0).getJSONArray("keys").getJSONObject(0)
        assertEquals(1, key.getInt("width"))
        assertEquals("谢谢", key.getString("label"))
    }

    @Test
    fun acceptsEmojiAndChoices() {
        val key = key().put("label", "👨‍👩‍👧")
            .put(
                "hold", JSONObject().put("type", "choices").put(
                    "items",
                    JSONArray()
                        .put(JSONObject().put("id", "a").put("label", "正式").put("text", "非常感谢"))
                        .put(JSONObject().put("id", "b").put("label", "熟人").put("text", "多谢")),
                ),
            )
        DirectKeyboardLayout.validate(layout(key))
    }

    @Test
    fun rejectsUnknownField() {
        val key = key().put("script", "alert(1)")
        assertThrows(AddonException::class.java) {
            DirectKeyboardLayout.validate(layout(key))
        }
    }

    @Test
    fun rejectsMissingTap() {
        val key = JSONObject().put("id", "x").put("label", "X")
        assertThrows(AddonException::class.java) {
            DirectKeyboardLayout.validate(layout(key))
        }
    }

    @Test
    fun rejectsDuplicateKeyIdsAndBadIds() {
        assertThrows(AddonException::class.java) {
            DirectKeyboardLayout.validate(layout(key("dup"), key("dup")))
        }
        assertThrows(AddonException::class.java) {
            DirectKeyboardLayout.validate(layout(key("Bad-Id")))
        }
    }

    @Test
    fun rejectsWidthAndLabelBounds() {
        assertThrows(AddonException::class.java) {
            DirectKeyboardLayout.validate(layout(key().put("width", 0)))
        }
        assertThrows(AddonException::class.java) {
            DirectKeyboardLayout.validate(layout(key(label = "一二三四五六七八九十一二三")))
        }
    }

    @Test
    fun rejectsControlAndBidiCharacters() {
        assertThrows(AddonException::class.java) {
            DirectKeyboardLayout.validate(layout(key().put("tap", JSONObject()
                .put("type", "text").put("text", "a‮b"))))
        }
        assertThrows(AddonException::class.java) {
            DirectKeyboardLayout.validate(layout(key().put("tap", JSONObject()
                .put("type", "text").put("text", "a\u0000b"))))
        }
    }

    @Test
    fun rejectsUnknownActionAndEditName() {
        assertThrows(AddonException::class.java) {
            DirectKeyboardLayout.validate(layout(key().put("tap", JSONObject()
                .put("type", "script").put("text", "x"))))
        }
        assertThrows(AddonException::class.java) {
            DirectKeyboardLayout.validate(layout(key().put("tap", JSONObject()
                .put("type", "edit").put("name", "deleteAll"))))
        }
    }

    @Test
    fun choicesAreHoldOnly() {
        val choices = JSONObject().put("type", "choices").put(
            "items", JSONArray().put(JSONObject().put("id", "a").put("label", "A").put("text", "a")),
        )
        assertThrows(AddonException::class.java) {
            DirectKeyboardLayout.validate(layout(key().put("up", choices)))
        }
        DirectKeyboardLayout.validate(layout(key().put("hold", choices)))
    }

    @Test
    fun acceptsSystemActionsAndShift() {
        val system = key().put("tap", JSONObject().put("type", "system").put("name", "symbols"))
        DirectKeyboardLayout.validate(layout(system))
        val shift = key().put("tap", JSONObject().put("type", "edit").put("name", "shift"))
        DirectKeyboardLayout.validate(layout(shift))
        val unknown = key().put("tap", JSONObject().put("type", "system").put("name", "reboot"))
        assertThrows(AddonException::class.java) {
            DirectKeyboardLayout.validate(layout(unknown))
        }
    }

    @Test
    fun rejectsTooManyRowsAndChoices() {
        val rows = JSONArray()
        for (i in 0 until 5) {
            rows.put(JSONObject().put("id", "r$i").put("keys", JSONArray().put(key("k$i"))))
        }
        assertThrows(AddonException::class.java) {
            DirectKeyboardLayout.validate(JSONObject().put("formatVersion", 2).put("rows", rows))
        }
        // 4 行是上限：第四行就是自定义底行；第五行必须被拒绝。
        val four = JSONArray()
        for (i in 0 until 4) {
            four.put(JSONObject().put("id", "r$i").put("keys", JSONArray().put(key("k$i"))))
        }
        assertEquals(4, DirectKeyboardLayout.validate(
            JSONObject().put("formatVersion", 2).put("rows", four)).length())
        val items = JSONArray()
        for (i in 0 until 9) {
            items.put(JSONObject().put("id", "c$i").put("label", "L").put("text", "t"))
        }
        assertThrows(AddonException::class.java) {
            DirectKeyboardLayout.validate(layout(key().put("hold",
                JSONObject().put("type", "choices").put("items", items))))
        }
    }

    @Test
    fun rejectsCoercedStringFields() {
        // Android 的 optString 会把数字/布尔转成文本：必须显式拒绝。
        assertThrows(AddonException::class.java) {
            DirectKeyboardLayout.validate(layout(key().put("label", 123)))
        }
        assertThrows(AddonException::class.java) {
            DirectKeyboardLayout.validate(layout(key().put("tap",
                JSONObject().put("type", "text").put("text", false))))
        }
    }

    @Test
    fun strictJsonRejectsDuplicateAndTrailingContent() {
        assertThrows(AddonException::class.java) {
            StrictJson.parseObject("""{"formatVersion":2,"formatVersion":2,"rows":[]}""")
        }
        assertThrows(AddonException::class.java) {
            StrictJson.parseObject("""{"formatVersion":2,"rows":[]} extra""")
        }
        assertEquals(
            2,
            StrictJson.parseObject("""{"formatVersion":2,"rows":[]}""")
                .getInt("formatVersion"),
        )
    }

    @Test
    fun rejectsWrongFormatVersion() {
        val bad = layout(key()).put("formatVersion", 1)
        assertThrows(AddonException::class.java) {
            DirectKeyboardLayout.validate(bad)
        }
        assertTrue(bad.has("rows"))
    }
}
