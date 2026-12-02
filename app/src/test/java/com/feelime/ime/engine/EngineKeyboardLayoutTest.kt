package com.feelime.ime.engine

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test

class EngineKeyboardLayoutTest {

    private fun row(vararg keys: String): JSONObject =
        JSONObject().put("keys", JSONArray(keys))

    private fun valid(): JSONObject = JSONObject()
        .put("formatVersion", 1)
        .put(
            "rows",
            JSONArray()
                .put(row("q", "w", "e", "r", "t", "y", "u", "i", "o", "p"))
                .put(row("a", "s", "d", "f", "g", "h", "j", "k", "l"))
                .put(row("z", "x", "c", "v", "b", "n", "m")),
        )

    private fun rejected(
        layout: JSONObject,
        why: String,
        mode: String = "pinyin",
    ) {
        try {
            EngineKeyboardLayout.validate(layout, mode)
            fail("expected rejection: $why")
        } catch (_: AddonException) {
        }
    }

    @Test
    fun acceptsAThreeRowQwertyLayout() {
        val out = EngineKeyboardLayout.validate(valid())
        assertEquals(3, out.rows.length())
        assertEquals(0, out.alts.length())
    }

    @Test
    fun requiresEveryLetterExactlyOnce() {
        val missing = valid()
        missing.getJSONArray("rows").getJSONObject(2).getJSONArray("keys").remove(0)
        rejected(missing, "z is missing")

        val duplicate = valid()
        duplicate.getJSONArray("rows").getJSONObject(2).getJSONArray("keys")
            .put(0, "a")
        rejected(duplicate, "a is duplicated")
    }

    @Test
    fun groupsAreOneOrTwoLowercaseLetters() {
        val layout = valid()
        layout.getJSONArray("rows").getJSONObject(2).getJSONArray("keys")
            .put(0, "zxc")
        rejected(layout, "group of three")

        val upper = valid()
        upper.getJSONArray("rows").getJSONObject(0).getJSONArray("keys")
            .put(0, "Q")
        rejected(upper, "uppercase letter")
    }

    @Test
    fun rowFlagsMustBeBooleans() {
        val layout = valid()
        layout.getJSONArray("rows").getJSONObject(1).put("indent", "yes")
        rejected(layout, "string flag")
    }

    @Test
    fun unknownFieldsAreRejected() {
        val layout = valid()
        layout.put("tap", JSONObject())
        rejected(layout, "unknown layout field")

        val row = valid()
        row.getJSONArray("rows").getJSONObject(0).put("width", 3)
        rejected(row, "unknown row field")
    }

    @Test
    fun altsMustPointAtGroupRepresentatives() {
        val group = JSONObject()
            .put("formatVersion", 1)
            .put(
                "rows",
                JSONArray()
                    .put(row("qw", "er", "ty", "ui", "op"))
                    .put(row("as", "df", "gh", "jk", "l"))
                    .put(row("zx", "cv", "bn", "m")),
            )
            .put("alts", JSONObject().put("q", "0").put("w", "1"))
        rejected(group, "alt on the second letter of a group")

        group.put("alts", JSONObject().put("q", "0"))
        val out = EngineKeyboardLayout.normalize(group)
        assertEquals("0", out.getJSONObject("alts").getString("q"))
    }

    @Test
    fun malformedAltTableCannotSilentlyClearTheLayout() {
        for (malformed in listOf(JSONArray(), "q", JSONObject.NULL)) {
            rejected(valid().put("alts", malformed), "alts must be an object")
        }
        val layout = valid().put("alts", JSONObject())
        assertEquals(0, EngineKeyboardLayout.validate(layout).alts.length())
    }

    @Test
    fun groupOptionsSurviveNormalizationWithoutChangingEncoding() {
        val options = JSONObject("""{"q":{"label":"自定义","altText":"角标","style":{"fontSize":20,"color":{"dark":"#ABC"}},"down":{"type":"text","text":"Q"},"horizontalGesture":"none","inheritGestures":false}}""")
        val source = valid().put("keyOptions", options)
        val out = EngineKeyboardLayout.normalize(source)
        assertEquals("q", out.getJSONArray("rows").getJSONObject(0).getJSONArray("keys").getString(0))
        val q = out.getJSONObject("keyOptions").getJSONObject("q")
        assertEquals("自定义", q.getString("label"))
        assertEquals("#abc", q.getJSONObject("style").getJSONObject("color").getString("dark"))
        assertEquals(false, q.getBoolean("inheritGestures"))
        options.getJSONObject("q").put("label", 123)
        rejected(source, "label must remain a string")
        options.getJSONObject("q").put("label", "Q").put("tap", JSONObject().put("type", "none"))
        rejected(source, "group tap cannot change its engine encoding")
    }

    @Test
    fun invalidGroupOptionsReportAllInvalidAndAllowedKeys() {
        try {
            KeyAppearance.options(JSONObject("""{"w":{},"r":{},"backspace":{}}"""), setOf('q', 'e'), "keyOptions")
            fail("non-representative keys must be rejected")
        } catch (error: AddonException) {
            assertEquals(
                "keyOptions has non-representative keys: backspace, r, w. " +
                    "Allowed group representatives: e, q. " +
                    "Use each group's first letter only; put action-key options on the key object in rows.",
                error.message,
            )
        }
    }

