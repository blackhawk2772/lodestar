package dev.lodestar.shared

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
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
    fun joinExcursionNormalizesCodeAndMapsFullOrNotFoundErrors() = runTest {
        var capturedRequest: HttpRequest? = null
        val client = LodestarClient { request ->
            capturedRequest = request
            HttpResult(
                statusCode = 200,
                body = """
                    {
                      "excursion_id": "11111111-2222-4333-8444-555555555555",
                      "participant_id": "bbbbbbbb-cccc-4ddd-8eee-ffffffffffff",
                      "session_token": "fedcba9876543210fedcba9876543210fedcba9876543210fedcba9876543210",
                      "expires_at": "2026-12-20T20:00:00Z"
                    }
                """.trimIndent(),
            )
        }

        val outcome = client.joinExcursion("k7m-9px", "  Sam ")
        val success = assertIs<LodestarOutcome.Success<ActiveExcursion>>(outcome)
        assertEquals("/v1/excursions/join", capturedRequest?.path)
        assertEquals("""{"join_code":"K7M9PX","display_name":"Sam"}""", capturedRequest?.jsonBody)
        assertEquals("K7M-9PX", success.value.formattedJoinCode)

        val invalidCode = client.joinExcursion("BAD", "Sam")
        assertIs<LodestarError.InvalidJoinCode>(assertIs<LodestarOutcome.Failure>(invalidCode).error)

        val full = LodestarClient {
            HttpResult(409, """{"error":"excursion has reached the 30-participant limit"}""")
        }.joinExcursion("K7M-9PX", "Sam")
        assertIs<LodestarError.ExcursionFull>(assertIs<LodestarOutcome.Failure>(full).error)
    }

    @Test
    fun serverEventDecodesSnapshotAndParticipantJoinedGoldenFrames() {
        val snapshotJson = """
            {
              "v": 1,
              "type": "snapshot",
              "excursion_id": "11111111-2222-4333-8444-555555555555",
              "self_participant_id": "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee",
              "participants": [
                {"participant_id": "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee", "display_name": "Alex", "is_host": true}
              ]
            }
        """.trimIndent()
        val snapshot = assertIs<ServerEvent.Snapshot>(
            LodestarJson.decodeFromString(ServerEvent.serializer(), snapshotJson),
        )
        assertEquals(1, snapshot.v)
        assertEquals(1, snapshot.participants.size)
        assertTrue(snapshot.participants[0].isHost)

        val joinedJson = """
            {
              "v": 1,
              "type": "participant_joined",
              "participant": {"participant_id": "bbbbbbbb-cccc-4ddd-8eee-ffffffffffff", "display_name": "Sam", "is_host": false}
            }
        """.trimIndent()
        val joined = assertIs<ServerEvent.ParticipantJoined>(
            LodestarJson.decodeFromString(ServerEvent.serializer(), joinedJson),
        )
        assertEquals("Sam", joined.participant.displayName)
        assertFalse(joined.participant.isHost)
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
        assertFalse(resp.toString().contains(resp.sessionToken))
        assertTrue(resp.toString().contains("[REDACTED]"))

        val joinResp = JoinExcursionResponse(
            excursionId = "11111111-2222-4333-8444-555555555555",
            participantId = "bbbbbbbb-cccc-4ddd-8eee-ffffffffffff",
            sessionToken = "fedcba9876543210fedcba9876543210fedcba9876543210fedcba9876543210",
            expiresAt = "2026-12-20T20:00:00Z",
        )
        assertFalse(joinResp.toString().contains(joinResp.sessionToken))
        assertTrue(joinResp.toString().contains("[REDACTED]"))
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

        assertIs<LodestarOutcome.Success<ActiveExcursion>>(client.createExcursion("a".repeat(32)))
        assertIs<LodestarOutcome.Success<ActiveExcursion>>(client.createExcursion("🚴".repeat(32)))
        assertEquals(2, calls)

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
        val err400 = assertIs<LodestarError.BadRequest>(assertIs<LodestarOutcome.Failure>(badRequest).error)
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
        assertEquals("110100", JoinCodeFormatter.normalizeOrNull("iLo-10O"))
        assertNull(JoinCodeFormatter.normalizeOrNull("UUUUUU"))
        assertNull(JoinCodeFormatter.normalizeOrNull("SHORT"))
    }

    @Test
    fun rethrowsCancellationExceptionFromTransport() = runTest {
        val client = LodestarClient {
            throw CancellationException("caller cancelled")
        }

        assertFailsWith<CancellationException> {
            client.createExcursion("Alex")
        }
        assertFailsWith<CancellationException> {
            client.joinExcursion("K7M-9PX", "Sam")
        }
    }

    @Test
    fun positionEventsEncodeVersionAndDecodeGoldenFramesWithRedactedToString() {
        val update = ClientEvent.PositionUpdate(
            lat = 37.7749,
            lng = -122.4194,
            altMeters = 42.5,
            headingDeg = 90.0,
            accuracyMeters = 4.0,
            recordedAt = "2026-12-19T20:00:00Z",
        )
        val encoded = LodestarJson.encodeToString(ClientEvent.serializer(), update)
        assertTrue(encoded.contains(""""type":"position_update""""))
        assertTrue(encoded.contains(""""v":1"""))
        assertTrue(encoded.contains(""""lat":37.7749"""))
        assertFalse(update.toString().contains("37.7749"))
        assertFalse(update.toString().contains("-122.4194"))

        val broadcastJson = """
            {
              "v": 1,
              "type": "position_broadcast",
              "position": {
                "target_id": "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee",
                "target_kind": "participant",
                "lat": 37.7749,
                "lng": -122.4194,
                "alt_m": 42.5,
                "heading_deg": 90.0,
                "accuracy_m": 4.0,
                "recorded_at": "2026-12-19T20:00:00Z",
                "server_received_at": "2026-12-19T20:00:01Z"
              }
            }
        """.trimIndent()
        val broadcast = assertIs<ServerEvent.PositionBroadcast>(
            LodestarJson.decodeFromString(ServerEvent.serializer(), broadcastJson),
        )
        assertEquals(TargetKind.PARTICIPANT, broadcast.position.targetKind)
        assertEquals(37.7749, broadcast.position.lat)
        assertEquals(42.5, broadcast.position.altMeters)
        assertFalse(broadcast.position.toString().contains("37.7749"))
        assertTrue(broadcast.position.toString().contains("[REDACTED]"))
    }

    @Test
    fun setPausedEventEncodesVersionAndPausedFlag() {
        val pausedJson = LodestarJson.encodeToString(
            ClientEvent.serializer(),
            ClientEvent.SetPaused(paused = true),
        )
        assertTrue(pausedJson.contains(""""type":"set_paused""""))
        assertTrue(pausedJson.contains(""""v":1"""))
        assertTrue(pausedJson.contains(""""paused":true"""))

        val resumedJson = LodestarJson.encodeToString(
            ClientEvent.serializer(),
            ClientEvent.SetPaused(paused = false),
        )
        assertTrue(resumedJson.contains(""""paused":false"""))
    }

    @Test
    fun hostControlAndLeaveEndpointsSendBearerAuthAndDecodeLifecycleEvents() = runTest {
        val requests = mutableListOf<HttpRequest>()
        val client = LodestarClient { req ->
            requests += req
            when (req.path) {
                "/v1/excursions/exc-1/rotate-code" ->
                    HttpResult(200, """{"join_code":"R4T8VN"}""")
                "/v1/excursions/exc-1/extend" ->
                    HttpResult(200, """{"expires_at":"2026-12-22T12:00:00Z"}""")
                "/v1/excursions/exc-1/end" ->
                    HttpResult(204, "")
                "/v1/excursions/exc-1/leave" ->
                    HttpResult(204, "")
                else -> HttpResult(403, """{"error":"only the Host can perform this action"}""")
            }
        }

        val rotated = assertIs<LodestarOutcome.Success<String>>(
            client.rotateJoinCode("exc-1", "tok-host"),
        )
        assertEquals("R4T8VN", rotated.value)
        assertEquals("Bearer tok-host", requests.last().headers["Authorization"])

        val extended = assertIs<LodestarOutcome.Success<String>>(
            client.extendExcursion("exc-1", "tok-host"),
        )
        assertEquals("2026-12-22T12:00:00Z", extended.value)

        assertIs<LodestarOutcome.Success<Unit>>(client.endExcursion("exc-1", "tok-host"))
        assertIs<LodestarOutcome.Success<Unit>>(client.leaveExcursion("exc-1", "tok-peer"))

        val forbidden = assertIs<LodestarOutcome.Failure>(
            client.rotateJoinCode("exc-other", "tok-peer"),
        )
        assertIs<LodestarError.Forbidden>(forbidden.error)

        val left = assertIs<ServerEvent.ParticipantLeft>(
            LodestarJson.decodeFromString(
                ServerEvent.serializer(),
                """{"v":1,"type":"participant_left","participant_id":"p-2"}""",
            ),
        )
        assertEquals("p-2", left.participantId)

        val hostChanged = assertIs<ServerEvent.HostChanged>(
            LodestarJson.decodeFromString(
                ServerEvent.serializer(),
                """{"v":1,"type":"host_changed","host_participant_id":"p-3"}""",
            ),
        )
        assertEquals("p-3", hostChanged.hostParticipantId)

        val ended = assertIs<ServerEvent.ExcursionEnded>(
            LodestarJson.decodeFromString(
                ServerEvent.serializer(),
                """{"v":1,"type":"excursion_ended","excursion_id":"exc-1"}""",
            ),
        )
        assertEquals("exc-1", ended.excursionId)
    }
}
