package org.tuxjs.ssh

import com.trilead.ssh2.Connection
import com.trilead.ssh2.InteractiveCallback
import com.trilead.ssh2.Session
import org.tuxjs.core.Json
import org.tuxjs.data.ScriptStore
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

class SshBridge(private val store: ScriptStore) {
    class Conn(
        val id: String,
        val profileId: String,
        val connection: Connection,
        @Volatile var closed: Boolean = false,
    )
    class ShellSession(
        val id: String,
        val connId: String,
        val session: Session,
        @Volatile var closed: Boolean = false,
    )

    private val conns = ConcurrentHashMap<String, Conn>()
    private val shells = ConcurrentHashMap<String, ShellSession>()

    private fun profilesFileCandidates(): List<File> {
        val ctx = store.appContext()
        return listOf(
            File(ctx.filesDir, "profiles.json"),
            // TuxedoSSH-compatible location inside app files (if user copies it)
            File(ctx.filesDir, "tuxssh/profiles.json"),
        )
    }

    private fun loadProfilesRaw(): List<Map<String, Any?>> {
        for (f in profilesFileCandidates()) {
            if (!f.isFile) continue
            try {
                val root = Json.parse(f.readText(Charsets.UTF_8))
                val list = when (root) {
                    is List<*> -> root
                    is Map<*, *> -> (root["profiles"] as? List<*>) ?: emptyList<Any?>()
                    else -> emptyList<Any?>()
                }
                return list.mapNotNull { it as? Map<*, *> }.map { m -> m.entries.associate { (k, v) -> k.toString() to v } }
            } catch (_: Exception) { }
        }
        return emptyList()
    }

    private fun publicProfile(m: Map<String, Any?>): Map<String, Any?> = linkedMapOf(
        "id" to (m["id"] as? String ?: ""),
        "name" to ((m["name"] as? String).orEmpty()),
        "host" to ((m["host"] as? String).orEmpty()),
        "port" to ((m["port"] as? Number)?.toInt() ?: 22),
        "user" to ((m["user"] as? String).orEmpty()),
        "auth" to ((m["auth"] as? String) ?: "password"),
        "hasSecret" to (!((m["keyFile"] as? String).isNullOrBlank()) || !((m["password"] as? String).isNullOrBlank())),
    )

    fun profilesJson(): String = Json.write(loadProfilesRaw().map { publicProfile(it) })

    fun profileJson(id: String): String {
        val p = loadProfilesRaw().firstOrNull { (it["id"] as? String) == id }?.let { publicProfile(it) }
        return Json.write(p)
    }

    private fun resolveSecret(profile: Map<String, Any?>, options: Map<String, Any?>): Pair<CharArray?, String> {
        // options may contain "password" or "passphrase" (used by script) - allowed but not persisted; never returned.
        val optPass = (options["password"] as? String) ?: (options["passphrase"] as? String) ?: ""
        val auth = (profile["auth"] as? String) ?: "password"
        val keyName = profile["keyFile"] as? String
        if (auth == "key" && !keyName.isNullOrBlank()) {
            val keyText = try { store.readKey(keyName) } catch (_: Exception) {
                // also try raw path in filesDir/keys
                val f = File(store.appContext().filesDir, "keys/$keyName")
                if (f.isFile) f.readText(Charsets.UTF_8) else ""
            }
            if (keyText.isBlank()) return null to optPass
            return keyText.toCharArray() to optPass
        }
        val password = optPass.ifBlank { (profile["password"] as? String) ?: "" }
        return null to password
    }

