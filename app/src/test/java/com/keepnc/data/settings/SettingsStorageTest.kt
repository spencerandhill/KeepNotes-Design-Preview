package com.keepnc.data.settings

import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class SettingsStorageTest {

    private lateinit var fakePrefs: FakeSharedPreferences
    private lateinit var storage: SettingsStorage

    @Before
    fun setUp() {
        fakePrefs = FakeSharedPreferences()
        storage = SettingsStorage(fakePrefs)
    }

    @Test
    fun `default values are true for confirm save and confirm delete`() {
        assertTrue(storage.isConfirmSaveOnExit())
        assertTrue(storage.isConfirmDeleteNote())
        assertEquals(true, storage.confirmSaveOnExit.value)
        assertEquals(true, storage.confirmDeleteNote.value)
    }

    @Test
    fun `setConfirmSaveOnExit updates preference and stateflow`() {
        storage.setConfirmSaveOnExit(false)

        assertFalse(storage.isConfirmSaveOnExit())
        assertEquals(false, storage.confirmSaveOnExit.value)
        assertFalse(fakePrefs.getBoolean(SettingsStorage.KEY_CONFIRM_SAVE_ON_EXIT, true))

        storage.setConfirmSaveOnExit(true)
        assertTrue(storage.isConfirmSaveOnExit())
        assertEquals(true, storage.confirmSaveOnExit.value)
        assertTrue(fakePrefs.getBoolean(SettingsStorage.KEY_CONFIRM_SAVE_ON_EXIT, false))
    }

    @Test
    fun `setConfirmDeleteNote updates preference and stateflow`() {
        storage.setConfirmDeleteNote(false)

        assertFalse(storage.isConfirmDeleteNote())
        assertEquals(false, storage.confirmDeleteNote.value)
        assertFalse(fakePrefs.getBoolean(SettingsStorage.KEY_CONFIRM_DELETE_NOTE, true))

        storage.setConfirmDeleteNote(true)
        assertTrue(storage.isConfirmDeleteNote())
        assertEquals(true, storage.confirmDeleteNote.value)
        assertTrue(fakePrefs.getBoolean(SettingsStorage.KEY_CONFIRM_DELETE_NOTE, false))
    }

    @Test
    fun `default values for font sizes are MEDIUM`() {
        assertEquals(FontSizePreset.MEDIUM, storage.getEditorFontSize())
        assertEquals(FontSizePreset.MEDIUM, storage.getCardFontSize())
        assertEquals(FontSizePreset.MEDIUM, storage.editorFontSize.value)
        assertEquals(FontSizePreset.MEDIUM, storage.cardFontSize.value)
    }

    @Test
    fun `setEditorFontSize updates preference and stateflow`() {
        storage.setEditorFontSize(FontSizePreset.LARGE)

        assertEquals(FontSizePreset.LARGE, storage.getEditorFontSize())
        assertEquals(FontSizePreset.LARGE, storage.editorFontSize.value)
        assertEquals(FontSizePreset.LARGE.key, fakePrefs.getString(SettingsStorage.KEY_EDITOR_FONT_SIZE, null))

        storage.setEditorFontSize(FontSizePreset.SMALL)
        assertEquals(FontSizePreset.SMALL, storage.getEditorFontSize())
        assertEquals(FontSizePreset.SMALL, storage.editorFontSize.value)
    }

    @Test
    fun `setCardFontSize updates preference and stateflow`() {
        storage.setCardFontSize(FontSizePreset.EXTRA_LARGE)

        assertEquals(FontSizePreset.EXTRA_LARGE, storage.getCardFontSize())
        assertEquals(FontSizePreset.EXTRA_LARGE, storage.cardFontSize.value)
        assertEquals(FontSizePreset.EXTRA_LARGE.key, fakePrefs.getString(SettingsStorage.KEY_CARD_FONT_SIZE, null))

        storage.setCardFontSize(FontSizePreset.SMALL)
        assertEquals(FontSizePreset.SMALL, storage.getCardFontSize())
        assertEquals(FontSizePreset.SMALL, storage.cardFontSize.value)
    }

    @Test
    fun `default value for appLockEnabled is false`() {
        assertFalse(storage.isAppLockEnabled())
        assertEquals(false, storage.appLockEnabled.value)
    }

    @Test
    fun `setAppLockEnabled updates preference and stateflow`() {
        storage.setAppLockEnabled(true)

        assertTrue(storage.isAppLockEnabled())
        assertEquals(true, storage.appLockEnabled.value)
        assertTrue(fakePrefs.getBoolean(SettingsStorage.KEY_APP_LOCK_ENABLED, false))

        storage.setAppLockEnabled(false)
        assertFalse(storage.isAppLockEnabled())
        assertEquals(false, storage.appLockEnabled.value)
        assertFalse(fakePrefs.getBoolean(SettingsStorage.KEY_APP_LOCK_ENABLED, true))
    }

    @Test
    fun `default value for appTheme is SYSTEM`() {
        assertEquals(AppTheme.SYSTEM, storage.getAppTheme())
        assertEquals(AppTheme.SYSTEM, storage.appTheme.value)
    }

    @Test
    fun `setAppTheme updates preference and stateflow`() {
        storage.setAppTheme(AppTheme.DARK)

        assertEquals(AppTheme.DARK, storage.getAppTheme())
        assertEquals(AppTheme.DARK, storage.appTheme.value)
        assertEquals(AppTheme.DARK.key, fakePrefs.getString(SettingsStorage.KEY_APP_THEME, null))

        storage.setAppTheme(AppTheme.LIGHT)
        assertEquals(AppTheme.LIGHT, storage.getAppTheme())
        assertEquals(AppTheme.LIGHT, storage.appTheme.value)
    }

    @Test
    fun `default values for checklist settings are true`() {
        assertTrue(storage.isMoveCheckedToBottom())
        assertTrue(storage.moveCheckedToBottom.value)
        assertTrue(storage.isStrikethroughCheckedInMarkdown())
        assertTrue(storage.strikethroughCheckedInMarkdown.value)
    }

    @Test
    fun `setMoveCheckedToBottom updates preference and stateflow`() {
        storage.setMoveCheckedToBottom(false)

        assertFalse(storage.isMoveCheckedToBottom())
        assertFalse(storage.moveCheckedToBottom.value)
        assertFalse(fakePrefs.getBoolean(SettingsStorage.KEY_MOVE_CHECKED_TO_BOTTOM, true))

        storage.setMoveCheckedToBottom(true)
        assertTrue(storage.isMoveCheckedToBottom())
        assertTrue(storage.moveCheckedToBottom.value)
    }

    @Test
    fun `setStrikethroughCheckedInMarkdown updates preference and stateflow`() {
        storage.setStrikethroughCheckedInMarkdown(false)

        assertFalse(storage.isStrikethroughCheckedInMarkdown())
        assertFalse(storage.strikethroughCheckedInMarkdown.value)
        assertFalse(fakePrefs.getBoolean(SettingsStorage.KEY_STRIKETHROUGH_CHECKED_IN_MARKDOWN, true))

        storage.setStrikethroughCheckedInMarkdown(true)
        assertTrue(storage.isStrikethroughCheckedInMarkdown())
        assertTrue(storage.strikethroughCheckedInMarkdown.value)
    }

    @Test
    fun `notesPath defaults to null and distinguishes empty root from null`() {
        assertNull(storage.getNotesPath())

        storage.setNotesPath("MyNotes")
        assertEquals("MyNotes", storage.getNotesPath())

        storage.setNotesPath("")
        assertEquals("", storage.getNotesPath())

        storage.setNotesPath(null)
        assertNull(storage.getNotesPath())
    }

    @Test
    fun `showShareInNextcloud defaults to false and updates preference and stateflow`() {
        assertFalse(storage.isShowShareInNextcloud())
        assertFalse(storage.showShareInNextcloud.value)

        storage.setShowShareInNextcloud(true)
        assertTrue(storage.isShowShareInNextcloud())
        assertTrue(storage.showShareInNextcloud.value)
        assertTrue(fakePrefs.getBoolean(SettingsStorage.KEY_SHOW_SHARE_IN_NEXTCLOUD, false))

        storage.setShowShareInNextcloud(false)
        assertFalse(storage.isShowShareInNextcloud())
        assertFalse(storage.showShareInNextcloud.value)
        assertFalse(fakePrefs.getBoolean(SettingsStorage.KEY_SHOW_SHARE_IN_NEXTCLOUD, true))
    }

    @Test
    fun `board styles persist across storage recreation`() {
        assertEquals(CardStyle.SOFT, storage.getCardStyle())
        storage.setCardStyle(CardStyle.COMPACT)
        assertEquals(CardStyle.COMPACT, storage.cardStyle.value)
        assertEquals(CardStyle.COMPACT, SettingsStorage(fakePrefs).getCardStyle())
        assertEquals(CardStyle.SOFT, CardStyle.fromKey("future-style"))
    }

    @Test
    fun `note accents persist independently and reset without touching other preferences`() {
        storage.setCardStyle(CardStyle.OUTLINE)
        storage.setCardAccent(setOf(5L, 7L), CardAccent.SAGE)
        storage.setCardAccent(setOf(8L), CardAccent.ROSE)
        assertEquals(CardAccent.SAGE, storage.cardAccents.value[5L])
        val reopened = SettingsStorage(fakePrefs)
        assertEquals(mapOf(5L to CardAccent.SAGE, 7L to CardAccent.SAGE, 8L to CardAccent.ROSE), reopened.cardAccents.value)
        reopened.setCardAccent(setOf(5L), CardAccent.DEFAULT)
        assertNull(SettingsStorage(fakePrefs).cardAccents.value[5L])
        assertEquals(CardAccent.SAGE, reopened.cardAccents.value[7L])
        reopened.clearCardAccents()
        assertTrue(SettingsStorage(fakePrefs).cardAccents.value.isEmpty())
        assertEquals(CardStyle.OUTLINE, SettingsStorage(fakePrefs).getCardStyle())
    }

    @Test
    fun `experimental color sync is opt-in and persists`() {
        assertFalse(storage.syncCardColors.value)
        storage.setSyncCardColors(true)
        assertTrue(SettingsStorage(fakePrefs).syncCardColors.value)
        storage.setSyncCardColors(false)
        assertFalse(SettingsStorage(fakePrefs).syncCardColors.value)
    }

    private class FakeSharedPreferences : SharedPreferences {
        private val values = mutableMapOf<String, Any?>()

        override fun getAll(): Map<String, *> = values
        override fun getString(key: String, defValue: String?): String? = values[key] as? String ?: defValue
        override fun getStringSet(key: String, defValues: Set<String>?): Set<String>? = values[key] as? Set<String> ?: defValues
        override fun getInt(key: String, defValue: Int): Int = values[key] as? Int ?: defValue
        override fun getLong(key: String, defValue: Long): Long = values[key] as? Long ?: defValue
        override fun getFloat(key: String, defValue: Float): Float = values[key] as? Float ?: defValue
        override fun getBoolean(key: String, defValue: Boolean): Boolean = values[key] as? Boolean ?: defValue
        override fun contains(key: String): Boolean = values.containsKey(key)
        override fun edit(): SharedPreferences.Editor = FakeEditor(values)
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {}
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {}

        private class FakeEditor(private val target: MutableMap<String, Any?>) : SharedPreferences.Editor {
            private val pending = mutableMapOf<String, Any?>()
            private var clear = false

            override fun putString(key: String, value: String?): SharedPreferences.Editor = apply { pending[key] = value }
            override fun putStringSet(key: String, values: Set<String>?): SharedPreferences.Editor = apply { pending[key] = values }
            override fun putInt(key: String, value: Int): SharedPreferences.Editor = apply { pending[key] = value }
            override fun putLong(key: String, value: Long): SharedPreferences.Editor = apply { pending[key] = value }
            override fun putFloat(key: String, value: Float): SharedPreferences.Editor = apply { pending[key] = value }
            override fun putBoolean(key: String, value: Boolean): SharedPreferences.Editor = apply { pending[key] = value }
            override fun remove(key: String): SharedPreferences.Editor = apply { pending[key] = this }
            override fun clear(): SharedPreferences.Editor = apply { clear = true }
            override fun commit(): Boolean { apply(); return true }
            override fun apply() {
                if (clear) target.clear()
                pending.forEach { (k, v) ->
                    if (v === this) target.remove(k) else target[k] = v
                }
                pending.clear()
            }
        }
    }
}
