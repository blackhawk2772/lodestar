package dev.lodestar.wear

import android.content.Context

/**
 * Persists only the chosen display name locally in standard Android SharedPreferences.
 * Zero coordinates, join codes, or session_token values are ever persisted to disk.
 */
class WearDisplayNamePreferences(
    context: Context,
) : DisplayNameStore {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun load(): String = prefs.getString(KEY_DISPLAY_NAME, "").orEmpty()

    override fun save(displayName: String) {
        prefs.edit().putString(KEY_DISPLAY_NAME, displayName).apply()
    }

    private companion object {
        const val PREFS_NAME = "lodestar_wear_prefs"
        const val KEY_DISPLAY_NAME = "display_name"
    }
}
