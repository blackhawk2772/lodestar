package dev.lodestar.app.ui.theme

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

interface KeyValueStore {
    fun getString(key: String): String?
    fun putString(key: String, value: String)
}

class SharedPreferencesKeyValueStore(
    context: Context,
) : KeyValueStore {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun getString(key: String): String? = prefs.getString(key, null)

    override fun putString(key: String, value: String) {
        prefs.edit().putString(key, value).apply()
    }

    companion object {
        const val PREFS_NAME: String = "lodestar_prefs"
    }
}

class ThemePreferenceController(
    private val store: KeyValueStore,
) {
    private val _themeMode = MutableStateFlow(loadThemeMode())
    val themeMode: StateFlow<ThemeMode> = _themeMode.asStateFlow()

    fun cycle(): ThemeMode {
        val next = _themeMode.value.next()
        store.putString(KEY_THEME_MODE, next.name)
        _themeMode.value = next
        return next
    }

    private fun loadThemeMode(): ThemeMode {
        val raw = store.getString(KEY_THEME_MODE) ?: return ThemeMode.SYSTEM
        return ThemeMode.entries.firstOrNull { it.name == raw } ?: ThemeMode.SYSTEM
    }

    companion object {
        private const val KEY_THEME_MODE: String = "theme_mode"
    }
}
