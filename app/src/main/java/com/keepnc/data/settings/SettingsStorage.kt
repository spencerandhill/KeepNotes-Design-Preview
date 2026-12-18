package com.keepnc.data.settings

import android.content.Context
import android.content.SharedPreferences
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Manages user preferences and settings for the app.
 *
 * Exposes reactive [StateFlow]s for the UI layer and synchronous getters
 * for immediate conditional checks during exit / delete actions.
 */
@Singleton
open class SettingsStorage {
    private val context: Context?
    private val injectedPrefs: SharedPreferences?
    private var inMemoryNotesPath: String? = null
    private val hasBackingPrefs: Boolean
        get() = injectedPrefs != null || context != null

    @Inject
    constructor(@ApplicationContext context: Context) {
        this.context = context
        this.injectedPrefs = null
    }

    /** Constructor for unit testing without Android Context */
    constructor(sharedPreferences: SharedPreferences? = null) {
        this.context = null
        this.injectedPrefs = sharedPreferences
    }

    private val prefs: SharedPreferences by lazy {
        injectedPrefs ?: run {
            val ctx = checkNotNull(context) { "Context is required for SharedPreferences access" }
            ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        }
    }

    private val _confirmSaveOnExit: MutableStateFlow<Boolean> by lazy {
        MutableStateFlow(prefs.getBoolean(KEY_CONFIRM_SAVE_ON_EXIT, DEFAULT_CONFIRM_SAVE_ON_EXIT))
    }
    open val confirmSaveOnExit: StateFlow<Boolean> by lazy { _confirmSaveOnExit.asStateFlow() }

    private val _confirmDeleteNote: MutableStateFlow<Boolean> by lazy {
        MutableStateFlow(prefs.getBoolean(KEY_CONFIRM_DELETE_NOTE, DEFAULT_CONFIRM_DELETE_NOTE))
    }
    open val confirmDeleteNote: StateFlow<Boolean> by lazy { _confirmDeleteNote.asStateFlow() }

    private val _editorFontSize: MutableStateFlow<FontSizePreset> by lazy {
        val key = prefs.getString(KEY_EDITOR_FONT_SIZE, FontSizePreset.DEFAULT.key)
        MutableStateFlow(FontSizePreset.fromKey(key))
    }
    open val editorFontSize: StateFlow<FontSizePreset> by lazy { _editorFontSize.asStateFlow() }

    private val _cardFontSize: MutableStateFlow<FontSizePreset> by lazy {
        val key = prefs.getString(KEY_CARD_FONT_SIZE, FontSizePreset.DEFAULT.key)
        MutableStateFlow(FontSizePreset.fromKey(key))
    }
    open val cardFontSize: StateFlow<FontSizePreset> by lazy { _cardFontSize.asStateFlow() }

    private val _appLockEnabled: MutableStateFlow<Boolean> by lazy {
        MutableStateFlow(prefs.getBoolean(KEY_APP_LOCK_ENABLED, DEFAULT_APP_LOCK_ENABLED))
    }
    open val appLockEnabled: StateFlow<Boolean> by lazy { _appLockEnabled.asStateFlow() }

    private val _cardStyle: MutableStateFlow<CardStyle> by lazy {
        MutableStateFlow(CardStyle.fromKey(prefs.getString(KEY_CARD_STYLE, null)))
    }
    open val cardStyle: StateFlow<CardStyle> by lazy { _cardStyle.asStateFlow() }

    private val _syncCardColors: MutableStateFlow<Boolean> by lazy {
        MutableStateFlow(prefs.getBoolean(KEY_SYNC_CARD_COLORS, false))
    }
    open val syncCardColors: StateFlow<Boolean> by lazy { _syncCardColors.asStateFlow() }

