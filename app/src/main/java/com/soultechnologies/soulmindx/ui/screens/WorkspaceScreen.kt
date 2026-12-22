package com.soultechnologies.soulmindx.ui.screens
import com.soultechnologies.soulmindx.ui.components.LtrText
import com.soultechnologies.soulmindx.ui.i18n.tf

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Difference
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.InsertDriveFile
import androidx.compose.material.icons.filled.Preview
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.soultechnologies.soulmindx.data.WorkspaceEntry
import com.soultechnologies.soulmindx.ui.components.SafeWebPreview
import com.soultechnologies.soulmindx.ui.theme.JetBrainsMonoFontFamily
import com.soultechnologies.soulmindx.ui.viewmodel.WorkspaceViewModel
import com.soultechnologies.soulmindx.ui.i18n.t

@Composable
fun WorkspaceScreen(
    viewModel: WorkspaceViewModel,
    onAskCodeAgent: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val projects by viewModel.projects.collectAsStateWithLifecycle()
    val files by viewModel.files.collectAsStateWithLifecycle()
    val searchQuery by viewModel.searchQuery.collectAsStateWithLifecycle()
    val sizeBytes by viewModel.projectSizeBytes.collectAsStateWithLifecycle()
    val editor by viewModel.editor.collectAsStateWithLifecycle()

    var showNewFileDialog by remember { mutableStateOf(false) }
    var showNewFolderDialog by remember { mutableStateOf(false) }
    var showNewProjectDialog by remember { mutableStateOf(false) }
    var entryToDelete by remember { mutableStateOf<WorkspaceEntry?>(null) }

    if (editor.relativePath != null) {
        BackHandler { viewModel.closeEditor() }
        CodeEditorView(
            path = editor.relativePath.orEmpty(),
            content = editor.content,
            isDirty = editor.isDirty,
            isSaving = editor.isSaving,
            canUndo = editor.undoStack.isNotEmpty(),
            canRedo = editor.redoStack.isNotEmpty(),
            diffLines = editor.diffLines,
            onBack = { viewModel.closeEditor() },
            onContentChange = viewModel::updateEditorContent,
            onUndo = viewModel::undo,
            onRedo = viewModel::redo,
            onSave = viewModel::saveCurrentFile,
            onAskAgent = {
                val prompt = "Review and improve `${editor.relativePath}`:\n\n```\n${editor.content.take(3500)}\n```"
                onAskCodeAgent(prompt)
            },
            modifier = modifier
        )
        return
    }

    val filteredFiles = remember(files, searchQuery) {
        if (searchQuery.isBlank()) files
        else files.filter { it.relativePath.contains(searchQuery, ignoreCase = true) }
    }

    Column(modifier = modifier.fillMaxSize()) {
        // Header row
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = t("Workspace Files"),
                    style = MaterialTheme.typography.headlineSmall
                )
                Text(
                    text = tf("%s files • %s", files.count { !it.isDirectory }, formatBytes(sizeBytes)),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            IconButton(
                onClick = { showNewFolderDialog = true },
                modifier = Modifier.testTag("new_folder_button")
            ) {
                Icon(Icons.Default.CreateNewFolder, contentDescription = t("New folder"))
            }
            IconButton(
                onClick = { showNewFileDialog = true },
                modifier = Modifier.testTag("new_file_button")
            ) {
                Icon(Icons.Default.Add, contentDescription = t("New file"))
            }
        }

        // Projects strip
        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            items(projects, key = { it.id }) { project ->
                val selected = project.id == settings.activeProjectId
                FilterChip(
                    selected = selected,
                    onClick = { viewModel.selectProject(project) },
                    label = { Text(project.name, maxLines = 1) },
                    leadingIcon = {
                        Icon(
                            if (selected) Icons.Default.FolderOpen else Icons.Default.Folder,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                )
            }
            item {
                FilterChip(
                    selected = false,
                    onClick = { showNewProjectDialog = true },
                    label = { Text(t("New project")) },
                    leadingIcon = {
                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                    }
                )
            }
        }

        Spacer(Modifier.height(10.dp))

        OutlinedTextField(
            value = searchQuery,
            onValueChange = viewModel::updateSearch,
            placeholder = { Text(t("Search files in workspace…")) },
            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
            singleLine = true,
            shape = MaterialTheme.shapes.medium,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .testTag("workspace_search_input")
        )

        Spacer(Modifier.height(12.dp))

        if (filteredFiles.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(
                        Icons.Default.FolderOpen,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(48.dp)
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(t("No matching files"), style = MaterialTheme.typography.titleMedium)
                    Text(t("Tap + to add a file to this project."),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        } else {
            LazyColumn(
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                items(filteredFiles, key = { it.relativePath }) { entry ->
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                        shape = MaterialTheme.shapes.medium,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(MaterialTheme.shapes.medium)
                            .clickable { viewModel.openFile(entry) }
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = if (entry.isDirectory) Icons.Default.Folder
                                else if (entry.name.endsWith(".kt") || entry.name.endsWith(".html") || entry.name.endsWith(".js"))
                                    Icons.Default.Code else Icons.Default.InsertDriveFile,
                                contentDescription = null,
                                tint = if (entry.isDirectory) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(22.dp)
                            )
                            Spacer(Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = entry.relativePath,
                                    style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = if (entry.isDirectory) t("Folder") else formatBytes(entry.sizeBytes),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            IconButton(onClick = { entryToDelete = entry }) {
                                Icon(
                                    Icons.Default.DeleteOutline,
                                    contentDescription = tf("Delete %s", entry.name),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showNewFileDialog) {
        SingleNameDialog(
            title = t("New file"),
            label = t("Path (e.g. src/Helper.kt)"),
            confirmLabel = t("Create"),
            onDismiss = { showNewFileDialog = false },
            onConfirm = { name ->
                viewModel.createFile(name)
                showNewFileDialog = false
            }
        )
    }
    if (showNewFolderDialog) {
        SingleNameDialog(
            title = t("New folder"),
            label = t("Folder path"),
            confirmLabel = t("Create"),
            onDismiss = { showNewFolderDialog = false },
            onConfirm = { name ->
                viewModel.createFolder(name)
                showNewFolderDialog = false
            }
        )
    }
    if (showNewProjectDialog) {
        SingleNameDialog(
            title = t("New project"),
            label = t("Project name"),
            confirmLabel = t("Create"),
            onDismiss = { showNewProjectDialog = false },
            onConfirm = { name ->
                viewModel.createProject(name, t("Local coding workspace"))
                showNewProjectDialog = false
            }
        )
    }
    entryToDelete?.let { entry ->
        AlertDialog(
            onDismissRequest = { entryToDelete = null },
            title = { Text(tf("Delete %s?", entry.name)) },
            text = { Text(tf("This removes `%s` from the private workspace.", entry.relativePath)) },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.deleteEntry(entry)
                    entryToDelete = null
                }) { Text(t("Delete"), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { entryToDelete = null }) { Text(t("Cancel")) }
            }
        )
    }
}

@Composable
private fun CodeEditorView(
    path: String,
    content: String,
    isDirty: Boolean,
    isSaving: Boolean,
    canUndo: Boolean,
    canRedo: Boolean,
    diffLines: List<com.soultechnologies.soulmindx.data.DiffLine>,
    onBack: () -> Unit,
    onContentChange: (String) -> Unit,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    onSave: () -> Unit,
    onAskAgent: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isHtml = path.endsWith(".html", ignoreCase = true)
    var activeTab by remember { mutableIntStateOf(0) }
    val tabs = if (isHtml) listOf("Editor", "Diff", "Preview") else listOf("Editor", "Diff")

    Column(modifier = modifier.fillMaxSize()) {
        Surface(tonalElevation = 2.dp, color = MaterialTheme.colorScheme.surface) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = t("Back to files"))
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (isDirty) "$path •" else path,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = tf("%s lines", content.lines().size) + (if (isSaving) " • " + t("Saving…") else ""),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(onClick = onUndo, enabled = canUndo) {
                    Icon(Icons.AutoMirrored.Filled.Undo, contentDescription = t("Undo"))
                }
                IconButton(onClick = onRedo, enabled = canRedo) {
                    Icon(Icons.AutoMirrored.Filled.Redo, contentDescription = t("Redo"))
                }
                IconButton(onClick = onAskAgent, modifier = Modifier.testTag("ask_agent_editor_button")) {
                    Icon(Icons.Default.AutoAwesome, contentDescription = t("Ask SoulMindX"), tint = MaterialTheme.colorScheme.primary)
                }
                IconButton(onClick = onSave, enabled = isDirty && !isSaving, modifier = Modifier.testTag("save_file_button")) {
                    Icon(
                        Icons.Default.Save,
                        contentDescription = t("Save file"),
                        tint = if (isDirty) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        TabRow(selectedTabIndex = activeTab) {
            tabs.forEachIndexed { index, label ->
                Tab(
                    selected = activeTab == index,
                    onClick = { activeTab = index },
                    text = { Text(t(label)) },
                    icon = {
                        Icon(
                            when (label) {
                                "Diff" -> Icons.Default.Difference
                                "Preview" -> Icons.Default.Preview
                                else -> Icons.Default.Code
                            },
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                )
            }
        }

        when (tabs.getOrNull(activeTab)) {
            "Diff" -> {
                if (diffLines.isEmpty()) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(t("No unsaved changes to compare."),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(MaterialTheme.colorScheme.surfaceContainerLowest)
                            .padding(12.dp)
                    ) {
                        items(diffLines.size) { index ->
                            val line = diffLines[index]
                            val bg = when (line.prefix) {
                                '+' -> MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
                                '-' -> MaterialTheme.colorScheme.error.copy(alpha = 0.14f)
                                else -> Color.Transparent
                            }
                            val fg = when (line.prefix) {
                                '+' -> MaterialTheme.colorScheme.primary
                                '-' -> MaterialTheme.colorScheme.error
                                else -> MaterialTheme.colorScheme.onSurface
                            }
                            LtrText(
                                text = "${line.prefix} ${line.content}",
                                style = TextStyle(
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 12.sp
                                ),
                                color = fg,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(bg)
                                    .padding(horizontal = 8.dp, vertical = 2.dp)
                            )
                        }
                    }
                }
            }
            "Preview" -> {
                SafeWebPreview(htmlContent = content, modifier = Modifier.fillMaxSize())
            }
            else -> {
                val lines = remember(content) { content.lines().size.coerceAtLeast(1) }
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.surfaceContainerLowest)
                        .verticalScroll(rememberScrollState())
                        .padding(12.dp)
                ) {
                    Column(
                        modifier = Modifier
                            .padding(end = 10.dp),
                        horizontalAlignment = Alignment.End
                    ) {
                        for (i in 1..lines) {
                            Text(
                                text = i.toString(),
                                style = TextStyle(
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 13.sp,
                                    lineHeight = 20.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f)
                                )
                            )
                        }
                    }
                    BasicTextField(
                        value = content,
                        onValueChange = onContentChange,
                        textStyle = TextStyle(
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 13.sp,
                            lineHeight = 20.sp,
                            color = MaterialTheme.colorScheme.onSurface
                        ),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .testTag("code_editor_field")
                    )
                }
            }
        }
    }
}

@Composable
private fun SingleNameDialog(
    title: String,
    label: String,
    confirmLabel: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var value by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = value,
                onValueChange = { value = it },
                label = { Text(label) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(value) },
                enabled = value.isNotBlank()
            ) { Text(confirmLabel) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(t("Cancel")) }
        }
    )
}

private fun formatBytes(bytes: Long): String = when {
    bytes < 1024L -> "$bytes B"
    bytes < 1024L * 1024L -> "${bytes / 1024L} KB"
    else -> String.format("%.1f MB", bytes / (1024f * 1024f))
}
