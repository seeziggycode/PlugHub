package com.plughub.core.util

/** Direction of a logged protocol event. */
enum class LogDir(val arrow: String) { OUT("→"), IN("←"), INFO("•"), ERROR("!") }

/**
 * Raw protocol log sink. Implementations must keep secrets out of storage; use
 * [Redactor] before persisting or displaying.
 */
fun interface ProtocolLog {
    fun log(deviceId: String?, dir: LogDir, message: String)

    companion object {
        val NONE = ProtocolLog { _, _, _ -> }
    }
}

object Redactor {
    private val jsonSecretKeys = Regex(
        "(\"(?:local_?key|key|password|pass|pwd|secret|token|access_token|refresh_token|devicekey|deviceKey|selfApikey|sign)\"\\s*:\\s*\")([^\"]*)(\")",
        RegexOption.IGNORE_CASE,
    )
    private val querySecrets = Regex("((?:password|pass|secret|key)=)([^&\\s]+)", RegexOption.IGNORE_CASE)

    /** Removes known secret values and common secret-looking fields from [text]. */
    fun redact(text: String, secrets: Collection<String> = emptyList()): String {
        var out = text
        for (s in secrets) if (s.length >= 3) out = out.replace(s, "«redacted»")
        out = jsonSecretKeys.replace(out) { m -> m.groupValues[1] + "«redacted»" + m.groupValues[3] }
        out = querySecrets.replace(out) { m -> m.groupValues[1] + "«redacted»" }
        return out
    }
}
