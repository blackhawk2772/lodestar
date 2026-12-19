package dev.lodestar.shared

import java.net.HttpURLConnection
import java.net.URI

data class HttpResult(
    val statusCode: Int,
    val body: String,
)

fun interface HttpTransport {
    fun postJson(path: String, jsonBody: String): HttpResult
}

class UrlConnectionTransport(
    private val baseUrl: String,
    private val connectTimeoutMs: Int = 10_000,
    private val readTimeoutMs: Int = 10_000,
) : HttpTransport {
    override fun postJson(path: String, jsonBody: String): HttpResult {
        val normalizedBase = baseUrl.trimEnd('/')
        val url = URI.create("$normalizedBase$path").toURL()
        val connection = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = connectTimeoutMs
            readTimeout = readTimeoutMs
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Accept", "application/json")
        }
        return try {
            connection.outputStream.use { out ->
                out.write(jsonBody.toByteArray(Charsets.UTF_8))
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

data class ExcursionSession(
    val excursionId: String,
    val joinCode: String,
    val formattedJoinCode: String,
    val participantId: String,
    val sessionToken: String,
    val expiresAt: String,
)

class LodestarClient(
    private val transport: HttpTransport,
) {
    fun createExcursion(displayName: String): Result<ExcursionSession> {
        val trimmed = displayName.trim()
        if (trimmed.isEmpty() || trimmed.length > MAX_DISPLAY_NAME_LENGTH) {
            return Result.failure(
                IllegalArgumentException("Display name must be between 1 and $MAX_DISPLAY_NAME_LENGTH characters"),
            )
        }

        return runCatching {
            val requestBody = LodestarJson.encodeToString(
                CreateExcursionRequest.serializer(),
                CreateExcursionRequest(displayName = trimmed),
            )
            val response = transport.postJson("/v1/excursions", requestBody)
            if (response.statusCode != 201) {
                val message = runCatching {
                    LodestarJson.decodeFromString(ErrorResponse.serializer(), response.body).error
                }.getOrElse { "Unexpected server error (${response.statusCode})" }
                throw IllegalStateException(message)
            }
            val created = LodestarJson.decodeFromString(
                CreateExcursionResponse.serializer(),
                response.body,
            )
            ExcursionSession(
                excursionId = created.excursionId,
                joinCode = created.joinCode,
                formattedJoinCode = JoinCodeFormatter.formatForDisplay(created.joinCode),
                participantId = created.participantId,
                sessionToken = created.sessionToken,
                expiresAt = created.expiresAt,
            )
        }
    }

    companion object {
        const val MAX_DISPLAY_NAME_LENGTH: Int = 32
    }
}
