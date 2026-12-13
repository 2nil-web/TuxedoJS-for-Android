package org.tuxjs.ssh

import com.trilead.ssh2.Connection
import com.trilead.ssh2.InteractiveCallback
import com.trilead.ssh2.ServerHostKeyVerifier
import com.trilead.ssh2.Session
import org.tuxjs.core.Json
import org.tuxjs.data.ScriptStore
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

class SshBridge(private val store: ScriptStore) {
    class Conn(
        val id: String,
        val info: Map<String, Any?>,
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

    private fun keysDir(): File = File(store.appContext().filesDir, "keys")
    private fun knownHostsFile(): File = File(store.appContext().filesDir, "known_hosts.json")

    fun keysJson(): String {
        val dir = keysDir()
        val keys = dir.listFiles()?.filter { it.isFile }?.sortedBy { it.name }?.map { it.name } ?: emptyList()
        return Json.write(keys)
    }

    private fun readKey(name: String): String {
        if (name.isBlank() || name.contains('/') || name.contains('\\') || name.contains("..")) {
            throw IllegalArgumentException("Invalid key name")
        }
        val f = File(keysDir(), name)
        if (!f.isFile) throw IllegalArgumentException("Key file missing")
        return f.readText(Charsets.UTF_8)
    }

    private fun loadKnownHosts(): MutableMap<String, String> {
        val f = knownHostsFile()
        if (!f.isFile) return linkedMapOf()
        return try {
            val root = Json.parse(f.readText(Charsets.UTF_8)) as? Map<*, *> ?: return linkedMapOf()
            root.entries.mapNotNull { (k, v) -> if (k is String && v is String) k to v else null }.toMap(linkedMapOf())
        } catch (_: Exception) { linkedMapOf() }
    }

    private fun saveKnownHost(hostPort: String, fingerprint: String) {
        val m = loadKnownHosts()
        m[hostPort] = fingerprint
        val f = knownHostsFile()
        f.parentFile?.mkdirs()
        f.writeText(Json.write(m), Charsets.UTF_8)
    }

    private fun fingerprintSha256(key: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(key)
        return "SHA256:" + Base64.getEncoder().encodeToString(digest)
    }

    private fun normalizeHostKeyPolicy(options: Map<String, Any?>): String {
        var policy = ((options["knownHost"] as? String)
            ?: (options["hostKeyPolicy"] as? String)
            ?: "tofu").lowercase().trim()
        val strict = options["strictHostKeyChecking"]
        if (strict is Boolean) {
            policy = if (strict) "strict" else "ignore"
        } else if (strict is String) {
            policy = when (strict.lowercase().trim()) {
                "no", "off", "false" -> "ignore"
                "accept-new", "tofu" -> "tofu"
                "yes", "strict", "true" -> "strict"
                else -> policy
            }
        }
        return when (policy) {
            "no", "off", "false", "insecure", "none", "ignore" -> "ignore"
            "yes", "true", "strict" -> "strict"
            else -> "tofu"
        }
    }

    fun connect(optionsJson: String): String {
        val options = try {
            (Json.parse(optionsJson) as? Map<*, *>)?.entries?.associate { it.key.toString() to it.value } ?: emptyMap()
        } catch (_: Exception) { emptyMap() }

        val host = (options["host"] as? String)?.trim().orEmpty()
        val port = ((options["port"] as? Number)?.toInt() ?: 22).coerceIn(1, 65535)
        val user = (options["user"] as? String)?.trim().orEmpty()
        val password = ((options["password"] as? String) ?: (options["passphrase"] as? String) ?: "")
        val keyId = ((options["keyId"] as? String) ?: (options["key"] as? String) ?: "").trim()
        val timeoutMs = (((options["timeoutMs"] as? Number) ?: (options["timeout"] as? Number) ?: (options["timeOutMs"] as? Number))?.toLong() ?: 15000L)
            .coerceIn(1000L, 600000L)
        val policy = normalizeHostKeyPolicy(options)

        if (host.isBlank() || user.isBlank()) {
            return Json.write(linkedMapOf("id" to "", "connected" to false, "error" to "host/user requis"))
        }

        val keyPem = if (keyId.isNotBlank()) {
            try { readKey(keyId) } catch (e: Exception) {
                return Json.write(linkedMapOf("id" to "", "connected" to false, "error" to ("Clé SSH illisible: " + (e.message ?: e.toString()))))
            }
        } else null

        if (keyPem == null && password.isEmpty()) {
            return Json.write(linkedMapOf("id" to "", "connected" to false, "error" to "No SSH credential provided (keyId/password)"))
        }

        val hostPort = "$host:$port"
        return try {
            val conn = Connection(host, port)
            val verifier = ServerHostKeyVerifier { hostname, p, serverHostKeyAlgorithm, serverHostKey ->
                val fp = fingerprintSha256(serverHostKey)
                val known = loadKnownHosts()[hostPort]
                when (policy) {
                    "ignore" -> true
                    "strict" -> known != null && known == fp
                    else -> { // tofu
                        if (known == null) { saveKnownHost(hostPort, fp); true } else known == fp
                    }
                }
            }
            conn.connect(verifier, timeoutMs.toInt(), timeoutMs.toInt())

            val authed = if (keyPem != null) {
                val pass = password.ifEmpty { null }
                conn.authenticateWithPublicKey(user, keyPem.toCharArray(), pass)
            } else {
                var ok = false
                if (conn.isAuthMethodAvailable(user, "password")) {
                    ok = conn.authenticateWithPassword(user, password)
                }
                if (!ok && conn.isAuthMethodAvailable(user, "keyboard-interactive")) {
                    ok = conn.authenticateWithKeyboardInteractive(user, object : InteractiveCallback {
                        override fun replyToChallenge(name: String?, instruction: String?, numPrompts: Int, prompt: Array<out String>?, echo: BooleanArray?): Array<String> {
                            return Array(numPrompts) { password }
                        }
                    })
                }
                ok
            }
            if (!authed) {
                try { conn.close() } catch (_: Throwable) {}
                return Json.write(linkedMapOf("id" to "", "connected" to false, "error" to "Authentication failed"))
            }
            val id = UUID.randomUUID().toString()
            val info = linkedMapOf<String, Any?>(
                "host" to host,
                "port" to port,
                "user" to user,
                "auth" to if (keyPem != null) "key" else "password",
                "hasSecret" to password.isNotEmpty(),
                "keyId" to keyId,
            )
            conns[id] = Conn(id, info, conn)
            Json.write(linkedMapOf("id" to id, "connected" to true, "host" to host, "port" to port, "user" to user, "auth" to info["auth"], "keyId" to keyId))
        } catch (e: Exception) {
            Json.write(linkedMapOf("id" to "", "connected" to false, "error" to (e.message ?: "SSH connect failed")))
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
                    try { Thread.sleep(30) } catch (_: InterruptedException) { break }
                    val avail2 = try { input.available() } catch (_: Exception) { 0 }
                    if (avail2 <= 0) {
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