    @Test
    fun rowKeyLimitMatchesTheInstaller() {
        val letters = "abcdefghijklmnopqrstuvwxyz".map { it.toString() }
        val layout = JSONObject()
            .put("formatVersion", 1)
            .put(
                "rows",
                JSONArray()
                    .put(JSONArray(letters.take(13)))
                    .put(JSONArray(letters.drop(13))),
            )
        // 13 keys in a row would pass the old 13-limit but the package
        // installer rejects anything above 12 - fail during editing instead.
        rejected(layout, "13 keys in one row")
    }

    @Test
    fun formatVersionAndRowCountAreEnforced() {
        val version = valid()
        version.put("formatVersion", 2)
        rejected(version, "wrong version")

        val empty = JSONObject().put("formatVersion", 1).put("rows", JSONArray())
        rejected(empty, "no rows")
    }

    @Test
    fun t9AcceptsTheEightDigitGroupsInAnyOrder() {
        val layout = JSONObject()
            .put("formatVersion", 1)
            .put(
                "rows",
                JSONArray()
                    .put(row("wxyz", "tuv", "pqrs"))
                    .put(row("mno", "jkl", "ghi"))
                    .put(row("def", "abc")),
            )
        val out = EngineKeyboardLayout.normalize(layout, EngineKeyboardLayout.MODE_T9)
        assertEquals(3, out.getJSONArray("rows").length())
    }

    @Test
    fun t9RejectsSplittingOrRegroupingDigits() {
        val split = JSONObject()
            .put("formatVersion", 1)
            .put(
                "rows",
                JSONArray()
                    .put(row("ab", "cdef", "ghi"))
                    .put(row("jkl", "mno", "pqrs"))
                    .put(row("tuv", "wxyz")),
            )
        rejected(split, "digit group split into two keys", EngineKeyboardLayout.MODE_T9)

        val singleLetters = JSONObject()
            .put("formatVersion", 1)
            .put("rows", JSONArray().put(row(*"abcdefghijklmnopqrstuvwxyz".map { it.toString() }.toTypedArray())))
        rejected(
            singleLetters, "26 single-letter keys are not a T9 layout",
            EngineKeyboardLayout.MODE_T9,
        )
    }

    @Test
    fun t9GroupsMustStayWithinOneDigit() {
        val layout = JSONObject()
            .put("formatVersion", 1)
            .put(
                "rows",
                JSONArray()
                    .put(row("abc", "def", "ghi"))
                    .put(row("jklm", "nopq", "rs"))
                    .put(row("tuv", "wxyz")),
            )
        rejected(layout, "regrouped letters across digits", EngineKeyboardLayout.MODE_T9)
    }

    @Test
    fun normalizationIsDeterministic() {
        val layout = JSONObject()
            .put("formatVersion", 1)
            .put(
                "rows",
                JSONArray()
                    .put(row("qw", "er", "ty", "ui", "op"))
                    .put(row("as", "df", "gh", "jk", "l"))
                    .put(row("zx", "cv", "bn", "m")),
            )
            .put("alts", JSONObject().put("m", "?").put("q", "0"))
        val first = EngineKeyboardLayout.normalize(layout).toString()
        val second = EngineKeyboardLayout.normalize(layout).toString()
        assertEquals(first, second)
    }

    @Test
    fun acceptsMixedDirectKeysAndFourRows() {
        val layout = valid()
        layout.getJSONArray("rows").put(
            JSONObject().put(
                "keys",
                JSONArray()
                    .put(JSONObject().put("id", "b_sym").put("label", "123")
                        .put("tap", JSONObject().put("type", "system").put("name", "symbols")))
                    .put(JSONObject().put("id", "b_emoji").put("label", "😄")
                        .put("tap", JSONObject().put("type", "text").put("text", "😄"))),
            ),
        )
        val out = EngineKeyboardLayout.validate(layout)
        assertEquals(4, out.rows.length())
        val groups = EngineKeyboardLayout.groups(
            JSONObject().put("formatVersion", 1).put("rows", out.rows))
        assertEquals(26, groups.sumOf { it.length })
    }

    @Test
    fun engineDirectKeysRejectShift() {
        val layout = valid()
        layout.getJSONArray("rows").put(
            JSONObject().put(
                "keys",
                JSONArray().put(
                    JSONObject().put("id", "b_shift").put("label", "⇧")
                        .put("tap", JSONObject().put("type", "edit").put("name", "shift")),
                ),
            ),
        )
        rejected(layout, "engine keyboards do not support shift")
    }

    @Test
    fun t9RejectsDirectKeys() {
        val rows = JSONArray()
        EngineKeyboardLayout.T9_GROUPS.chunked(3).forEach { group ->
            rows.put(row(*group.toTypedArray()))
        }
        rows.put(JSONObject().put("keys", JSONArray().put(
            JSONObject().put("id", "x").put("label", "X")
                .put("tap", JSONObject().put("type", "text").put("text", "x")),
        )))
        rejected(
            JSONObject().put("formatVersion", 1).put("rows", rows),
            "t9 accepts letter groups only",
            mode = EngineKeyboardLayout.MODE_T9,
        )
    }
}
