package dev.lodestar.shared

import kotlinx.coroutines.test.runTest
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class LodestarClientTest {
    @Test
    fun createExcursionParsesBackendGoldenResponseAndFormatsJoinCode() = runTest {
        var capturedRequest: HttpRequest? = null

        val client = LodestarClient { request ->
            capturedRequest = request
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

        val outcome = client.createExcursion("  Alex  ")

        val success = assertIs<LodestarOutcome.Success<ActiveExcursion>>(outcome)
        assertEquals(HttpMethod.POST, capturedRequest?.method)
        assertEquals("/v1/excursions", capturedRequest?.path)
        assertEquals("""{"display_name":"Alex"}""", capturedRequest?.jsonBody)

        val excursion = success.value
        assertEquals("11111111-2222-4333-8444-555555555555", excursion.excursionId)
        assertEquals("K7M9PX", excursion.joinCode)
        assertEquals("K7M-9PX", excursion.formattedJoinCode)
        assertEquals("aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee", excursion.participantId)
        assertEquals(64, excursion.sessionToken.length)
        assertEquals("2026-12-20T20:00:00Z", excursion.expiresAt)
        assertFalse(excursion.toString().contains(excursion.sessionToken))
        assertTrue(excursion.toString().contains("[REDACTED]"))
    }

    @Test
    fun protocolModelsRoundTripThroughJson() {
        val req = CreateExcursionRequest(displayName = "Alex")
        val encodedReq = LodestarJson.encodeToString(CreateExcursionRequest.serializer(), req)
        assertEquals(req, LodestarJson.decodeFromString(CreateExcursionRequest.serializer(), encodedReq))

        val resp = CreateExcursionResponse(
            excursionId = "11111111-2222-4333-8444-555555555555",
            joinCode = "K7M9PX",
            participantId = "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee",
            sessionToken = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef",
            expiresAt = "2026-12-20T20:00:00Z",
        )
        val encodedResp = LodestarJson.encodeToString(CreateExcursionResponse.serializer(), resp)
        assertEquals(resp, LodestarJson.decodeFromString(CreateExcursionResponse.serializer(), encodedResp))
    }

    @Test
    fun displayNameAccepts32CodePointsIncludingEmojisAndRejects33() = runTest {
        var calls = 0
        val client = LodestarClient {
            calls += 1
            HttpResult(
                statusCode = 201,
                body = """{"excursion_id":"id","join_code":"K7M9PX","participant_id":"pid","session_token":"tok","expires_at":"2026-12-20T20:00:00Z"}""",
            )
        }

        // 32 ASCII chars and 32 surrogate-pair emojis (64 UTF-16 code units, 32 Unicode code points)
        assertIs<LodestarOutcome.Success<ActiveExcursion>>(client.createExcursion("a".repeat(32)))
        assertIs<LodestarOutcome.Success<ActiveExcursion>>(client.createExcursion("🚴".repeat(32)))
        assertEquals(2, calls)

        // Blank, 33 ASCII, and 33 emojis rejected locally without hitting transport
        assertIs<LodestarError.InvalidDisplayName>(
            assertIs<LodestarOutcome.Failure>(client.createExcursion("")).error,
        )
        assertIs<LodestarError.InvalidDisplayName>(
            assertIs<LodestarOutcome.Failure>(client.createExcursion("   ")).error,
        )
        assertIs<LodestarError.InvalidDisplayName>(
            assertIs<LodestarOutcome.Failure>(client.createExcursion("a".repeat(33))).error,
        )
        assertIs<LodestarError.InvalidDisplayName>(
            assertIs<LodestarOutcome.Failure>(client.createExcursion("🚴".repeat(33))).error,
        )
        assertEquals(2, calls)
    }

    @Test
    fun mapsHttpStatusCodesNonJsonErrorsMalformedBodiesAndNetworkFailures() = runTest {
        val badRequest = LodestarClient {
            HttpResult(400, """{"error":"display_name must be between 1 and 32 characters"}""")
        }.createExcursion("Alex")
        val err400 = assertIs<LodestarError.InvalidDisplayName>(assertIs<LodestarOutcome.Failure>(badRequest).error)
        assertEquals("display_name must be between 1 and 32 characters", err400.message)

        val notFound = LodestarClient {
            HttpResult(404, """{"error":"excursion not found"}""")
        }.createExcursion("Alex")
        assertIs<LodestarError.NotFound>(assertIs<LodestarOutcome.Failure>(notFound).error)

        val rateLimited = LodestarClient {
            HttpResult(429, """{"error":"too many requests"}""")
        }.createExcursion("Alex")
        assertIs<LodestarError.RateLimited>(assertIs<LodestarOutcome.Failure>(rateLimited).error)

        val html502 = LodestarClient {
            HttpResult(502, "<html>Bad Gateway</html>")
        }.createExcursion("Alex")
        val err502 = assertIs<LodestarError.ServerError>(assertIs<LodestarOutcome.Failure>(html502).error)
        assertEquals(502, err502.statusCode)
        assertEquals("Unexpected server error (502)", err502.message)

        val malformed201 = LodestarClient {
            HttpResult(201, "{not-valid-json")
        }.createExcursion("Alex")
        assertIs<LodestarError.ServerError>(assertIs<LodestarOutcome.Failure>(malformed201).error)

        val networkFailure = LodestarClient {
            throw IOException("connection refused")
        }.createExcursion("Alex")
        val netErr = assertIs<LodestarError.NetworkError>(assertIs<LodestarOutcome.Failure>(networkFailure).error)
        assertEquals("connection refused", netErr.message)
    }

    @Test
    fun joinCodeFormatterHandlesNormalizationAndEdgeCases() {
        assertEquals("K7M-9PX", JoinCodeFormatter.formatForDisplay("k7m9px"))
        assertEquals("K7M-9PX", JoinCodeFormatter.formatForDisplay("  k7m-9px  "))
        assertEquals("K7M-9PX", JoinCodeFormatter.formatForDisplay("k7m 9px"))
        assertEquals("ABC", JoinCodeFormatter.formatForDisplay("abc"))
        assertEquals("K7M9PX", JoinCodeFormatter.normalize(" k7m-9px "))
    }
}
