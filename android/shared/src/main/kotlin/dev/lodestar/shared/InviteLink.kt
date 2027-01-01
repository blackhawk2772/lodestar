package dev.lodestar.shared

import java.net.URI

object InviteLink {
    fun buildJoinUrl(baseUrl: String, joinCode: String): String {
        val normalized = JoinCodeFormatter.normalizeOrNull(joinCode)
            ?: error("Invalid join code")
        return "${baseUrl.trimEnd('/')}/join/$normalized"
    }

    fun buildShareMessage(baseUrl: String, formattedCode: String): String {
        val displayCode = JoinCodeFormatter.formatForDisplay(formattedCode)
        val url = buildJoinUrl(baseUrl, formattedCode)
        return "Join my Lodestar Excursion ($displayCode): $url"
    }

    fun extractJoinCodeFromUrl(rawUrl: String?): String? {
        if (rawUrl.isNullOrBlank()) return null
        val path = runCatching { URI(rawUrl).path }.getOrNull() ?: return null
        val match = JOIN_PATH_REGEX.matchEntire(path) ?: return null
        val candidate = match.groupValues[1]
        val normalized = JoinCodeFormatter.normalizeOrNull(candidate) ?: return null
        return JoinCodeFormatter.formatForDisplay(normalized)
    }

    private val JOIN_PATH_REGEX = Regex("^/join/([^/]+)/?$")
}
