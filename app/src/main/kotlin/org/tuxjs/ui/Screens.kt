package org.tuxjs.ui

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import org.tuxjs.R
import org.tuxjs.core.*
import org.tuxjs.data.*

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun ScriptsScreen(
    scripts: List<ScriptRecord>,
    onAdd: () -> Unit,
    onRun: (ScriptRecord, Boolean) -> Unit,
    onEdit: (ScriptRecord) -> Unit,
    onDuplicate: (ScriptRecord) -> Unit,
    onDelete: (ScriptRecord) -> Unit,
    onShortcut: (ScriptRecord) -> Unit,
    onSettings: () -> Unit,
) {
    var menuFor by remember { mutableStateOf<ScriptRecord?>(null) }
    var confirmDelete by remember { mutableStateOf<ScriptRecord?>(null) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.scripts_title)) },
                actions = { TextButton(onClick = onSettings) { Text(stringResource(R.string.action_settings)) } }
            )
        },
        floatingActionButton = { FloatingActionButton(onClick = onAdd) { Text("+") } }
    ) { pad ->
        if (scripts.isEmpty()) {
            Column(Modifier.padding(pad).fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center) {
                Text(stringResource(R.string.scripts_empty_title), style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(8.dp))
                Text(stringResource(R.string.scripts_empty_hint), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            LazyColumn(Modifier.padding(pad).fillMaxSize(), contentPadding = PaddingValues(bottom = 88.dp)) {
                items(scripts, key = { it.id }) { s ->
                    ListItem(
                        headlineContent = { Text(s.displayName(), fontWeight = FontWeight.SemiBold) },
                        supportingContent = {
                            val sub = listOfNotNull(s.scriptPath.substringAfterLast('/').substringAfterLast('\\').ifBlank { null }, s.startupFunction.ifBlank { null }).joinToString(" ? ")
                            if (sub.isNotBlank()) Text(sub, maxLines = 1)
                        },
                        trailingContent = {
                            Box {
                                TextButton(onClick = { menuFor = s }) { Text("\u22EE") }
                                ScriptMenu(
                                    expanded = menuFor?.id == s.id,
                                    onDismiss = { menuFor = null },
                                    onRun = { menuFor = null; onRun(s, false) },
                                    onDebug = { menuFor = null; onRun(s, true) },
                                    onEdit = { menuFor = null; onEdit(s) },
                                    onDuplicate = { menuFor = null; onDuplicate(s) },
                                    onShortcut = { menuFor = null; onShortcut(s) },
                                    onDelete = { menuFor = null; confirmDelete = s },
                                )
                            }
                        },
                        modifier = Modifier.combinedClickable(
                            onClick = { onRun(s, false) },
                            onLongClick = { menuFor = s },
                        )
                    )
                    HorizontalDivider()
                }
            }
        }
    }

    val del = confirmDelete
    if (del != null) {
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text(stringResource(R.string.script_delete_confirm)) },
            text = { Text(stringResource(R.string.script_delete_message, del.displayName())) },
            confirmButton = { TextButton(onClick = { confirmDelete = null; onDelete(del) }) { Text(stringResource(R.string.action_delete), color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text(stringResource(R.string.action_cancel)) } }
        )
    }
}