    fun connect(profileId: String, optionsJson: String): String {
        val profile = loadProfilesRaw().firstOrNull { (it["id"] as? String) == profileId }
            ?: return Json.write(null)
        val options = try { (Json.parse(optionsJson) as? Map<*, *>)?.entries?.associate { it.key.toString() to it.value } ?: emptyMap() } catch (_: Exception) { emptyMap() }
        val host = (profile["host"] as? String).orEmpty()
        val port = ((profile["port"] as? Number)?.toInt() ?: 22).coerceIn(1, 65535)
        val user = (profile["user"] as? String).orEmpty()
        if (host.isBlank() || user.isBlank()) return Json.write(null)

        return try {
            val conn = Connection(host, port)
            conn.connect(null, 15000, 20000)
            val (keyPem, secret) = resolveSecret(profile, options)
            val authed = if (keyPem != null) {
                conn.authenticateWithPublicKey(user, keyPem, secret.ifEmpty { null })
            } else {
                var ok = false
                if (conn.isAuthMethodAvailable(user, "password")) {
                    ok = conn.authenticateWithPassword(user, secret)
                }
                if (!ok && conn.isAuthMethodAvailable(user, "keyboard-interactive")) {
                    ok = conn.authenticateWithKeyboardInteractive(user, object : InteractiveCallback {
                        override fun replyToChallenge(name: String?, instruction: String?, numPrompts: Int, prompt: Array<out String>?, echo: BooleanArray?): Array<String> {
                            return Array(numPrompts) { secret }
                        }
                    })
                }
                ok
            }
            if (!authed) {
                try { conn.close() } catch (_: Throwable) {}
                return Json.write(linkedMapOf("id" to "", "profileId" to profileId, "connected" to false, "error" to "Authentication failed"))
            }
            val id = UUID.randomUUID().toString()
            conns[id] = Conn(id, profileId, conn)
            Json.write(linkedMapOf("id" to id, "profileId" to profileId, "connected" to true, "host" to host, "port" to port, "user" to user))
        } catch (e: Exception) {
            Json.write(linkedMapOf("id" to "", "profileId" to profileId, "connected" to false, "error" to (e.message ?: "SSH connect failed")))
        }
    }

    fun exec(connId: String, command: String, optionsJson: String): String {
        val c = conns[connId] ?: return Json.write(linkedMapOf("ok" to false, "code" to -1, "stdout" to "", "stderr" to "Unknown SSH connection", "truncated" to false))
        val opts = try { (Json.parse(optionsJson) as? Map<*, *>)?.entries?.associate { it.key.toString() to it.value } ?: emptyMap() } catch (_: Exception) { emptyMap() }
        val pty = opts["pty"] as? Boolean ?: false
        val timeoutMs = ((opts["timeoutMs"] as? Number)?.toLong() ?: 30000L).coerceIn(1000L, 300000L)
        var session: Session? = null
        return try {
            session = c.connection.openSession()
            if (pty) session.requestPTY("xterm-256color", 120, 30, 0, 0, null)
            session.execCommand(command)
            val stdout = readStreamLimited(session.stdout, 256 * 1024, timeoutMs)
            val stderr = readStreamLimited(session.stderr, 256 * 1024, timeoutMs)
            // wait for exit status with timeout
            val deadline = System.currentTimeMillis() + timeoutMs
            while (session.exitStatus == null && System.currentTimeMillis() < deadline) {
                try { Thread.sleep(50) } catch (_: InterruptedException) { break }
            }
            val code = session.exitStatus
            Json.write(linkedMapOf(
                "ok" to ((code ?: -1) == 0),
                "code" to (code ?: -1),
                "stdout" to stdout.first,
                "stderr" to stderr.first,
                "truncated" to (stdout.second || stderr.second),
            ))
        } catch (e: Exception) {
            Json.write(linkedMapOf("ok" to false, "code" to -1, "stdout" to "", "stderr" to (e.message ?: "exec failed"), "truncated" to false))
        } finally {
            try { session?.close() } catch (_: Throwable) {}
        }
    }

