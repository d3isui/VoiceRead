package com.voiceread.app.service

import android.content.Context
import com.voiceread.app.ui.theme.AppTheme
import com.voiceread.app.ui.theme.DarkMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class Appearance(val theme: AppTheme = AppTheme.MORNING_PAPER, val darkMode: DarkMode = DarkMode.SYSTEM)

/** English fork: the chosen theme and light/dark mode, kept between starts of the app. */
class AppearanceSettings private constructor(context: Context) {
    private val prefs = context.getSharedPreferences("voiceread_appearance", Context.MODE_PRIVATE)

    private val _state = MutableStateFlow(
        Appearance(
            theme = AppTheme.entries.firstOrNull { it.name == prefs.getString(KEY_THEME, null) } ?: AppTheme.MORNING_PAPER,
            darkMode = DarkMode.entries.firstOrNull { it.name == prefs.getString(KEY_DARK, null) } ?: DarkMode.SYSTEM
        )
    )
    val state: StateFlow<Appearance> = _state.asStateFlow()

    fun set(appearance: Appearance) {
        prefs.edit()
            .putString(KEY_THEME, appearance.theme.name)
            .putString(KEY_DARK, appearance.darkMode.name)
            .apply()
        _state.value = appearance
    }

    companion object {
        private const val KEY_THEME = "theme"
        private const val KEY_DARK = "dark_mode"

        @Volatile private var instance: AppearanceSettings? = null

        fun of(context: Context): AppearanceSettings = instance ?: synchronized(this) {
            instance ?: AppearanceSettings(context.applicationContext).also { instance = it }
        }
    }
}
