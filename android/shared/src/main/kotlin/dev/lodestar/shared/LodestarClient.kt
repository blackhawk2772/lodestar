package dev.lodestar.shared

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI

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

class UrlConnectionTransport(
    private val baseUrl: String,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val connectTimeoutMs: Int = 10_000,
    private val readTimeoutMs: Int = 10_000,
) : HttpTransport {
    override suspend fun execute(request: HttpRequest): HttpResult = withContext(ioDispatcher) {
        val normalizedBase = baseUrl.trimEnd('/')
        val normalizedPath = if (request.path.startsWith("/")) request.path else "/${request.path}"
        val url = URI.create("$normalizedBase$normalizedPath").toURL()
        val connection = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = request.method.name
            connectTimeout = connectTimeoutMs
            readTimeout = readTimeoutMs
            setRequestProperty("Accept", "application/json")
            if (request.jsonBody != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
            }
            for ((key, value) in request.headers) {
                setRequestProperty(key, value)
            }
        }
        try {
            if (request.jsonBody != null) {
                connection.outputStream.use { out ->
                    out.write(request.jsonBody.toByteArray(Charsets.UTF_8))
                }
            }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            HttpResult(statusCode = code, body = body)
        } finally {
            connection.disconnect()
        }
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

    data class Unauthorized(override val message: String) : LodestarError
    data class Forbidden(override val message: String) : LodestarError
    data class NotFound(override val message: String) : LodestarError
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

        val response = try {
            transport.execute(
                HttpRequest(
                    method = HttpMethod.POST,
                    path = "/v1/excursions",
                    jsonBody = requestBody,
                ),
            )
        } catch (e: IOException) {
            return LodestarOutcome.Failure(
                LodestarError.NetworkError(e.message ?: "Network error"),
            )
        } catch (e: Exception) {
            return LodestarOutcome.Failure(
                LodestarError.NetworkError(e.message ?: "Request failed"),
            )
        }

        if (response.statusCode != 201) {
            return LodestarOutcome.Failure(mapHttpError(response))
        }

        val created = try {
            LodestarJson.decodeFromString(CreateExcursionResponse.serializer(), response.body)
        } catch (_: Exception) {
            return LodestarOutcome.Failure(
                LodestarError.ServerError(response.statusCode, "Malformed server response"),
            )
        }

        return LodestarOutcome.Success(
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

    private fun mapHttpError(response: HttpResult): LodestarError {
        val message = runCatching {
            LodestarJson.decodeFromString(ErrorResponse.serializer(), response.body).error
        }.getOrElse { "Unexpected server error (${response.statusCode})" }

        return when (response.statusCode) {
            400 -> LodestarError.InvalidDisplayName(message)
            401 -> LodestarError.Unauthorized(message)
            403 -> LodestarError.Forbidden(message)
            404 -> LodestarError.NotFound(message)
            429 -> LodestarError.RateLimited(message)
            else -> LodestarError.ServerError(response.statusCode, message)
        }
    }
}
