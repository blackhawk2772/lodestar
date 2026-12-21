package dev.lodestar.shared

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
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
) {
    override fun toString(): String =
        "CreateExcursionResponse(excursionId=$excursionId, joinCode=$joinCode, participantId=$participantId, sessionToken=[REDACTED], expiresAt=$expiresAt)"
}

@Serializable
data class JoinExcursionRequest(
    @SerialName("join_code") val joinCode: String,
    @SerialName("display_name") val displayName: String,
)

@Serializable
data class JoinExcursionResponse(
    @SerialName("excursion_id") val excursionId: String,
    @SerialName("participant_id") val participantId: String,
    @SerialName("session_token") val sessionToken: String,
    @SerialName("expires_at") val expiresAt: String,
) {
    override fun toString(): String =
        "JoinExcursionResponse(excursionId=$excursionId, participantId=$participantId, sessionToken=[REDACTED], expiresAt=$expiresAt)"
}

@Serializable
enum class TargetKind {
    @SerialName("participant")
    PARTICIPANT,

    @SerialName("tracker")
    TRACKER,
}

@Serializable
data class PositionView(
    @SerialName("target_id") val targetId: String,
    @SerialName("target_kind") val targetKind: TargetKind,
    val lat: Double,
    val lng: Double,
    @SerialName("alt_m") val altMeters: Double? = null,
    @SerialName("heading_deg") val headingDeg: Double? = null,
    @SerialName("accuracy_m") val accuracyMeters: Double? = null,
    @SerialName("recorded_at") val recordedAt: String,
    @SerialName("server_received_at") val serverReceivedAt: String,
) {
    fun toGeoPoint(): GeoPoint = GeoPoint(latDeg = lat, lngDeg = lng, altMeters = altMeters)

    override fun toString(): String =
        "PositionView(targetId=$targetId, targetKind=$targetKind, lat=[REDACTED], lng=[REDACTED], serverReceivedAt=$serverReceivedAt)"
}

@Serializable
data class ParticipantView(
    @SerialName("participant_id") val participantId: String,
    @SerialName("display_name") val displayName: String,
    @SerialName("is_host") val isHost: Boolean,
    @SerialName("is_paused") val isPaused: Boolean = false,
    val connected: Boolean = true,
)

@Serializable
data class SyncPositionInput(
    val lat: Double,
    val lng: Double,
    @SerialName("alt_m") val altMeters: Double? = null,
    @SerialName("heading_deg") val headingDeg: Double? = null,
    @SerialName("accuracy_m") val accuracyMeters: Double? = null,
    @SerialName("recorded_at") val recordedAt: String,
) {
    override fun toString(): String =
        "SyncPositionInput(lat=[REDACTED], lng=[REDACTED], recordedAt=$recordedAt)"
}

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class SyncRequest(
    @EncodeDefault val v: Int = 1,
    val position: SyncPositionInput? = null,
    @SerialName("is_paused") val isPaused: Boolean? = null,
    @SerialName("since_revision") val sinceRevision: Long? = null,
)

@Serializable
data class SyncResponse(
    val v: Int = 1,
    val revision: Long,
    val unchanged: Boolean,
    @SerialName("expires_at") val expiresAt: String,
    @SerialName("excursion_id") val excursionId: String? = null,
    @SerialName("self_participant_id") val selfParticipantId: String? = null,
    @SerialName("host_participant_id") val hostParticipantId: String? = null,
    @SerialName("join_code") val joinCode: String? = null,
    val participants: List<ParticipantView>? = null,
    val positions: List<PositionView>? = null,
) {
    override fun toString(): String =
        "SyncResponse(v=$v, revision=$revision, unchanged=$unchanged, expiresAt=$expiresAt, participantCount=${participants?.size}, positionCount=${positions?.size})"
}

@Serializable
data class RotateCodeResponse(
    @SerialName("join_code") val joinCode: String,
)

@Serializable
data class ExtendExcursionResponse(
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
    private const val CROCKFORD_ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"

    fun normalize(rawCode: String): String =
        rawCode.trim().uppercase().replace("-", "").replace(" ", "")

    fun normalizeOrNull(rawCode: String): String? {
        val out = StringBuilder(6)
        for (ch in rawCode) {
            if (ch == '-' || ch.isWhitespace()) continue
            val mapped = when (val upper = ch.uppercaseChar()) {
                'I', 'L' -> '1'
                'O' -> '0'
                else -> upper
            }
            if (mapped !in CROCKFORD_ALPHABET) return null
            out.append(mapped)
        }
        return if (out.length == 6) out.toString() else null
    }

    fun formatForDisplay(rawCode: String): String {
        val clean = normalize(rawCode)
        return if (clean.length == 6) {
            "${clean.substring(0, 3)}-${clean.substring(3, 6)}"
        } else {
            clean
        }
    }
}
