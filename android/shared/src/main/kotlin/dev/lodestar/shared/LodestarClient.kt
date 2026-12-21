package dev.lodestar.shared

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.DeserializationStrategy
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

enum class HttpMethod {
    GET,
    POST,
}

data class HttpRequest(
    val method: HttpMethod,
    val path: String,
    val headers: Map<String, String> = emptyMap(),
    val jsonBody: String? = null,
)

data class HttpResult(
    val statusCode: Int,
    val body: String,
)

fun interface HttpTransport {
    suspend fun execute(request: HttpRequest): HttpResult
}

internal class OkHttpTransport(
    private val baseUrl: String,
    private val okHttpClient: OkHttpClient,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : HttpTransport {
    override suspend fun execute(request: HttpRequest): HttpResult = withContext(ioDispatcher) {
        val normalizedBase = baseUrl.trimEnd('/')
        val normalizedPath = if (request.path.startsWith("/")) request.path else "/${request.path}"
        val builder = Request.Builder()
            .url("$normalizedBase$normalizedPath")
            .header("Accept", "application/json")

        for ((key, value) in request.headers) {
            builder.header(key, value)
        }

        when (request.method) {
            HttpMethod.GET -> builder.get()
            HttpMethod.POST -> {
                val body = (request.jsonBody ?: "").toRequestBody(JSON_MEDIA_TYPE)
                builder.post(body)
            }
        }

        okHttpClient.newCall(builder.build()).execute().use { response ->
            HttpResult(
                statusCode = response.code,
                body = response.body?.string().orEmpty(),
            )
        }
    }

    private companion object {
        val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}

data class ActiveExcursion(
    val excursionId: String,
    val joinCode: String,
    val formattedJoinCode: String,
    val participantId: String,
    val sessionToken: String,
    val expiresAt: String,
) {
    override fun toString(): String =
        "ActiveExcursion(excursionId=$excursionId, joinCode=$joinCode, participantId=$participantId, sessionToken=[REDACTED], expiresAt=$expiresAt)"
}

sealed interface LodestarError {
    val message: String

    data class InvalidDisplayName(
        override val message: String = "Display name must be between 1 and ${DisplayNameValidator.MAX_CODE_POINTS} characters",
    ) : LodestarError

    data class InvalidJoinCode(
        override val message: String = "Join code must be 6 valid characters",
    ) : LodestarError

    data class BadRequest(override val message: String) : LodestarError
    data class Unauthorized(override val message: String) : LodestarError
    data class Forbidden(override val message: String) : LodestarError
    data class NotFound(override val message: String) : LodestarError
    data class ExcursionFull(override val message: String) : LodestarError
    data class RateLimited(override val message: String) : LodestarError
    data class ServerError(val statusCode: Int, override val message: String) : LodestarError
    data class NetworkError(override val message: String) : LodestarError
}

sealed interface LodestarOutcome<out T> {
    data class Success<T>(val value: T) : LodestarOutcome<T>
    data class Failure(val error: LodestarError) : LodestarOutcome<Nothing>
}

class LodestarClient(
    private val transport: HttpTransport,
) {
    suspend fun createExcursion(displayName: String): LodestarOutcome<ActiveExcursion> {
        val normalized = DisplayNameValidator.normalizeOrNull(displayName)
            ?: return LodestarOutcome.Failure(LodestarError.InvalidDisplayName())

        val requestBody = LodestarJson.encodeToString(
            CreateExcursionRequest.serializer(),
            CreateExcursionRequest(displayName = normalized),
        )

        return when (
            val result = postJson(
                path = "/v1/excursions",
                expectedStatus = 201,
                deserializer = CreateExcursionResponse.serializer(),
                jsonBody = requestBody,
            )
        ) {
            is LodestarOutcome.Success -> {
                val created = result.value
                LodestarOutcome.Success(
                    ActiveExcursion(
                        excursionId = created.excursionId,
                        joinCode = created.joinCode,
                        formattedJoinCode = JoinCodeFormatter.formatForDisplay(created.joinCode),
                        participantId = created.participantId,
                        sessionToken = created.sessionToken,
                        expiresAt = created.expiresAt,
                    ),
                )
            }
            is LodestarOutcome.Failure -> result
        }
    }

    suspend fun joinExcursion(
        joinCode: String,
        displayName: String,
    ): LodestarOutcome<ActiveExcursion> {
        val normalizedCode = JoinCodeFormatter.normalizeOrNull(joinCode)
            ?: return LodestarOutcome.Failure(LodestarError.InvalidJoinCode())
        val normalizedName = DisplayNameValidator.normalizeOrNull(displayName)
            ?: return LodestarOutcome.Failure(LodestarError.InvalidDisplayName())

        val requestBody = LodestarJson.encodeToString(
            JoinExcursionRequest.serializer(),
            JoinExcursionRequest(joinCode = normalizedCode, displayName = normalizedName),
        )

        return when (
            val result = postJson(
                path = "/v1/excursions/join",
                expectedStatus = 200,
                deserializer = JoinExcursionResponse.serializer(),
                jsonBody = requestBody,
            )
        ) {
            is LodestarOutcome.Success -> {
                val joined = result.value
                LodestarOutcome.Success(
                    ActiveExcursion(
                        excursionId = joined.excursionId,
                        joinCode = normalizedCode,
                        formattedJoinCode = JoinCodeFormatter.formatForDisplay(normalizedCode),
                        participantId = joined.participantId,
                        sessionToken = joined.sessionToken,
                        expiresAt = joined.expiresAt,
                    ),
                )
            }
            is LodestarOutcome.Failure -> result
        }
    }

    suspend fun rotateJoinCode(
        excursionId: String,
        sessionToken: String,
    ): LodestarOutcome<String> = when (
        val result = postJson(
            path = "/v1/excursions/$excursionId/rotate-code",
            expectedStatus = 200,
            deserializer = RotateCodeResponse.serializer(),
            bearerToken = sessionToken,
        )
    ) {
        is LodestarOutcome.Success -> LodestarOutcome.Success(result.value.joinCode)
        is LodestarOutcome.Failure -> result
    }

    suspend fun extendExcursion(
        excursionId: String,
        sessionToken: String,
    ): LodestarOutcome<String> = when (
        val result = postJson(
            path = "/v1/excursions/$excursionId/extend",
            expectedStatus = 200,
            deserializer = ExtendExcursionResponse.serializer(),
            bearerToken = sessionToken,
        )
    ) {
        is LodestarOutcome.Success -> LodestarOutcome.Success(result.value.expiresAt)
        is LodestarOutcome.Failure -> result
    }

    suspend fun endExcursion(
        excursionId: String,
        sessionToken: String,
    ): LodestarOutcome<Unit> = postNoContent("/v1/excursions/$excursionId/end", sessionToken)

    suspend fun leaveExcursion(
        excursionId: String,
        sessionToken: String,
    ): LodestarOutcome<Unit> = postNoContent("/v1/excursions/$excursionId/leave", sessionToken)

    suspend fun syncExcursion(
        excursionId: String,
        sessionToken: String,
        request: SyncRequest,
    ): LodestarOutcome<SyncResponse> {
        val requestBody = LodestarJson.encodeToString(SyncRequest.serializer(), request)
        return postJson(
            path = "/v1/excursions/$excursionId/sync",
            expectedStatus = 200,
            deserializer = SyncResponse.serializer(),
            jsonBody = requestBody,
            bearerToken = sessionToken,
        )
    }

    private suspend fun <T> postJson(
        path: String,
        expectedStatus: Int,
        deserializer: DeserializationStrategy<T>,
        jsonBody: String? = null,
        bearerToken: String? = null,
    ): LodestarOutcome<T> {
        val headers = bearerToken?.let { mapOf("Authorization" to "Bearer $it") } ?: emptyMap()
        val httpResult = when (
            val response = executeSafely(
                HttpRequest(
                    method = HttpMethod.POST,
                    path = path,
                    headers = headers,
                    jsonBody = jsonBody,
                ),
            )
        ) {
            is LodestarOutcome.Success -> response.value
            is LodestarOutcome.Failure -> return response
        }

        if (httpResult.statusCode != expectedStatus) {
            return LodestarOutcome.Failure(mapHttpError(httpResult))
        }

        return try {
            LodestarOutcome.Success(LodestarJson.decodeFromString(deserializer, httpResult.body))
        } catch (_: Exception) {
            LodestarOutcome.Failure(
                LodestarError.ServerError(httpResult.statusCode, "Malformed server response"),
            )
        }
    }

    private suspend fun postNoContent(
        path: String,
        sessionToken: String,
    ): LodestarOutcome<Unit> {
        val httpResult = when (
            val response = executeSafely(
                HttpRequest(
                    method = HttpMethod.POST,
                    path = path,
                    headers = mapOf("Authorization" to "Bearer $sessionToken"),
                ),
            )
        ) {
            is LodestarOutcome.Success -> response.value
            is LodestarOutcome.Failure -> return response
        }
        return if (httpResult.statusCode in 200..299) {
            LodestarOutcome.Success(Unit)
        } else {
            LodestarOutcome.Failure(mapHttpError(httpResult))
        }
    }

    private suspend fun executeSafely(request: HttpRequest): LodestarOutcome<HttpResult> =
        try {
            LodestarOutcome.Success(transport.execute(request))
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            LodestarOutcome.Failure(LodestarError.NetworkError(e.message ?: "Network error"))
        } catch (e: Exception) {
            LodestarOutcome.Failure(LodestarError.NetworkError(e.message ?: "Request failed"))
        }

    private fun mapHttpError(response: HttpResult): LodestarError {
        val message = runCatching {
            LodestarJson.decodeFromString(ErrorResponse.serializer(), response.body).error
        }.getOrElse { "Unexpected server error (${response.statusCode})" }

        return when (response.statusCode) {
            400 -> LodestarError.BadRequest(message)
            401 -> LodestarError.Unauthorized(message)
            403 -> LodestarError.Forbidden(message)
            404 -> LodestarError.NotFound(message)
            409 -> LodestarError.ExcursionFull(message)
            429 -> LodestarError.RateLimited(message)
            else -> LodestarError.ServerError(response.statusCode, message)
        }
    }
}

/**
 * Owns a single lifecycle-managed [OkHttpClient] for all HTTPS requests and sync polls.
 * Uses warm HTTP/2 connection pooling with no 25-second WebSocket keepalive timer.
 */
class LodestarNetwork internal constructor(
    baseUrl: String,
    private val okHttpClient: OkHttpClient,
) : AutoCloseable {
    constructor(baseUrl: String) : this(baseUrl, defaultOkHttpClient())

    val client: LodestarClient = LodestarClient(OkHttpTransport(baseUrl, okHttpClient))

    override fun close() {
        okHttpClient.dispatcher.cancelAll()
        okHttpClient.connectionPool.evictAll()
        okHttpClient.dispatcher.executorService.shutdown()
    }

    internal companion object {
        fun defaultOkHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .build()
    }
}