@Composable
private fun ScriptMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    onRun: () -> Unit,
    onDebug: () -> Unit,
    onEdit: () -> Unit,
    onDuplicate: () -> Unit,
    onShortcut: () -> Unit,
    onDelete: () -> Unit,
) {
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        DropdownMenuItem(text = { Text(stringResource(R.string.action_run)) }, onClick = onRun)
        DropdownMenuItem(text = { Text(stringResource(R.string.action_debug)) }, onClick = onDebug)
        DropdownMenuItem(text = { Text(stringResource(R.string.action_edit)) }, onClick = onEdit)
        DropdownMenuItem(text = { Text(stringResource(R.string.action_duplicate)) }, onClick = onDuplicate)
        DropdownMenuItem(text = { Text(stringResource(R.string.action_create_shortcut)) }, onClick = onShortcut)
        HorizontalDivider()
        DropdownMenuItem(text = { Text(stringResource(R.string.action_delete), color = MaterialTheme.colorScheme.error) }, onClick = onDelete)
    }
}
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScriptEditScreen(
    initial: ScriptRecord?,
    store: ScriptStore,
    onSave: (ScriptRecord) -> Unit,
    onCancel: () -> Unit,
) {
    BackHandler(onBack = onCancel)
    var name by remember { mutableStateOf(initial?.name ?: "") }
    var scriptPath by remember { mutableStateOf(initial?.scriptPath ?: "") }
    var startup by remember { mutableStateOf(initial?.startupFunction ?: "") }
    var keyFile by remember { mutableStateOf(initial?.keyFile) }
    var keyLabel by remember { mutableStateOf(initial?.keyLabel) }
    var perms by remember { mutableStateOf(initial?.permissions?.toSet() ?: emptySet()) }
    var err by remember { mutableStateOf<String?>(null) }
    val ctx = LocalContext.current

    val pickScript = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            try { scriptPath = store.importScript(uri) } catch (e: Exception) { err = e.message }
        }
    }
    var pendingKey by remember { mutableStateOf<org.tuxjs.data.ScriptStore.KeyImportCheck?>(null) }
    var pendingKeyName by remember { mutableStateOf("") }

    val pickKey = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            try {
                val chk = store.checkKeyImport(uri)
                when {
                    chk.exists && chk.sameContent -> {
                        pendingKey = chk
                        pendingKeyName = chk.baseName
                    }
                    chk.exists && !chk.sameContent -> {
                        pendingKey = chk
                        pendingKeyName = chk.suggestedName
                    }
                    else -> {
                        val (f, label) = store.commitKeyImport(chk, chk.baseName, reuseExisting = false)
                        keyFile = f; keyLabel = label
                    }
                }
            } catch (e: Exception) { err = e.message }
        }
    }

    if (pendingKey != null) {
        val chk = pendingKey!!
        AlertDialog(
            onDismissRequest = { pendingKey = null },
            title = { Text(stringResource(R.string.script_key)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (chk.sameContent) {
                        Text("Une clÃƒÂ© nommÃƒÂ©e \"\" existe dÃƒÂ©jÃƒÂ  dans le keystore avec le mÃƒÂªme contenu.")
                        Text("RÃƒÂ©utiliser la clÃƒÂ© dÃƒÂ©jÃƒÂ  prÃƒÂ©sente ? (Annuler pour revenir et importer une autre clÃƒÂ©.)")
                    } else {
                        Text("Une clÃƒÂ© nommÃƒÂ©e \"\" existe dÃƒÂ©jÃƒÂ  dans le keystore mais son contenu est diffÃƒÂ©rent.")
                        Text("Importer sous un nouveau nom :")
                        OutlinedTextField(pendingKeyName, { pendingKeyName = it }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    try {
                        val (f, label) = if (chk.sameContent) {
                            store.commitKeyImport(chk, chk.baseName, reuseExisting = true)
                        } else {
                            store.commitKeyImport(chk, pendingKeyName, reuseExisting = false)
                        }
                        keyFile = f; keyLabel = label
                        pendingKey = null
                    } catch (e: Exception) { err = e.message; pendingKey = null }
                }) { Text(if (chk.sameContent) "RÃƒÂ©utiliser" else stringResource(R.string.action_save)) }
            },
            dismissButton = {
                TextButton(onClick = { pendingKey = null }) { Text(stringResource(R.string.action_cancel)) }
            }
        )
    }

    Scaffold(topBar = {
        TopAppBar(
            title = { Text(if (initial == null) stringResource(R.string.action_add) else stringResource(R.string.action_edit)) },
            navigationIcon = { TextButton(onClick = onCancel) { Text(stringResource(R.string.action_back)) } },
            actions = {
                TextButton(onClick = {
                    val n = name.trim()
                    if (n.isBlank()) { err = ctx.getString(R.string.err_name_required); return@TextButton }
                    if (scriptPath.isBlank()) { err = ctx.getString(R.string.err_path_required); return@TextButton }
                    onSave((initial ?: ScriptRecord()).copy(name = n, scriptPath = scriptPath, startupFunction = startup.trim(), keyFile = keyFile, keyLabel = keyLabel, permissions = perms.toList().sorted()))
                }) { Text(stringResource(R.string.action_save)) }
            }
        )
    }) { pad ->
        Column(Modifier.padding(pad).imePadding().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedTextField(name, { name = it }, label = { Text(stringResource(R.string.script_name)) }, modifier = Modifier.fillMaxWidth(), singleLine = true)
            OutlinedTextField(scriptPath, { scriptPath = it }, label = { Text(stringResource(R.string.script_path)) }, modifier = Modifier.fillMaxWidth(), singleLine = true, readOnly = true)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { pickScript.launch(arrayOf("text/*", "application/javascript", "application/octet-stream", "*/*")) }) { Text(stringResource(R.string.script_browse)) }
            }
            OutlinedTextField(startup, { startup = it }, label = { Text(stringResource(R.string.script_startup)) }, modifier = Modifier.fillMaxWidth(), singleLine = true)
            Text(stringResource(R.string.script_key), style = MaterialTheme.typography.titleSmall)
            Text(keyLabel ?: stringResource(R.string.script_key_none), color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { pickKey.launch(arrayOf("*/*")) }) { Text(stringResource(R.string.script_key_import)) }
                if (keyFile != null) OutlinedButton(onClick = { keyFile = null; keyLabel = null }) { Text(stringResource(R.string.action_delete)) }
            }
            Text(stringResource(R.string.script_permissions), style = MaterialTheme.typography.titleSmall)
            for (p in KnownPermissions.all) {
                Row(Modifier.fillMaxWidth().clickable { perms = if (p in perms) perms - p else perms + p }, verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = p in perms, onCheckedChange = { checked -> perms = if (checked) perms + p else perms - p })
                    Text(p)
                }
            }
            err?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    settings: AppSettings,
    onChange: (AppSettings) -> Unit,
    onBack: () -> Unit,
) {
    BackHandler(onBack = onBack)
    Scaffold(topBar = {
        TopAppBar(title = { Text(stringResource(R.string.settings_title)) }, navigationIcon = { TextButton(onClick = onBack) { Text(stringResource(R.string.action_back)) } })
    }) { pad ->
        Column(Modifier.padding(pad).verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text(stringResource(R.string.settings_language), style = MaterialTheme.typography.titleMedium)
            val langs = listOf("system" to R.string.lang_system, "en" to R.string.lang_en, "fr" to R.string.lang_fr, "es" to R.string.lang_es)
            for ((code, label) in langs) {
                Row(Modifier.fillMaxWidth().clickable { onChange(settings.copy(language = code)) }, verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = settings.language == code, onClick = { onChange(settings.copy(language = code)) })
                    Text(stringResource(label))
                }
            }
            HorizontalDivider()
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.settings_json5))
                    Text(stringResource(R.string.settings_json5_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(checked = settings.json5, onCheckedChange = { onChange(settings.copy(json5 = it)) })
            }
            HorizontalDivider()
            Text(stringResource(R.string.settings_about), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

