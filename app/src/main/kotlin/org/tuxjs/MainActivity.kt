package org.tuxjs

import android.os.Bundle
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
        setContent {
            TuxedoJsTheme {
                Surface(color = MaterialTheme.colorScheme.background) {
                    Root()
                }
            }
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
private fun Root() {
    val context = LocalContext.current
    val store = remember { ScriptStore(context) }
    var scripts by remember { mutableStateOf(store.loadScripts()) }
    var settings by remember { mutableStateOf(store.loadSettings()) }
    var route by remember { mutableStateOf<Route>(Route.List) }

    fun persistScripts(next: List<ScriptRecord>) {
        scripts = next
        store.saveScripts(next)
        store.gcScripts(next)
    }

    when (val r = route) {
        is Route.List -> ScriptsScreen(
            scripts = scripts,
            onAdd = { route = Route.Edit(null) },
            onRun = { rec, debug -> route = Route.Run(rec.id, debug) },
            onEdit = { rec -> route = Route.Edit(rec.id) },
            onDuplicate = { rec -> persistScripts(scripts + store.duplicateScript(rec)) },
            onDelete = { rec -> persistScripts(scripts.filterNot { it.id == rec.id }) },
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
