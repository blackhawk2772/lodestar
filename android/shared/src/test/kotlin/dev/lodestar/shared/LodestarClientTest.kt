package dev.lodestar.shared

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LodestarClientTest {
    @Test
    fun createExcursionParsesBackendGoldenResponseAndFormatsJoinCode() {
        var capturedPath: String? = null
        var capturedBody: String? = null

        val client = LodestarClient { path, body ->
            capturedPath = path
            capturedBody = body
            HttpResult(
                statusCode = 201,
                body = """
                    {
                      "excursion_id": "11111111-2222-4333-8444-555555555555",
                      "join_code": "K7M9PX",
                      "participant_id": "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee",
                      "session_token": "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef",
                      "expires_at": "2026-12-20T20:00:00Z"
                    }
                """.trimIndent(),
            )
        }

        val result = client.createExcursion("  Alex  ")

        assertTrue(result.isSuccess)
        assertEquals("/v1/excursions", capturedPath)
        assertEquals("""{"display_name":"Alex"}""", capturedBody)

        val session = result.getOrThrow()
        assertEquals("11111111-2222-4333-8444-555555555555", session.excursionId)
        assertEquals("K7M9PX", session.joinCode)
        assertEquals("K7M-9PX", session.formattedJoinCode)
        assertEquals("aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee", session.participantId)
        assertEquals(64, session.sessionToken.length)
        assertEquals("2026-12-20T20:00:00Z", session.expiresAt)
    }

    @Test
    fun createExcursionRejectsBlankOrOverlongDisplayNameBeforeNetworkCall() {
        var called = false
        val client = LodestarClient { _, _ ->
            called = true
            HttpResult(201, "{}")
        }

        assertTrue(client.createExcursion("").isFailure)
        assertTrue(client.createExcursion("   ").isFailure)
        assertTrue(client.createExcursion("a".repeat(33)).isFailure)
        assertEquals(false, called)
    }

    @Test
    fun createExcursionSurfacesServerErrorMessage() {
        val client = LodestarClient { _, _ ->
            HttpResult(
                statusCode = 400,
                body = """{"error":"display_name must be between 1 and 32 characters"}""",
            )
        }

        val result = client.createExcursion("Alex")
        assertTrue(result.isFailure)
        assertEquals(
            "display_name must be between 1 and 32 characters",
            result.exceptionOrNull()?.message,
        )
    }
}