    open fun setSyncCardColors(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_SYNC_CARD_COLORS, enabled).apply()
        _syncCardColors.value = enabled
    }

    private val _cardAccents: MutableStateFlow<Map<Long, CardAccent>> by lazy {
        MutableStateFlow(prefs.all.mapNotNull { (key, value) ->
            if (!key.startsWith(KEY_CARD_ACCENT_PREFIX)) return@mapNotNull null
            val id = key.removePrefix(KEY_CARD_ACCENT_PREFIX).toLongOrNull() ?: return@mapNotNull null
            val accent = CardAccent.fromKey(value as? String)
            if (accent == CardAccent.DEFAULT) null else id to accent
        }.toMap())
    }
    open val cardAccents: StateFlow<Map<Long, CardAccent>> by lazy { _cardAccents.asStateFlow() }

    private val _appTheme: MutableStateFlow<AppTheme> by lazy {
        val key = prefs.getString(KEY_APP_THEME, AppTheme.DEFAULT.key)
        MutableStateFlow(AppTheme.fromKey(key))
    }
    open val appTheme: StateFlow<AppTheme> by lazy { _appTheme.asStateFlow() }

    private val _moveCheckedToBottom: MutableStateFlow<Boolean> by lazy {
        MutableStateFlow(prefs.getBoolean(KEY_MOVE_CHECKED_TO_BOTTOM, DEFAULT_MOVE_CHECKED_TO_BOTTOM))
    }
    open val moveCheckedToBottom: StateFlow<Boolean> by lazy { _moveCheckedToBottom.asStateFlow() }

    private val _strikethroughCheckedInMarkdown: MutableStateFlow<Boolean> by lazy {
        MutableStateFlow(
            prefs.getBoolean(
                KEY_STRIKETHROUGH_CHECKED_IN_MARKDOWN,
                DEFAULT_STRIKETHROUGH_CHECKED_IN_MARKDOWN
            )
        )
    }
    open val strikethroughCheckedInMarkdown: StateFlow<Boolean> by lazy {
        _strikethroughCheckedInMarkdown.asStateFlow()
    }

    private val _showShareInNextcloud: MutableStateFlow<Boolean> by lazy {
        MutableStateFlow(
            prefs.getBoolean(KEY_SHOW_SHARE_IN_NEXTCLOUD, DEFAULT_SHOW_SHARE_IN_NEXTCLOUD)
        )
    }
    open val showShareInNextcloud: StateFlow<Boolean> by lazy {
        _showShareInNextcloud.asStateFlow()
    }

    open fun isConfirmSaveOnExit(): Boolean =
        prefs.getBoolean(KEY_CONFIRM_SAVE_ON_EXIT, DEFAULT_CONFIRM_SAVE_ON_EXIT)

    open fun setConfirmSaveOnExit(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_CONFIRM_SAVE_ON_EXIT, enabled).apply()
        _confirmSaveOnExit.value = enabled
    }

    open fun isConfirmDeleteNote(): Boolean =
        prefs.getBoolean(KEY_CONFIRM_DELETE_NOTE, DEFAULT_CONFIRM_DELETE_NOTE)

    open fun setConfirmDeleteNote(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_CONFIRM_DELETE_NOTE, enabled).apply()
        _confirmDeleteNote.value = enabled
    }

    open fun getEditorFontSize(): FontSizePreset =
        FontSizePreset.fromKey(prefs.getString(KEY_EDITOR_FONT_SIZE, FontSizePreset.DEFAULT.key))

    open fun setEditorFontSize(preset: FontSizePreset) {
        prefs.edit().putString(KEY_EDITOR_FONT_SIZE, preset.key).apply()
        _editorFontSize.value = preset
    }

    open fun getCardFontSize(): FontSizePreset =
        FontSizePreset.fromKey(prefs.getString(KEY_CARD_FONT_SIZE, FontSizePreset.DEFAULT.key))

    open fun setCardFontSize(preset: FontSizePreset) {
        prefs.edit().putString(KEY_CARD_FONT_SIZE, preset.key).apply()
        _cardFontSize.value = preset
    }

    open fun isAppLockEnabled(): Boolean =
        prefs.getBoolean(KEY_APP_LOCK_ENABLED, DEFAULT_APP_LOCK_ENABLED)

    open fun setAppLockEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_APP_LOCK_ENABLED, enabled).apply()
        _appLockEnabled.value = enabled
    }

    open fun getCardStyle(): CardStyle = cardStyle.value

    open fun setCardStyle(style: CardStyle) {
        prefs.edit().putString(KEY_CARD_STYLE, style.key).apply()
        _cardStyle.value = style
    }

    /** Local Room IDs survive ordinary server updates; colors are deliberately device-local. */
    open fun setCardAccent(noteIds: Set<Long>, accent: CardAccent) {
        val updated = _cardAccents.value.toMutableMap()
        val editor = prefs.edit()
        noteIds.filter { it > 0 }.forEach { id ->
            val key = KEY_CARD_ACCENT_PREFIX + id
            if (accent == CardAccent.DEFAULT) {
                updated.remove(id)
                editor.remove(key)
            } else {
                updated[id] = accent
                editor.putString(key, accent.key)
            }
        }
        editor.apply()
        _cardAccents.value = updated.toMap()
    }

    /** Clear device-local note decoration when the local account is removed. */
    open fun clearCardAccents() {
        if (!hasBackingPrefs) return
        val editor = prefs.edit()
        prefs.all.keys.filter { it.startsWith(KEY_CARD_ACCENT_PREFIX) }.forEach { editor.remove(it) }
        editor.apply()
        _cardAccents.value = emptyMap()
    }

    open fun getAppTheme(): AppTheme =
        AppTheme.fromKey(prefs.getString(KEY_APP_THEME, AppTheme.DEFAULT.key))

    open fun setAppTheme(theme: AppTheme) {
        prefs.edit().putString(KEY_APP_THEME, theme.key).apply()
        _appTheme.value = theme
    }

    open fun isMoveCheckedToBottom(): Boolean =
        prefs.getBoolean(KEY_MOVE_CHECKED_TO_BOTTOM, DEFAULT_MOVE_CHECKED_TO_BOTTOM)

    open fun setMoveCheckedToBottom(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_MOVE_CHECKED_TO_BOTTOM, enabled).apply()
        _moveCheckedToBottom.value = enabled
    }

    open fun isStrikethroughCheckedInMarkdown(): Boolean =
        prefs.getBoolean(
            KEY_STRIKETHROUGH_CHECKED_IN_MARKDOWN,
            DEFAULT_STRIKETHROUGH_CHECKED_IN_MARKDOWN
        )

    open fun setStrikethroughCheckedInMarkdown(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_STRIKETHROUGH_CHECKED_IN_MARKDOWN, enabled).apply()
        _strikethroughCheckedInMarkdown.value = enabled
    }

    open fun isShowShareInNextcloud(): Boolean =
        prefs.getBoolean(KEY_SHOW_SHARE_IN_NEXTCLOUD, DEFAULT_SHOW_SHARE_IN_NEXTCLOUD)

    open fun setShowShareInNextcloud(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_SHOW_SHARE_IN_NEXTCLOUD, enabled).apply()
        _showShareInNextcloud.value = enabled
    }

    open fun getNotesPath(): String? =
        if (hasBackingPrefs) prefs.getString(KEY_NOTES_PATH, null) else inMemoryNotesPath

    open fun setNotesPath(notesPath: String?) {
        if (hasBackingPrefs) {
            prefs.edit().apply {
                if (notesPath == null) remove(KEY_NOTES_PATH) else putString(KEY_NOTES_PATH, notesPath)
            }.apply()
        } else {
            inMemoryNotesPath = notesPath
        }
    }

    companion object {
        const val PREFS_NAME = "keepnc_user_settings"
        const val KEY_CONFIRM_SAVE_ON_EXIT = "confirm_save_on_exit"
        const val KEY_CONFIRM_DELETE_NOTE = "confirm_delete_note"
        const val KEY_EDITOR_FONT_SIZE = "editor_font_size"
        const val KEY_CARD_FONT_SIZE = "card_font_size"
        const val KEY_APP_LOCK_ENABLED = "app_lock_enabled"
        const val KEY_SYNC_CARD_COLORS = "sync_card_colors_experimental"
        const val KEY_CARD_STYLE = "card_style"
        const val KEY_CARD_ACCENT_PREFIX = "card_accent_"
        const val KEY_APP_THEME = "app_theme"
        const val KEY_MOVE_CHECKED_TO_BOTTOM = "move_checked_to_bottom"
        const val KEY_STRIKETHROUGH_CHECKED_IN_MARKDOWN = "strikethrough_checked_in_markdown"
        const val KEY_SHOW_SHARE_IN_NEXTCLOUD = "show_share_in_nextcloud"
        const val KEY_NOTES_PATH = "server_notes_path"
        const val DEFAULT_CONFIRM_SAVE_ON_EXIT = true
        const val DEFAULT_CONFIRM_DELETE_NOTE = true
        const val DEFAULT_APP_LOCK_ENABLED = false
        const val DEFAULT_MOVE_CHECKED_TO_BOTTOM = true
        const val DEFAULT_STRIKETHROUGH_CHECKED_IN_MARKDOWN = true
        const val DEFAULT_SHOW_SHARE_IN_NEXTCLOUD = false
    }
}