    private fun readStreamLimited(input: InputStream?, limit: Int, timeoutMs: Long): Pair<String, Boolean> {
        if (input == null) return "" to false
        val out = ByteArrayOutputStream()
        val buf = ByteArray(4096)
        val deadline = System.currentTimeMillis() + timeoutMs
        var truncated = false
        try {
            while (System.currentTimeMillis() < deadline) {
                val avail = try { input.available() } catch (_: Exception) { 0 }
                if (avail <= 0) {
                    // try a small blocking read by sleeping then checking again; stream may block, so avoid hard block
                    try { Thread.sleep(30) } catch (_: InterruptedException) { break }
                    val avail2 = try { input.available() } catch (_: Exception) { 0 }
                    if (avail2 <= 0) {
                        // if nothing has arrived for a bit and we already read something, break
                        if (out.size() > 0) break else continue
                    }
                }
                val n = try { input.read(buf, 0, minOf(buf.size, limit - out.size())) } catch (_: Exception) { -1 }
                if (n <= 0) break
                out.write(buf, 0, n)
                if (out.size() >= limit) { truncated = true; break }
            }
        } catch (_: Exception) { }
        return out.toString(Charsets.UTF_8.name()) to truncated
    }

    fun openShell(connId: String, optionsJson: String): String {
        val c = conns[connId] ?: return Json.write(null)
        val opts = try { (Json.parse(optionsJson) as? Map<*, *>)?.entries?.associate { it.key.toString() to it.value } ?: emptyMap() } catch (_: Exception) { emptyMap() }
        val cols = ((opts["cols"] as? Number)?.toInt() ?: 100).coerceIn(10, 500)
        val rows = ((opts["rows"] as? Number)?.toInt() ?: 30).coerceIn(5, 200)
        return try {
            val session = c.connection.openSession()
            session.requestPTY("xterm-256color", cols, rows, 0, 0, null)
            session.startShell()
            val sid = UUID.randomUUID().toString()
            shells[sid] = ShellSession(sid, connId, session)
            // Drain output in background to avoid blocking remote; (events not yet wired to JS)
            thread(name = "tuxjs-shell-$sid", isDaemon = true) {
                val buf = ByteArray(4096)
                try {
                    val inp = session.stdout
                    while (!shells[sid]?.closed!!) {
                        val n = try { inp.read(buf) } catch (_: Exception) { -1 }
                        if (n <= 0) break
                        // TODO: surface as JS event when event bridge exists
                    }
                } catch (_: Throwable) {
                } finally {
                    shells.remove(sid)
                    try { session.close() } catch (_: Throwable) {}
                }
            }
            Json.write(linkedMapOf("id" to sid, "connId" to connId, "open" to true))
        } catch (e: Exception) {
            Json.write(linkedMapOf("id" to "", "connId" to connId, "open" to false, "error" to (e.message ?: "shell failed")))
        }
    }

    fun shellWrite(shellId: String, text: String) {
        val sh = shells[shellId] ?: return
        try {
            val out = sh.session.stdin
            out.write(text.toByteArray(Charsets.UTF_8))
            out.flush()
        } catch (_: Exception) { }
    }
    fun shellResize(shellId: String, cols: Int, rows: Int) {
        val sh = shells[shellId] ?: return
        try { sh.session.resizePTY(cols, rows, 0, 0) } catch (_: Throwable) {
            // some sshlib versions use different name; ignore
            try {
                val m = sh.session.javaClass.getMethod("resizePTY", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
                m.invoke(sh.session, cols, rows, 0, 0)
            } catch (_: Throwable) {}
        }
    }
    fun shellClose(shellId: String) {
        val sh = shells.remove(shellId) ?: return
        sh.closed = true
        try { sh.session.close() } catch (_: Throwable) {}
    }
    fun close(connId: String) {
        shells.entries.filter { it.value.connId == connId }.forEach { (_, sh) -> sh.closed = true; try { sh.session.close() } catch (_: Throwable) {} ; shells.remove(sh.id) }
        val c = conns.remove(connId) ?: return
        c.closed = true
        try { c.connection.close() } catch (_: Throwable) {}
    }

    fun closeAll() {
        for ((_, sh) in shells) { sh.closed = true; try { sh.session.close() } catch (_: Throwable) {} }
        shells.clear()
        for ((_, c) in conns) { c.closed = true; try { c.connection.close() } catch (_: Throwable) {} }
        conns.clear()
    }
}
