package org.tuxjs.core

enum class IconKind { PNG, SVG, JPEG, OTHER }
data class IconRef(val kind: IconKind, val base64: Boolean, val data: String, val mime: String = "")

object Icons {
    const val MAX_CHARS = 400_000

    fun parse(v: Any?): IconRef? {
        val s = (v as? String)?.trim() ?: return null
        if (s.isEmpty() || s.length > MAX_CHARS) return null
        val lower = s.lowercase()
        return when {
            lower.startsWith("data:image/png;base64,") ->
                IconRef(IconKind.PNG, true, s.substringAfter(',').filterNot { it.isWhitespace() }, "image/png")
            lower.startsWith("data:image/jpeg;base64,") || lower.startsWith("data:image/jpg;base64,") ->
                IconRef(IconKind.JPEG, true, s.substringAfter(',').filterNot { it.isWhitespace() }, "image/jpeg")
            lower.startsWith("data:image/svg+xml;base64,") ->
                IconRef(IconKind.SVG, true, s.substringAfter(',').filterNot { it.isWhitespace() }, "image/svg+xml")
            lower.startsWith("data:image/svg+xml;utf8,") -> {
                val raw = s.substringAfter(',')
                IconRef(IconKind.SVG, false, urlDecode(raw), "image/svg+xml")
            }
            lower.startsWith("data:image/svg+xml,") -> {
                val raw = s.substringAfter(',')
                val decoded = if (raw.contains('%')) urlDecode(raw) else raw
                IconRef(IconKind.SVG, false, decoded, "image/svg+xml")
            }
            lower.startsWith("data:image/") && lower.contains(";base64,") -> {
                val mime = s.substring(5, s.indexOf(';')).lowercase()
                val kind = when {
                    mime.contains("png") -> IconKind.PNG
                    mime.contains("jpeg") || mime.contains("jpg") -> IconKind.JPEG
                    mime.contains("svg") -> IconKind.SVG
                    else -> IconKind.OTHER
                }
                IconRef(kind, true, s.substringAfter(',').filterNot { it.isWhitespace() }, mime)
            }
            s.startsWith("<") && s.contains("<svg", ignoreCase = true) -> IconRef(IconKind.SVG, false, s, "image/svg+xml")
            else -> null
        }
    }

    private fun urlDecode(s: String): String {
        return try {
            java.net.URLDecoder.decode(s, "UTF-8")
        } catch (_: Exception) {
            s
        }
    }
}
