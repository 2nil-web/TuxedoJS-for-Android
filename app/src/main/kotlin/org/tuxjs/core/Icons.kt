package org.tuxjs.core

enum class IconKind { PNG, SVG }
data class IconRef(val kind: IconKind, val base64: Boolean, val data: String)

object Icons {
    const val MAX_CHARS = 200_000
    private const val PNG_PREFIX = "data:image/png;base64,"
    private const val SVG_B64_PREFIX = "data:image/svg+xml;base64,"

    fun parse(v: Any?): IconRef? {
        val s = (v as? String)?.trim() ?: return null
        if (s.isEmpty() || s.length > MAX_CHARS) return null
        return when {
            s.startsWith(PNG_PREFIX, ignoreCase = true) -> IconRef(IconKind.PNG, true, s.substring(PNG_PREFIX.length).filterNot { it.isWhitespace() })
            s.startsWith(SVG_B64_PREFIX, ignoreCase = true) -> IconRef(IconKind.SVG, true, s.substring(SVG_B64_PREFIX.length).filterNot { it.isWhitespace() })
            s.startsWith("<") && s.contains("<svg", ignoreCase = true) -> IconRef(IconKind.SVG, false, s)
            else -> null
        }
    }
}
