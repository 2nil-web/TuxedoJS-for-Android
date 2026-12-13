package org.tuxjs.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import org.tuxjs.core.*
import org.tuxjs.engine.JsEngine
import org.tuxjs.data.ScriptRecord

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RunScreen(
    record: ScriptRecord,
    store: org.tuxjs.data.ScriptStore,
    debug: Boolean,
    onClose: () -> Unit,
) {
    val uiStore = remember { UiStore(json5 = store.loadSettings().json5) }
    var version by remember { mutableLongStateOf(0L) }
    val console = remember { mutableStateListOf<String>() }
    var showDebug by remember { mutableStateOf(debug) }
    var jsCommand by remember { mutableStateOf("") }
    var started by remember { mutableStateOf(false) }
    var loadError by remember { mutableStateOf<String?>(null) }

    val engine = remember {
        JsEngine(
            record = record,
            store = store,
            ui = uiStore,
            onUiChanged = { version = uiStore.version },
            onConsole = { level, msg -> console.add("[$level] $msg"); if (console.size > 500) console.removeAt(0) },
            onExited = { /* keep screen */ },
        )
    }

    DisposableEffect(record.id) {
        onDispose { engine.close() }
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val w = maxWidth.value.toInt()
        val h = maxHeight.value.toInt()
        LaunchedEffect(record.id, w, h) {
            uiStore.json5 = store.loadSettings().json5
            uiStore.setViewport(w, h)
            if (!started) {
                started = true
                try {
                    val source = store.readScript(record.scriptPath)
                    engine.start(source, record.scriptPath.substringAfterLast('/').substringAfterLast('\\'), w, h, "fr", store.loadSettings().json5)
                } catch (e: Exception) {
                    loadError = e.message ?: e.toString()
                }
            } else {
                engine.setViewport(w, h, "fr", store.loadSettings().json5)
            }
        }

        BackHandler { onClose() }

        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text(record.displayName()) },
                    navigationIcon = { TextButton(onClick = onClose) { Text("Retour") } },
                    actions = {
                        TextButton(onClick = { showDebug = !showDebug }) { Text(if (showDebug) "Normal" else "Debug") }
                        TextButton(onClick = {
                            console.clear()
                            uiStore.clearAll(); version = uiStore.version
                            try {
                                val source = store.readScript(record.scriptPath)
                                engine.close()
                            } catch (_: Exception) {}
                        }) { Text("Relancer") }
                    }
                )
            }
        ) { pad ->
            Column(Modifier.padding(pad).fillMaxSize()) {
                if (loadError != null) {
                    Text(loadError!!, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(16.dp))
                }
                val screens = uiStore.screensSnapshot()
                // observe version
                val _v = version
                if (screens.isEmpty() && loadError == null) {
                    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        Text("Aucun écran rendu. Le script doit appeler tux.render(...).", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                } else {
                    LazyColumn(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (screen in screens) {
                            item(key = "title-${screen.id}") {
                                if (!screen.title.isNullOrBlank()) {
                                    Text(screen.title!!, style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(top = 8.dp))
                                }
                            }
                            itemsIndexed(screen.widgets, key = { i, w -> "${screen.id}-$i-${widgetId(w) ?: w.hashCode()}" }) { _, w ->
                                RenderWidget(screen, w, uiStore, engine)
                            }
                        }
                        item { Spacer(Modifier.height(24.dp)) }
                    }
                }

                if (showDebug) {
                    HorizontalDivider()
                    Text("Console debug", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp))
                    LazyColumn(Modifier.height(160.dp).fillMaxWidth().padding(horizontal = 12.dp)) {
                        itemsIndexed(console) { _, line -> Text(line, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace) }
                    }
                    Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(jsCommand, { jsCommand = it }, modifier = Modifier.weight(1f), label = { Text("Commande JS") }, singleLine = true)
                        Spacer(Modifier.width(8.dp))
                        Button(onClick = { val cmd = jsCommand; jsCommand = ""; console.add("> $cmd"); engine.evalJs(cmd) }) { Text("Exécuter") }
                    }
                }
            }
        }
    }
}

