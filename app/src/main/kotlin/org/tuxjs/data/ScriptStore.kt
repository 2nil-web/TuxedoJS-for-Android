package org.tuxjs.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import org.tuxjs.core.Json
import java.io.File
import java.util.UUID

class ScriptStore(private val ctx: Context) {
    private val prefs = ctx.getSharedPreferences("tuxjs", Context.MODE_PRIVATE)
    private val scriptsDir: File get() = File(ctx.filesDir, "scripts").apply { mkdirs() }
    private val keysDir: File get() = File(ctx.filesDir, "keys").apply { mkdirs() }
    private val iconsDir: File get() = File(ctx.filesDir, "icons").apply { mkdirs() }

    fun appContext(): Context = ctx

    fun loadScripts(): List<ScriptRecord> = try {
        val raw = prefs.getString("scripts", "[]") ?: "[]"
        val arr = Json.parse(raw) as? List<*> ?: emptyList<Any?>()
        arr.mapNotNull { e ->
            val m = e as? Map<*, *> ?: return@mapNotNull null
            ScriptRecord(
                id = m["id"] as? String ?: return@mapNotNull null,
                name = m["name"] as? String ?: "",
                scriptPath = m["scriptPath"] as? String ?: "",
                keyFile = m["keyFile"] as? String,
                keyLabel = m["keyLabel"] as? String,
                permissions = (m["permissions"] as? List<*>)?.mapNotNull { it as? String } ?: emptyList(),
                startupFunction = m["startupFunction"] as? String ?: "",
                icon = m["icon"] as? String ?: "",
                iconColor = (m["iconColor"] as? Number)?.toInt() ?: -1,
            )
        }
    } catch (_: Exception) {
        emptyList()
    }

    fun saveScripts(list: List<ScriptRecord>) {
        val json = Json.write(list.map {
            linkedMapOf<String, Any?>(
                "id" to it.id,
                "name" to it.name,
                "scriptPath" to it.scriptPath,
                "keyFile" to it.keyFile,
                "keyLabel" to it.keyLabel,
                "permissions" to it.permissions,
                "startupFunction" to it.startupFunction,
                "icon" to it.icon,
                "iconColor" to it.iconColor,
            )
        })
        prefs.edit().putString("scripts", json).apply()
    }

    fun loadSettings(): AppSettings = AppSettings(
        language = prefs.getString("language", "system") ?: "system",
        json5 = prefs.getBoolean("json5", false),
        fontSizeSp = prefs.getInt("fontSizeSp", 14),
    )

    fun saveSettings(s: AppSettings) {
        prefs.edit()
            .putString("language", s.language)
            .putBoolean("json5", s.json5)
            .putInt("fontSizeSp", s.fontSizeSp)
            .apply()
    }

    fun importScript(uri: Uri): String {
        val name = displayName(uri)?.ifBlank { "script.js" } ?: "script.js"
        val safe = sanitizeName(name).ifBlank { "script.js" }
        val dest = uniqueFile(scriptsDir, safe)
        ctx.contentResolver.openInputStream(uri)?.use { input ->
            dest.outputStream().use { out -> input.copyTo(out) }
        } ?: throw IllegalArgumentException("Cannot open script")
        return dest.absolutePath
    }

    data class KeyImportCheck(
        val baseName: String,
        val suggestedName: String,
        val exists: Boolean,
        val sameContent: Boolean,
        val bytes: ByteArray,
    )

    fun checkKeyImport(uri: Uri): KeyImportCheck {
        val bytes = ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            ?: throw IllegalArgumentException("Cannot open key file")
        if (bytes.size > 65_536) throw IllegalArgumentException("Key file too big")
        val text = String(bytes, Charsets.UTF_8)
        if (!text.contains("PRIVATE KEY")) throw IllegalArgumentException("Not a private key")
        val raw = (displayName(uri) ?: "key").trim()
        val base = sanitizeKeyName(raw).ifBlank { "key" }
        val existing = File(keysDir, base)
        val exists = existing.isFile
        val same = exists && existing.readBytes().contentEquals(bytes)
        val suggested = if (exists && !same) uniqueKeyName(base) else base
        return KeyImportCheck(baseName = base, suggestedName = suggested, exists = exists, sameContent = same, bytes = bytes)
    }

    fun commitKeyImport(check: KeyImportCheck, chosenName: String, reuseExisting: Boolean): Pair<String, String> {
        val name = sanitizeKeyName(chosenName).ifBlank { check.baseName }
        val dest = File(keysDir, name)
        if (reuseExisting && dest.isFile && dest.readBytes().contentEquals(check.bytes)) {
            return name to name
        }
        if (dest.exists() && !dest.readBytes().contentEquals(check.bytes)) {
            throw IllegalArgumentException("A different key with this name already exists")
        }
        if (!dest.exists()) dest.writeBytes(check.bytes)
        return name to name
    }

