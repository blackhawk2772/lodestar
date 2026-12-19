package dev.lodestar.app

import dev.lodestar.shared.HttpResult
import dev.lodestar.shared.LodestarClient
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class StartExcursionStateHolderTest {
    @Test
    fun transitionsFromIdleToActiveExcursionOnSuccess() = runTest {
        val client = LodestarClient {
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

        val holder = StartExcursionStateHolder(client = client, scope = this)
        assertFalse(holder.uiState.value.canSubmit)

        holder.onDisplayNameChange("Alex")
        assertTrue(holder.uiState.value.canSubmit)

        holder.onStartExcursion()
        advanceUntilIdle()

        val state = holder.uiState.value
        assertFalse(state.isLoading)
        assertNull(state.errorMessage)
        val active = assertNotNull(state.activeExcursion)
        assertEquals("K7M-9PX", active.formattedJoinCode)
    }

    @Test
    fun surfacesServerErrorAndClearsItWhenUserEditsDisplayName() = runTest {
        val client = LodestarClient {
            HttpResult(
                statusCode = 429,
                body = """{"error":"too many requests"}""",
            )
        }

        val holder = StartExcursionStateHolder(client = client, scope = this)
        holder.onDisplayNameChange("Alex")
        holder.onStartExcursion()
        advanceUntilIdle()

        assertEquals("too many requests", holder.uiState.value.errorMessage)
        assertNull(holder.uiState.value.activeExcursion)

        holder.onDisplayNameChange("Alex 2")
        assertNull(holder.uiState.value.errorMessage)
    }

    @Test
    fun ignoresDuplicateSubmitWhileRequestIsInFlight() = runTest {
        var callCount = 0
        val client = LodestarClient {
            callCount += 1
            HttpResult(
                statusCode = 201,
                body = """{"excursion_id":"id","join_code":"K7M9PX","participant_id":"pid","session_token":"tok","expires_at":"2026-12-20T20:00:00Z"}""",
            )
        }

        val holder = StartExcursionStateHolder(client = client, scope = this)
        holder.onDisplayNameChange("Alex")
        holder.onStartExcursion()
        holder.onStartExcursion()
        advanceUntilIdle()

        assertEquals(1, callCount)
    }
}
