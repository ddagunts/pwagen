/*
 * Copyright (C) 2026 pwagen contributors
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, version 3.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package dev.pwagen.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.pwagen.app.ui.GeneratorUiState
import dev.pwagen.app.ui.GeneratorViewModel
import dev.pwagen.app.ui.PwagenTheme
import dev.pwagen.app.ui.AppListScreen
import dev.pwagen.app.ui.EditorScreen

class GeneratorActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            PwagenTheme {
                PwagenApp()
            }
        }
    }
}

/** Which screen is showing. Two screens do not justify a navigation library. */
/** Stands for "a web app not yet saved" where a package name would go. */
private const val NEW_APP = ""

@Composable
private fun PwagenApp(viewModel: GeneratorViewModel = viewModel()) {
    val state: GeneratorUiState by viewModel.state.collectAsStateWithLifecycle()
    val pickedIcon: ByteArray? by viewModel.pickedIcon.collectAsStateWithLifecycle()

    // Which screen is showing, as a plain string so it survives the activity
    // being recreated: null for the list, NEW_APP for a new web app, otherwise
    // the package name being edited. The entry itself is looked up afresh, so
    // nothing here can go stale against what is on disk.
    var editing: String? by rememberSaveable { mutableStateOf(null) }

    val pickIcon = rememberLauncherForActivityResult(
        ActivityResultContracts.GetContent(),
    ) { uri -> uri?.let(viewModel::pickIcon) }

    val exportBackup = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip"),
    ) { uri -> uri?.let(viewModel::exportBackup) }

    // Which web app the file picker was opened for. The picker only hands back
    // a destination, so the subject has to be remembered across the round trip
    // — which can include this activity being recreated underneath the picker.
    var exportingApp: String? by rememberSaveable { mutableStateOf(null) }

    val exportApp = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip"),
    ) { uri ->
        val config = state.entries.firstOrNull { it.config.packageName == exportingApp }?.config
        if (uri != null && config != null) viewModel.exportApp(uri, config)
        exportingApp = null
    }

    val importBackup = rememberLauncherForActivityResult(
        ActivityResultContracts.GetContent(),
    ) { uri -> uri?.let(viewModel::importBackup) }

    fun startEditing(packageName: String) {
        viewModel.clearPickedIcon()
        editing = packageName
    }

    val current = editing
    if (current == null) {
        AppListScreen(
            state = state,
            onAdd = { startEditing(NEW_APP) },
            onEdit = { entry -> startEditing(entry.config.packageName) },
            onGenerate = viewModel::generateAndInstall,
            onExportApp = { entry ->
                exportingApp = entry.config.packageName
                exportApp.launch("${entry.config.packageName}.pwagen.zip")
            },
            onExportBackup = { exportBackup.launch("pwagen-backup.zip") },
            onImportBackup = { importBackup.launch("application/zip") },
            onMessageShown = viewModel::dismissMessage,
        )
        return
    }

    val entry = state.entries.firstOrNull { it.config.packageName == current }
    if (current != NEW_APP && entry == null) {
        // Still loading after the process was recreated: wait rather than
        // open an empty "Add" form in its place. Once loaded, a missing entry
        // has been removed, and the list is the only sensible place to be.
        LaunchedEffect(state.loaded) {
            if (state.loaded) editing = null
        }
        return
    }

    val close = { editing = null }

    // Without this, system Back would skip the list and leave the app, taking
    // any unsaved edits with it.
    BackHandler(onBack = close)

    EditorScreen(
        initial = entry,
        derivePackageName = viewModel::derivePackageName,
        onPickIcon = { pickIcon.launch("image/*") },
        pickedIcon = pickedIcon,
        onSave = { config, icon ->
            viewModel.save(config, icon)
            close()
        },
        onDelete = entry?.let {
            {
                viewModel.forget(it.config.packageName)
                close()
            }
        },
        onBack = close,
    )
}