@Composable
private fun RenderWidget(screen: Screen, w: Widget, store: UiStore, engine: JsEngine) {
    when (w) {
        is TextW -> {
            val style = when (w.style) {
                "title" -> MaterialTheme.typography.headlineSmall
                "subtitle" -> MaterialTheme.typography.titleMedium
                "muted", "caption" -> MaterialTheme.typography.bodySmall
                else -> MaterialTheme.typography.bodyMedium
            }
            val color = if (w.style == "muted" || w.style == "caption") MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface
            Text(w.text, style = style, color = color)
        }
        is DividerW -> HorizontalDivider()
        is ButtonW -> {
            val onClick = { engine.dispatchClick(screen.id, w.id) }
            when (w.style) {
                "outline", "secondary" -> OutlinedButton(onClick = onClick, modifier = Modifier.fillMaxWidth()) { Text(w.label) }
                "text", "link" -> TextButton(onClick = onClick) { Text(w.label) }
                "danger" -> Button(onClick = onClick, colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error), modifier = Modifier.fillMaxWidth()) { Text(w.label) }
                else -> Button(onClick = onClick, modifier = Modifier.fillMaxWidth()) { Text(w.label) }
            }
        }
        is InputW -> {
            val key = Responses.valueKey(screen.id, w.id)
            var value by remember(screen.id, w.id, key) { mutableStateOf((store.values(screen.id)[w.id]?.toString() ?: w.default)) }
            val fieldModifier = resolveInputWidth(w.width)
            OutlinedTextField(
                value = value,
                onValueChange = { value = it; engine.dispatchValue(screen.id, w.id, it, false) },
                label = { Text(w.label.ifBlank { w.id }) },
                placeholder = { if (w.placeholder.isNotBlank()) Text(w.placeholder) },
                singleLine = true,
                modifier = fieldModifier,
                visualTransformation = if (w.secret) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
                keyboardOptions = if (w.numeric) KeyboardOptions(keyboardType = KeyboardType.Number) else KeyboardOptions.Default,
            )
        }
        is CheckboxW -> {
            val checked = (store.values(screen.id)[w.id] as? Boolean) ?: w.default
            var state by remember(screen.id, w.id, checked) { mutableStateOf(checked) }
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Checkbox(checked = state, onCheckedChange = { state = it; engine.dispatchValue(screen.id, w.id, it.toString(), true) })
                Text(w.label)
            }
        }
        is SelectW -> {
            val opts = w.options
            val current = (store.values(screen.id)[w.id]?.toString() ?: w.effectiveDefault())
            var expanded by remember { mutableStateOf(false) }
            var selected by remember(screen.id, w.id, current) { mutableStateOf(current) }
            val selectedLabel = opts.firstOrNull { it.value == selected }?.label ?: selected
            Column {
                if (w.label.isNotBlank()) Text(w.label, style = MaterialTheme.typography.labelMedium)
                Box {
                    OutlinedButton(onClick = { expanded = true }, modifier = Modifier.fillMaxWidth()) { Text(selectedLabel.ifBlank { "(select)" }) }
                    DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                        for (o in opts) {
                            DropdownMenuItem(text = { Text(o.label) }, onClick = {
                                expanded = false
                                selected = o.value
                                engine.dispatchValue(screen.id, w.id, o.value, true)
                            })
                        }
                    }
                }
            }
        }
        is TableW -> {
            Column(Modifier.fillMaxWidth()) {
                if (w.columns.isNotEmpty()) {
                    Row(Modifier.fillMaxWidth()) {
                        for (c in w.columns) Text(c, modifier = Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
                    }
                    HorizontalDivider()
                }
                for (row in w.rows) {
                    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                        val cols = if (w.columns.isEmpty()) row.size.coerceAtLeast(1) else w.columns.size
                        for (i in 0 until cols) {
                            Text(row.getOrNull(i) ?: "", modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }
        is KvW -> {
            Column(Modifier.fillMaxWidth()) {
                for ((k,v) in w.items) {
                    Row(Modifier.fillMaxWidth()) {
                        Text(k, modifier = Modifier.weight(1f), style = MaterialTheme.typography.labelMedium)
                        Text(v, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }
        is ProgressW -> {
            Column(Modifier.fillMaxWidth()) {
                if (w.label.isNotBlank()) Text(w.label)
                val f = w.fraction
                if (f == null) LinearProgressIndicator(modifier = Modifier.fillMaxWidth()) else LinearProgressIndicator(progress = { f }, modifier = Modifier.fillMaxWidth())
                if (w.text.isNotBlank()) Text(w.text, style = MaterialTheme.typography.bodySmall)
            }
        }
        is ContainerW -> {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for (child in w.children) RenderWidget(screen, child, store, engine)
            }
        }
        is ImageW -> {
            Text("[image ${w.alt.ifBlank { w.src.take(40) }}]", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        is UnknownW -> {
            Text("[widget non supporté: ${w.type}]", color = MaterialTheme.colorScheme.error)
        }
    }
}



@Composable
private fun resolveInputWidth(spec: String?): Modifier {
    val s = spec?.trim()?.lowercase().orEmpty()
    if (s.isEmpty()) return Modifier.fillMaxWidth()
    val density = androidx.compose.ui.platform.LocalDensity.current
    val textStyle = androidx.compose.material3.LocalTextStyle.current
    val measurer = androidx.compose.ui.text.rememberTextMeasurer()
    return when {
        s.endsWith("%") -> {
            val frac = s.dropLast(1).toDoubleOrNull()?.div(100.0)?.coerceIn(0.0, 1.0) ?: return Modifier.fillMaxWidth()
            Modifier.fillMaxWidth(frac.toFloat())
        }
        s.endsWith("ch") -> {
            val n = s.dropLast(2).toDoubleOrNull() ?: return Modifier.fillMaxWidth()
            val px = measurer.measure("0", style = textStyle).size.width * n.toFloat()
            val dp = with(density) { px.toDp() } + 24.dp
            Modifier.width(dp)
        }
        s.endsWith("px") -> {
            val n = s.dropLast(2).toDoubleOrNull() ?: return Modifier.fillMaxWidth()
            val dp = with(density) { n.toFloat().toDp() }
            Modifier.width(dp)
        }
        s.endsWith("dp") -> {
            val n = s.dropLast(2).toDoubleOrNull() ?: return Modifier.fillMaxWidth()
            Modifier.width(n.dp)
        }
        else -> {
            val n = s.toDoubleOrNull() ?: return Modifier.fillMaxWidth()
            val dp = with(density) { n.toFloat().toDp() } // nombre nu = px
            Modifier.width(dp)
        }
    }
}

