package org.tuxjs.engine

import android.os.Handler
import android.os.HandlerThread
import org.tuxjs.core.*
import org.tuxjs.data.ScriptRecord
import org.tuxjs.net.NetworkBridge
import org.tuxjs.net.WolBridge
import org.tuxjs.ssh.SshBridge
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean

class JsEngine(
    private val record: ScriptRecord,
    private val store: org.tuxjs.data.ScriptStore,
    private val ui: UiStore,
    private val onUiChanged: () -> Unit,
    private val onConsole: (String, String) -> Unit,
    private val onClearConsole: () -> Unit,
    private val onEvalError: (String) -> Unit,
    private val onExited: () -> Unit,
) : UiStore.Runner {
    companion object {
        init { System.loadLibrary("tuxjs") }

        /**
         * Permissions effectives : celles du magasin (interface) si definies,
         * sinon l'en-tete `// tuxedo:permissions [...]` du script.
         */
        private fun effectivePermissions(source: String, stored: List<String>): List<String> {
            if (stored.isNotEmpty()) return stored
            var scanned = 0
            for (line in source.lineSequence()) {
                if (scanned++ >= 8) break
                val marker = line.indexOf("tuxedo:permissions")
                if (marker < 0) continue
                val left = line.indexOf('[', marker)
                val right = line.lastIndexOf(']')
                if (left < 0 || right <= left) break
                return try {
                    @Suppress("UNCHECKED_CAST")
                    (Json.parse(line.substring(left, right + 1)) as? List<*>)
                        ?.mapNotNull { it as? String } ?: emptyList()
                } catch (_: Exception) {
                    emptyList()
                }
            }
            return emptyList()
        }
    }

    private val thread = HandlerThread("TuxedoJS-${record.id}").apply { start() }
    private val handler = Handler(thread.looper)
    @Volatile private var native: Long = 0
    private val closed = AtomicBoolean(false)
    val ssh = SshBridge(store)

    fun start(source: String, filename: String, width: Int, height: Int, language: String, json5: Boolean) {
        handler.post {
            native = nativeCreate()
            if (native == 0L) { onConsole("error", "Failed to create QuickJS runtime"); return@post }
            ui.runner = this
            nativeSetPlatform(native, width, height, language, json5)
            nativeSetPermissions(native, Json.write(effectivePermissions(source, record.permissions)))
            val err = nativeEval(native, source, filename)
            if (err != null) {
                onConsole("error", err)
                onEvalError(err)
            }
            pumpLoop()
        }
    }

    fun dispatchClick(screenId: String, widgetId: String) = post { ui.click(screenId, widgetId) }
    fun dispatchValue(screenId: String, widgetId: String, value: String, commit: Boolean) = post { ui.setValue(screenId, widgetId, value, commit) }
    fun dispatchFocus(screenId: String, widgetId: String, focused: Boolean) = post { ui.focus(screenId, widgetId, focused) }

    fun setViewport(width: Int, height: Int, language: String, json5: Boolean) = post {
        if (native == 0L) return@post
        nativeSetPlatform(native, width, height, language, json5)
        ui.setViewport(width, height)
        onUiChanged()
    }

    fun evalJs(code: String) = post {
        if (native == 0L) return@post
        val err = nativeEval(native, code, "<debug>")
        if (err != null) onConsole("error", err)
    }

    fun requestExit() = post {
        if (native != 0L) nativeEval(native, "tux.exit()", "<exit>")
    }

    fun close() {
        if (!closed.compareAndSet(false, true)) return
        // Unblock any pending synchronous SSH/native bridge calls so the engine thread can unwind.
        try { ssh.closeAll() } catch (_: Throwable) {}
        handler.post {
            try {
                if (native != 0L) {
                    nativeDestroy(native)
                    native = 0L
                }
            } catch (_: Throwable) {
            } finally {
                try { ssh.closeAll() } catch (_: Throwable) {}
                try { thread.quitSafely() } catch (_: Throwable) {}
            }
        }
    }

    private fun post(block: () -> Unit) {
        if (closed.get()) return
        handler.post {
            if (closed.get() || native == 0L) return@post
            try { block() } catch (t: Throwable) { onConsole("error", t.message ?: t.toString()) }
        }
    }

    private fun pumpLoop() {
        if (closed.get() || native == 0L) return
        try {
            nativePump(native)
            if (ui.consumeDirty()) onUiChanged()
            if (!closed.get() && native != 0L && nativeIsExitRequested(native)) {
                onConsole("info", "Script exited")
                onExited()
                return
            }
        } catch (t: Throwable) {
            if (!closed.get()) onConsole("error", t.message ?: t.toString())
        }
        if (!closed.get()) handler.postDelayed({ pumpLoop() }, 16)
    }

    // ---- UiStore.Runner (called on engine thread) ----
    override fun run(handler: org.tuxjs.core.Handler, screenId: String, event: Map<String, Any?>, values: Map<String, Any?>, state: MutableMap<String, Any?>): UiStore.RunResult {
        if (native == 0L) return UiStore.RunResult()
        val handlerJson = Json.write(linkedMapOf("match" to handler.match, "lang" to handler.lang, "code" to handler.code, "call" to handler.call))
        val eventJson = Json.write(event)
        val valuesJson = Json.write(values)
        nativeDispatch(native, screenId, handlerJson, eventJson, valuesJson)
        // state may have been mutated by JS via ctx.update/setWidget etc; we don't have direct state return channel.
        // keep state as-is; JS should call tux.update/setWidget.
        return UiStore.RunResult()
    }

    override fun log(level: String, message: String) { onConsole(level, message) }
    override fun emit(name: String, data: Any?) { onConsole("info", "emit $name: ${Json.write(data)}") }
    override fun script(data: String) { evalJs(data) }
    override fun error(message: String) { onConsole("error", message) }

    // ---- callbacks from JNI (engine thread) ----
    @Suppress("unused")
    fun onLog(level: String, message: String) { onConsole(level, message) }

    @Suppress("unused")
    fun onRender(json: String): String { return ui.applyJson(json) ?: "" }

    @Suppress("unused")
    fun onUpdate(screenId: String, patchJson: String): String {
        return try {
            @Suppress("UNCHECKED_CAST")
            val patch = Json.parse(patchJson) as? Map<String, Any?> ?: return "patch must be object"
            ui.update(screenId, patch) ?: ""
        } catch (e: Exception) { e.message ?: "error" }
    }

    @Suppress("unused")
    fun onSetWidget(screenId: String, widgetId: String, patchJson: String): String {
        return try {
            @Suppress("UNCHECKED_CAST")
            val patch = Json.parse(patchJson) as? Map<String, Any?> ?: return "patch must be object"
            ui.setWidget(screenId, widgetId, patch) ?: ""
        } catch (e: Exception) { e.message ?: "error" }
    }

    @Suppress("unused")
    fun onRenderScreen(screenId: String) { ui.render(screenId); onUiChanged() }

    @Suppress("unused")
    fun onClear(screenId: String) { if (screenId.isBlank()) onClearConsole() else ui.clear(screenId); onUiChanged() }

    /** console.clear(), tux.clearLog() et tux.clear() sans argument. */
    @Suppress("unused")
    fun onClearLog() { onClearConsole() }

    @Suppress("unused")
    fun onScreens(): String = Json.write(ui.screenIds())

    @Suppress("unused")
    fun onValues(screenId: String): String = Json.write(if (screenId.isBlank()) ui.allValues() else ui.values(screenId))

    @Suppress("unused")
    fun onEmit(name: String, dataJson: String) {
        val data = try { Json.parse(dataJson) } catch (_: Exception) { dataJson }
        onConsole("info", "event $name: ${Json.write(data)}")
    }

    @Suppress("unused")
    fun onExit(reason: String) { onConsole("info", "exit${if (reason.isBlank()) "" else ": $reason"}") }

    // ---- SSH bridge called synchronously from JNI on engine thread ----
    @Suppress("unused") fun sshKeysJson(): String = ssh.keysJson()
    @Suppress("unused") fun sshConnect(optionsJson: String): String = ssh.connect(optionsJson)
    @Suppress("unused") fun sshExec(connId: String, command: String, optionsJson: String): String = ssh.exec(connId, command, optionsJson)
    @Suppress("unused") fun sshShellOpen(connId: String, optionsJson: String): String = ssh.openShell(connId, optionsJson)
    @Suppress("unused") fun sshClose(connId: String) = ssh.close(connId)
    @Suppress("unused") fun sshShellWrite(shellId: String, text: String) = ssh.shellWrite(shellId, text)
    @Suppress("unused") fun sshShellResize(shellId: String, cols: String, rows: String) = ssh.shellResize(shellId, cols.toIntOrNull() ?: 80, rows.toIntOrNull() ?: 24)
    @Suppress("unused") fun sshShellClose(shellId: String) = ssh.shellClose(shellId)

    // ---- Wake-on-LAN / interfaces bridge called synchronously from JNI on engine thread ----
    @Suppress("unused") fun wolSend(mac: String, optionsJson: String): String = WolBridge.send(mac, optionsJson)
    @Suppress("unused") fun netInterfacesJson(): String = NetworkBridge.interfacesJson()

    private external fun nativeCreate(): Long
    private external fun nativeDestroy(ptr: Long)
    private external fun nativeEval(ptr: Long, source: String, filename: String): String?
    private external fun nativePump(ptr: Long)
    private external fun nativeSetPlatform(ptr: Long, w: Int, h: Int, lang: String, json5: Boolean)
    private external fun nativeSetPermissions(ptr: Long, permissionsJson: String)
    private external fun nativeDispatch(ptr: Long, screenId: String, handlerJson: String, eventJson: String, valuesJson: String)
    private external fun nativeIsExitRequested(ptr: Long): Boolean
}