    fun importKey(uri: Uri): Pair<String, String> {
        val check = checkKeyImport(uri)
        return when {
            check.exists && check.sameContent -> commitKeyImport(check, check.baseName, reuseExisting = true)
            check.exists && !check.sameContent -> commitKeyImport(check, check.suggestedName, reuseExisting = false)
            else -> commitKeyImport(check, check.baseName, reuseExisting = false)
        }
    }

    private fun sanitizeKeyName(name: String): String {
        val base = name.substringAfterLast('/').substringAfterLast('\\').trim()
        val out = buildString(base.length) {
            for (c in base) {
                when {
                    c.isLetterOrDigit() || c == '.' || c == '_' || c == '-' -> append(c)
                    c == ' ' -> append('_')
                    else -> append('_')
                }
            }
        }
        return out.trim('.').take(80)
    }

    private fun uniqueKeyName(name: String): String {
        val f = File(name)
        val ext = f.extension
        val stem = if (ext.isNotEmpty()) name.removeSuffix(".") else name
        var i = 2
        while (true) {
            val cand = if (ext.isNotEmpty()) "_." else "_"
            if (!File(keysDir, cand).exists()) return cand
            i++
        }
    }

    fun readKey(name: String): String {
        require(!name.contains('/') && !name.contains('\\')) { "invalid key name" }
        val f = File(keysDir, name)
        if (!f.isFile) throw IllegalArgumentException("Key file missing")
        return f.readText(Charsets.UTF_8)
    }

    fun deleteKey(name: String) {
        if (name.contains('/') || name.contains('\\')) return
        File(keysDir, name).delete()
    }

    fun duplicateKey(name: String): String? {
        // Keys are reusable: keep the same key (no copy).
        if (name.contains('/') || name.contains('\\') || name.contains("..")) return null
        val src = File(keysDir, name)
        return if (src.isFile) name else null
    }

    fun importIcon(uri: Uri): String {
        val name = displayName(uri) ?: "icon.png"
        val safe = sanitizeName(name).ifBlank { "icon.png" }
        val dest = uniqueFile(iconsDir, safe)
        ctx.contentResolver.openInputStream(uri)?.use { input ->
            dest.outputStream().use { out -> input.copyTo(out) }
        } ?: throw IllegalArgumentException("Cannot open icon")
        return dest.nameWithoutExtension
    }

    fun iconFile(name: String): File? {
        if (name.isBlank()) return null
        val dir = iconsDir
        val direct = File(dir, name)
        if (direct.isFile) return direct
        return dir.listFiles()?.firstOrNull { it.isFile && it.nameWithoutExtension == name }
    }

    fun readScript(path: String): String {
        val f = File(path)
        require(f.isFile) { "Script not found: $path" }
        return f.readText(Charsets.UTF_8)
    }

    fun gcScripts(keep: List<ScriptRecord>) {
        val usedScripts = keep.map { File(it.scriptPath).absolutePath }.toSet()
        scriptsDir.listFiles()?.forEach { f ->
            if (f.isFile && f.absolutePath !in usedScripts) f.delete()
        }
        val usedKeys = keep.mapNotNull { it.keyFile }.toSet()
        keysDir.listFiles()?.forEach { f ->
            if (f.isFile && f.name !in usedKeys) f.delete()
        }
    }

    fun duplicateScript(record: ScriptRecord): ScriptRecord {
        val copyId = UUID.randomUUID().toString()
        var scriptPath = record.scriptPath
        val src = File(record.scriptPath)
        if (src.isFile) {
            val ext = src.extension.ifBlank { "js" }
            val dest = uniqueFile(scriptsDir, src.nameWithoutExtension + "-copy.$ext")
            src.copyTo(dest, overwrite = false)
            scriptPath = dest.absolutePath
        }
        val keyFile = record.keyFile?.let { duplicateKey(it) }
        return record.copy(
            id = copyId,
            name = record.name + " - Copy",
            scriptPath = scriptPath,
            keyFile = keyFile,
            keyLabel = if (keyFile != null) record.keyLabel else null,
        )
    }

    private fun displayName(uri: Uri): String? {
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) return c.getString(0)
        }
        return uri.lastPathSegment
    }

    private fun sanitizeName(name: String): String =
        name.replace(Regex("[^A-Za-z0-9._-]"), "_").take(80)

    private fun uniqueFile(dir: File, name: String): File {
        var candidate = File(dir, name)
        if (!candidate.exists()) return candidate
        val stem = candidate.nameWithoutExtension
        val ext = candidate.extension.let { if (it.isBlank()) "" else ".$it" }
        for (i in 1..9999) {
            candidate = File(dir, "$stem-$i$ext")
            if (!candidate.exists()) return candidate
        }
        return File(dir, UUID.randomUUID().toString() + ext)
    }
}


