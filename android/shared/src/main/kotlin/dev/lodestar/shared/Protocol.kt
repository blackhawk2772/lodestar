package dev.lodestar.shared

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

val LodestarJson: Json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = false
}

@Serializable
data class CreateExcursionRequest(
    @SerialName("display_name") val displayName: String,
)

@Serializable
data class CreateExcursionResponse(
    @SerialName("excursion_id") val excursionId: String,
    @SerialName("join_code") val joinCode: String,
    @SerialName("participant_id") val participantId: String,
    @SerialName("session_token") val sessionToken: String,
    @SerialName("expires_at") val expiresAt: String,
)

@Serializable
data class ErrorResponse(
    val error: String,
)

object DisplayNameValidator {
    const val MAX_CODE_POINTS: Int = 32

    fun normalizeOrNull(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val codePoints = trimmed.codePointCount(0, trimmed.length)
        return if (codePoints <= MAX_CODE_POINTS) trimmed else null
    }
}

object JoinCodeFormatter {
    fun normalize(rawCode: String): String =
        rawCode.trim().uppercase().replace("-", "").replace(" ", "")

    fun formatForDisplay(rawCode: String): String {
        val clean = normalize(rawCode)
        return if (clean.length == 6) {
            "${clean.substring(0, 3)}-${clean.substring(3, 6)}"
        } else {
            clean
        }
    }
}
