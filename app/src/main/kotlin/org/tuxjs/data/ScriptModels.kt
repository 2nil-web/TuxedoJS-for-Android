package org.tuxjs.data

import java.util.UUID

data class ScriptRecord(
    val id: String = UUID.randomUUID().toString(),
    val name: String = "",
    val scriptPath: String = "",
    val keyFile: String? = null,
    val keyLabel: String? = null,
    val permissions: List<String> = emptyList(),
    val startupFunction: String = "",
    val icon: String = "",
    val iconColor: Int = -1,
) {
    fun displayName(): String = name.ifBlank {
        scriptPath.substringAfterLast('/').substringAfterLast('\\').ifBlank { id }
    }
}

data class WindowPosition(
    val x: Int = 0,
    val y: Int = 0,
    val w: Int = 0,
    val h: Int = 0,
    val valid: Boolean = false,
)

data class AppSettings(
    val language: String = "system",
    val json5: Boolean = false,
    val fontSizeSp: Int = 14,
)

object KnownPermissions {
    val all = listOf("ssh.connect", "ssh.exec", "ssh.shell", "net.wol", "net.media")
}
