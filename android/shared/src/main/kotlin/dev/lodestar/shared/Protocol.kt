package dev.lodestar.shared

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonClassDiscriminator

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

@OptIn(ExperimentalSerializationApi::class)
@Serializable
@JsonClassDiscriminator("type")
sealed interface ClientEvent {
    val v: Int

    @Serializable
    @SerialName("position_update")
    data class PositionUpdate(
        @EncodeDefault override val v: Int = 1,
        val lat: Double,
        val lng: Double,
        @SerialName("alt_m") val altMeters: Double? = null,
        @SerialName("heading_deg") val headingDeg: Double? = null,
        @SerialName("accuracy_m") val accuracyMeters: Double? = null,
        @SerialName("recorded_at") val recordedAt: String,
    ) : ClientEvent {
        override fun toString(): String =
            "PositionUpdate(v=$v, lat=[REDACTED], lng=[REDACTED], recordedAt=$recordedAt)"
    }

    @Serializable
    @SerialName("set_paused")
    data class SetPaused(
        @EncodeDefault override val v: Int = 1,
        val paused: Boolean,
    ) : ClientEvent
}

@Serializable
data class ParticipantView(
    @SerialName("participant_id") val participantId: String,
    @SerialName("display_name") val displayName: String,
    @SerialName("is_host") val isHost: Boolean,
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
@JsonClassDiscriminator("type")
sealed interface ServerEvent {
    val v: Int

    @Serializable
    @SerialName("snapshot")
    data class Snapshot(
        override val v: Int = 1,
        @SerialName("excursion_id") val excursionId: String,
        @SerialName("self_participant_id") val selfParticipantId: String,
        val participants: List<ParticipantView>,
        val positions: List<PositionView> = emptyList(),
    ) : ServerEvent

    @Serializable
    @SerialName("participant_joined")
    data class ParticipantJoined(
        override val v: Int = 1,
        val participant: ParticipantView,
    ) : ServerEvent

    @Serializable
    @SerialName("participant_left")
    data class ParticipantLeft(
        override val v: Int = 1,
        @SerialName("participant_id") val participantId: String,
    ) : ServerEvent

    @Serializable
    @SerialName("host_changed")
    data class HostChanged(
        override val v: Int = 1,
        @SerialName("host_participant_id") val hostParticipantId: String,
    ) : ServerEvent

    @Serializable
    @SerialName("excursion_ended")
    data class ExcursionEnded(
        override val v: Int = 1,
        @SerialName("excursion_id") val excursionId: String,
    ) : ServerEvent

    @Serializable
    @SerialName("position_broadcast")
    data class PositionBroadcast(
        override val v: Int = 1,
        val position: PositionView,
    ) : ServerEvent

    @Serializable
    @SerialName("error")
    data class Error(
        override val v: Int = 1,
        val code: String,
        val message: String,
    ) : ServerEvent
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
