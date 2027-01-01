package dev.lodestar.shared

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class InviteLinkTest {
    @Test
    fun buildsJoinUrlAndShareMessage() {
        assertEquals(
            "https://lodestar-backend.fly.dev/join/K7M9PX",
            InviteLink.buildJoinUrl("https://lodestar-backend.fly.dev/", "k7m-9px"),
        )
        assertEquals(
            "Join my Lodestar Excursion (K7M-9PX): https://lodestar-backend.fly.dev/join/K7M9PX",
            InviteLink.buildShareMessage("https://lodestar-backend.fly.dev", "K7M-9PX"),
        )
    }

    @Test
    fun extractsValidJoinCodeFromUrlsAndRejectsInvalidOnes() {
        assertEquals(
            "K7M-9PX",
            InviteLink.extractJoinCodeFromUrl("https://lodestar-backend.fly.dev/join/K7M9PX"),
        )
        assertEquals(
            "K7M-9PX",
            InviteLink.extractJoinCodeFromUrl("https://lodestar-backend.fly.dev/join/k7m-9px/?ref=share#top"),
        )
        assertNull(InviteLink.extractJoinCodeFromUrl(null))
        assertNull(InviteLink.extractJoinCodeFromUrl("https://lodestar-backend.fly.dev/other/K7M9PX"))
        assertNull(InviteLink.extractJoinCodeFromUrl("https://lodestar-backend.fly.dev/join/invalid"))
        assertNull(InviteLink.extractJoinCodeFromUrl("https://lodestar-backend.fly.dev/join/K7M9PX/extra"))
    }
}
