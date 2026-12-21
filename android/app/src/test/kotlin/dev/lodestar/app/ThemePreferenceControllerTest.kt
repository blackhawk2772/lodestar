package dev.lodestar.app

import dev.lodestar.app.ui.theme.KeyValueStore
import dev.lodestar.app.ui.theme.ThemeMode
import dev.lodestar.app.ui.theme.ThemePreferenceController
import kotlin.test.Test
import kotlin.test.assertEquals

class ThemePreferenceControllerTest {
    private class InMemoryKeyValueStore(
        initial: Map<String, String> = emptyMap(),
    ) : KeyValueStore {
        private val data = initial.toMutableMap()

        override fun getString(key: String): String? = data[key]

        override fun putString(key: String, value: String) {
            data[key] = value
        }
    }

    @Test
    fun defaultsToSystemWhenStoreIsEmpty() {
        val controller = ThemePreferenceController(InMemoryKeyValueStore())
        assertEquals(ThemeMode.SYSTEM, controller.themeMode.value)
    }

    @Test
    fun cyclesAndPersistsAcrossColdStarts() {
        val store = InMemoryKeyValueStore()
        val firstLaunch = ThemePreferenceController(store)

        assertEquals(ThemeMode.LIGHT, firstLaunch.cycle())
        assertEquals(ThemeMode.LIGHT, ThemePreferenceController(store).themeMode.value)

        assertEquals(ThemeMode.DARK, firstLaunch.cycle())
        assertEquals(ThemeMode.DARK, ThemePreferenceController(store).themeMode.value)

        assertEquals(ThemeMode.SYSTEM, firstLaunch.cycle())
        assertEquals(ThemeMode.SYSTEM, ThemePreferenceController(store).themeMode.value)
    }

    @Test
    fun fallsBackToSystemOnUnknownStoredValue() {
        val store = object : KeyValueStore {
            override fun getString(key: String): String = "SEPIA"
            override fun putString(key: String, value: String) {}
        }
        val controller = ThemePreferenceController(store)
        assertEquals(ThemeMode.SYSTEM, controller.themeMode.value)
    }
}
