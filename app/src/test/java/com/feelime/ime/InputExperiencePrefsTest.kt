package com.feelime.ime

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import com.feelime.ime.panel.ClipboardStore
import com.feelime.ime.panel.PanelCodec
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class InputExperiencePrefsTest {
    private class Prefs : SharedPreferences {
        val values = mutableMapOf<String, Any>()
        override fun getAll() = values
        override fun contains(key: String) = key in values
        override fun getBoolean(key: String, defValue: Boolean) = values[key] as? Boolean ?: defValue
        override fun getInt(key: String, defValue: Int) = values[key] as? Int ?: defValue
        override fun getString(key: String, defValue: String?) = values[key] as? String ?: defValue
        override fun getLong(key: String, defValue: Long) = values[key] as? Long ?: defValue
        override fun getFloat(key: String, defValue: Float) = values[key] as? Float ?: defValue
        override fun getStringSet(key: String, defValues: MutableSet<String>?) = defValues
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {}
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {}
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            val next = values.toMutableMap()
            override fun putBoolean(key: String, value: Boolean) = apply { next[key] = value }
            override fun putInt(key: String, value: Int) = apply { next[key] = value }
            override fun putLong(key: String, value: Long) = apply { next[key] = value }
            override fun putFloat(key: String, value: Float) = apply { next[key] = value }
            override fun putString(key: String, value: String?) = apply { if (value == null) next.remove(key) else next[key] = value }
            override fun putStringSet(key: String, value: MutableSet<String>?) = this
            override fun remove(key: String) = apply { next.remove(key) }
            override fun clear() = apply { next.clear() }
            override fun commit(): Boolean { values.clear(); values.putAll(next); return true }
            override fun apply() { commit() }
        }
    }
    private class TestContext : ContextWrapper(null) {
        val stores = mutableMapOf<String, Prefs>()
        override fun getSystemService(name: String): Any? = null
        override fun getApplicationContext(): Context = this
        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences = stores.getOrPut(name) { Prefs() }
    }
    @Test fun handwritingPinyinDefaultsOnButExplicitOffSurvives() {
        val context = TestContext()
        assertTrue(InputExperiencePrefs.enabled(context, "inkPinyin"))
        assertTrue(InputExperiencePrefs.set(context, "inkPinyin", "0"))
        assertFalse(InputExperiencePrefs.enabled(context, "inkPinyin"))
        val state = JSONObject(); InputExperiencePrefs.writeState(state, context)
        assertFalse(state.getBoolean("inkPinyin"))
    }
    @Test fun clipboardBackgroundFollowsLivePreferenceAndSensitiveEditor() {
        val context = TestContext()
        val store = ClipboardStore(context)
        assertTrue(store.collectEnabled)
        store.sensitiveEditor = true
        assertFalse(store.collectEnabled)
        store.viewVisible = true
        assertFalse(store.collectEnabled)
        store.viewVisible = false
        assertFalse(store.collectEnabled)
        store.sensitiveEditor = false
        assertTrue(InputExperiencePrefs.set(context, "clipboardBackground", "0"))
        assertFalse(store.collectEnabled)
        store.viewVisible = true
        assertTrue(store.collectEnabled)
        store.viewVisible = false
        assertFalse(store.collectEnabled)
        assertTrue(InputExperiencePrefs.set(context, "clipboardBackground", "1"))
        assertTrue(store.collectEnabled)
    }

    @Test fun batchDeletePreservesOtherItemsAndRejectsStaleSelection() {
        val store = ClipboardStore(TestContext())
        listOf("old", "keep", "new").forEach { store.record(it) }
        val items = store.items()
        store.removeNow(setOf(items.first().id, "missing"))
        assertEquals(items, store.items())
        store.removeNow(setOf(items.first().id, items.last().id))
        assertEquals(listOf(items[1]), store.items())
        assertFalse(store.canUndo())
        assertNull(store.takeSuggestion())
    }

    @Test fun clipboardEditAndUndoPreserveIdentityPositionAndExactText() {
        val context = TestContext(); val store = ClipboardStore(context)
        store.record("oldest"); store.record("middle"); store.record("newest")
        store.takeSuggestion()
        val middle = store.items()[1]
        val text = "  汉😀\n\t".repeat(5000)
        assertTrue(store.updateNow(middle.id, text))
        assertEquals(middle.copy(text = text), store.items()[1])
        assertNull(store.takeSuggestion())
        assertEquals(text, ClipboardStore(context).items()[1].text)
        store.removeNow(middle.id); assertTrue(store.canUndo())
        assertEquals(2, store.items().size)
        assertTrue(store.undoRemoveNow()); assertFalse(store.canUndo())
        assertEquals(middle.copy(text = text), store.items()[1])
        assertNull(store.takeSuggestion())
        assertFalse(store.undoRemoveNow())
        store.removeNow(middle.id); store.clearNow()
        assertFalse(store.canUndo()); assertFalse(store.undoRemoveNow())
    }
    @Test fun clearDismissesOnlyTheCurrentPrivatePasteAcrossRestarts() {
        val context = TestContext()
        val store = ClipboardStore(context)
        store.record("old")
        assertTrue(store.privatePasteAvailable(100L))
        store.clearNow(privateTimestamp = 100L)
        assertTrue(store.items().isEmpty())
        val reopened = ClipboardStore(context)
        assertFalse(reopened.privatePasteAvailable(null))
        assertFalse(reopened.privatePasteAvailable(100L))
        assertTrue(reopened.privatePasteAvailable(101L))
        assertNull(reopened.takeSuggestion())
    }

    @Test fun clipboardFailedEditIsAtomicAndUndoDoesNotDuplicateRecapturedText() {
        val context = TestContext(); val store = ClipboardStore(context)
        store.record("first"); store.record("second")
        val first = store.items()[1]; val before = store.items()
        assertFalse(store.updateNow(first.id, ""))
        assertFalse(store.updateNow("missing", "x"))
        assertFalse(store.updateNow(first.id, "x".repeat(5 * 1024 * 1024)))
        assertEquals(before, store.items())
        store.removeNow(first.id); store.record(first.text)
        val recaptured = store.items().first()
        assertTrue(store.undoRemoveNow())
        assertEquals(recaptured, store.items().first())
        assertEquals(1, store.items().count { it.text == first.text })
        store.removeNow(recaptured.id); store.removeNow(store.items().first().id)
        assertTrue(store.undoRemoveNow())
        assertEquals(listOf("second"), store.items().map { it.text })
    }
    @Test fun restoringOrEditingAnUnconsumedCopyDoesNotOfferItAgain() {
        val store = ClipboardStore(TestContext())
        store.record("copy"); val item = store.items().first()
        store.removeNow(item.id); assertTrue(store.undoRemoveNow())
        assertNull(store.takeSuggestion())
        store.record("copy"); val next = store.items().first()
        assertTrue(store.updateNow(next.id, "edited"))
        assertNull(store.takeSuggestion())
    }
    @Test fun undoRespectsReducedBudgetWithoutLosingTheDeletedItem() {
        val context = TestContext(); val store = ClipboardStore(context)
        store.record("x".repeat(1100 * 1024)); val large = store.items().first()
        store.record("small"); store.removeNow(large.id)
        InputExperiencePrefs.set(context, "clipboardBudgetMiB", "1")
        val before = store.items()
        assertFalse(store.undoRemoveNow()); assertTrue(store.canUndo())
        assertEquals(before, store.items())
        InputExperiencePrefs.set(context, "clipboardBudgetMiB", "4")
        assertTrue(store.undoRemoveNow()); assertEquals(large, store.items()[1])
    }
    @Test fun numberFirstDisablesSplitInTheSameSaveAndInvalidValuesDoNotMutate() {
        val context = TestContext()
        val prefs = context.getSharedPreferences(KEYBOARD_PREFS_FILE, Context.MODE_PRIVATE)
        prefs.edit().putBoolean(PREF_BOTTOM_SYM_SPLIT, true).commit()
        assertTrue(InputExperiencePrefs.set(context, "numberFirst", "1"))
        assertTrue(InputExperiencePrefs.enabled(context, "numberFirst"))
        assertFalse(readBottomSymSplit(context))
        val before = prefs.all.toMap()
        assertFalse(InputExperiencePrefs.set(context, "numberFirst", "true"))
        assertFalse(InputExperiencePrefs.set(context, "hapticDuration", "0"))
        assertFalse(InputExperiencePrefs.set(context, "hapticAmplitude", "101"))
        assertFalse(InputExperiencePrefs.set(context, "clipboardMaxItems", "2001"))
        assertEquals(before, prefs.all)
    }
    @Test fun independentHapticValuesAndNewDefaultsSurviveStateRoundTrip() {
        val context = TestContext()
        assertTrue(InputExperiencePrefs.set(context, "hapticAmplitude", "1"))
        assertTrue(InputExperiencePrefs.set(context, "hapticDuration", "3"))
        val state = JSONObject(); InputExperiencePrefs.writeState(state, context)
        assertEquals(1, state.getInt("hapticAmplitude"))
        assertEquals(3, state.getInt("hapticDuration"))
        assertEquals(200, state.getInt("clipboardMaxItems"))
        assertEquals(4, state.getInt("clipboardBudgetMiB"))
        assertEquals(100000, state.getInt("clipboardPasteLimit"))
    }
    @Test fun clipboardKeepsMoreThanFiftyAndFullLongTextAndConsumesEachCaptureOnce() {
        val context = TestContext()
        val store = ClipboardStore(context)
        repeat(75) { store.record("entry-$it") }
        assertEquals(75, store.items().size)
        val text = "汉😀".repeat(5000)
        store.record(text)
        assertEquals(text, store.items().first().text)
        assertEquals(text, store.takeSuggestion()?.text)
        assertNull(store.takeSuggestion())
        assertNull(ClipboardStore(context).takeSuggestion())
        store.record(text)
        assertNotNull(store.takeSuggestion())
        assertEquals(76, store.items().size)
        assertTrue(InputExperiencePrefs.set(context, "clipboardMaxItems", "50"))
        store.enforceLimits()
        assertEquals(50, store.items().size)
        store.record("new item")
        assertEquals(50, store.items().size)
    }
    @Test fun deletingLatestDoesNotTurnOlderHistoryIntoANewCopySuggestion() {
        val context = TestContext()
        val store = ClipboardStore(context)
        store.record("older")
        assertNotNull(store.takeSuggestion())
        store.record("newer")
        val latest = store.takeSuggestion()!!
        assertEquals("newer", store.itemById(latest.id)?.text)
        // Panel mutations replace the stored list; suggestion state must not infer
        // new copies from the next visible history item.
        context.getSharedPreferences("feelime_clipboard", Context.MODE_PRIVATE).edit()
            .putString("items", PanelCodec.serialize(store.items().filter { it.id != latest.id })).commit()
        assertEquals("older", store.items().first().text)
        assertNull(store.itemById(latest.id))
        assertNull(store.takeSuggestion())
        store.record("pending")
        context.getSharedPreferences("feelime_clipboard", Context.MODE_PRIVATE).edit()
            .putString("items", PanelCodec.serialize(store.items().drop(1))).commit()
        assertNull(store.takeSuggestion())
    }
    @Test fun clipboardLookupPreservesWindowsAndStandaloneCarriageReturns() {
        val store = ClipboardStore(TestContext())
        val text = "第一行\r\n第二行\r另一个片段"
        store.record(text)
        val id = store.takeSuggestion()!!.id
        store.record("newer")
        assertEquals(text, store.itemById(id)?.text)
    }
    @Test fun loweringClipboardBudgetDropsOldEntriesWithoutTruncatingUnicode() {
        val context = TestContext()
        val store = ClipboardStore(context)
        val text = "汉".repeat(200_000)
        repeat(3) { store.record("$it$text") }
        assertEquals(3, store.items().size)
        assertTrue(InputExperiencePrefs.set(context, "clipboardBudgetMiB", "1"))
        store.enforceLimits()
        assertEquals(listOf("2$text"), store.items().map { it.text })
    }

    @Test fun rejectedClipboardCaptureDoesNotReplaceHistoryOrCreateANewSuggestion() {
        val context = TestContext()
        val store = ClipboardStore(context)
        assertTrue(store.record("existing"))
        assertNotNull(store.takeSuggestion())
        val tooLarge = "汉".repeat(1_500_000)
        assertFalse(store.record(tooLarge))
        assertEquals(listOf("existing"), store.items().map { it.text })
        assertNull(store.takeSuggestion())
        assertTrue(InputExperiencePrefs.set(context, "clipboardBudgetMiB", "8"))
        assertTrue(store.record(tooLarge))
        assertEquals(tooLarge, store.takeSuggestion()?.text)
    }

}
