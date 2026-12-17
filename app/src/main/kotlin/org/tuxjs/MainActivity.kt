package org.tuxjs

import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import org.tuxjs.data.ScriptRecord
import org.tuxjs.data.ScriptStore
import org.tuxjs.ui.*

class MainActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val startScript = intent?.getStringExtra(Shortcuts.EXTRA_SCRIPT)
        setContent {
            TuxedoJsTheme {
                Surface(color = MaterialTheme.colorScheme.background) {
                    Root(startScriptId = startScript)
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        // Recreate to route to shortcut target simply/safely.
        val id = intent.getStringExtra(Shortcuts.EXTRA_SCRIPT)
        if (!id.isNullOrBlank()) {
            recreate()
        }
    }
}

private sealed class Route {
    data object List : Route()
    data object Settings : Route()
    data class Edit(val id: String?) : Route()
    data class Run(val id: String, val debug: Boolean) : Route()
}

@Composable
private fun Root(startScriptId: String? = null) {
    val context = LocalContext.current
    val store = remember { ScriptStore(context) }
    var scripts by remember { mutableStateOf(store.loadScripts()) }
    var settings by remember { mutableStateOf(store.loadSettings()) }
    var route by remember { mutableStateOf<Route>(Route.List) }
    var handledShortcut by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(startScriptId, scripts, handledShortcut) {
        if (!handledShortcut && !startScriptId.isNullOrBlank()) {
            handledShortcut = true
            val rec = scripts.firstOrNull { it.id == startScriptId }
            if (rec != null) {
                route = Route.Run(rec.id, false)
            } else {
                Toast.makeText(context, "Script introuvable", Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun persistScripts(next: List<ScriptRecord>) {
        scripts = next
        store.saveScripts(next)
        store.gcScripts(next)
    }

    when (val r = route) {
        is Route.List -> ScriptsScreen(
            scripts = scripts,
            store = store,
            onAdd = { route = Route.Edit(null) },
            onRun = { rec, debug -> route = Route.Run(rec.id, debug) },
            onEdit = { rec -> route = Route.Edit(rec.id) },
            onDuplicate = { rec -> persistScripts(scripts + store.duplicateScript(rec)) },
            onDelete = { rec -> persistScripts(scripts.filterNot { it.id == rec.id }) },
            onShortcut = { rec ->
                val ok = Shortcuts.pin(context, store, rec)
                Toast.makeText(
                    context,
                    context.getString(if (ok) R.string.shortcut_requested else R.string.shortcut_failed),
                    Toast.LENGTH_LONG,
                ).show()
            },
            onSettings = { route = Route.Settings },
        )
        is Route.Settings -> SettingsScreen(
            settings = settings,
            onChange = { s -> settings = s; store.saveSettings(s) },
            onBack = { route = Route.List },
        )
        is Route.Edit -> {
            val initial = scripts.firstOrNull { it.id == r.id }
            ScriptEditScreen(
                initial = initial,
                store = store,
                onSave = { rec ->
                    val next = scripts.toMutableList()
                    val idx = next.indexOfFirst { it.id == rec.id }
                    if (idx >= 0) next[idx] = rec else next.add(rec)
                    persistScripts(next)
                    route = Route.List
                },
                onCancel = { route = Route.List },
            )
        }
        is Route.Run -> {
            val rec = scripts.firstOrNull { it.id == r.id }
            if (rec == null) { route = Route.List } else {
                RunScreen(
                    record = rec,
                    store = store,
                    debug = r.debug,
                    onClose = { route = Route.List },
                )
            }
        }
    }
}

