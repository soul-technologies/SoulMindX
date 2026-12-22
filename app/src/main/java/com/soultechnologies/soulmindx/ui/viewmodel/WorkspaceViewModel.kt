package com.soultechnologies.soulmindx.ui.viewmodel
import com.soultechnologies.soulmindx.ui.i18n.tf
import com.soultechnologies.soulmindx.ui.i18n.t

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.soultechnologies.soulmindx.AppContainer
import com.soultechnologies.soulmindx.data.DiffLine
import com.soultechnologies.soulmindx.data.WorkspaceEntry
import com.soultechnologies.soulmindx.data.db.ProjectEntity
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class EditorState(
    val relativePath: String? = null,
    val originalContent: String = "",
    val content: String = "",
    val undoStack: List<String> = emptyList(),
    val redoStack: List<String> = emptyList(),
    val isDirty: Boolean = false,
    val isSaving: Boolean = false,
    val diffLines: List<DiffLine> = emptyList()
)

class WorkspaceViewModel(private val container: AppContainer) : ViewModel() {
    private val repo = container.repository
    private val workspace = container.workspaceManager

    val settings = container.settings.settings

    val projects: StateFlow<List<ProjectEntity>> = repo.observeProjects()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _files = MutableStateFlow<List<WorkspaceEntry>>(emptyList())
    val files: StateFlow<List<WorkspaceEntry>> = _files.asStateFlow()

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _projectSizeBytes = MutableStateFlow(0L)
    val projectSizeBytes: StateFlow<Long> = _projectSizeBytes.asStateFlow()

    private val _editor = MutableStateFlow(EditorState())
    val editor: StateFlow<EditorState> = _editor.asStateFlow()

    private val _snackbar = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val snackbar: SharedFlow<String> = _snackbar.asSharedFlow()

    private var activeFolder: String = "starter-app"

    init {
        refreshActiveProject()
    }

    fun updateSearch(query: String) {
        _searchQuery.value = query
    }

    fun refreshActiveProject() {
        viewModelScope.launch {
            val id = settings.value.activeProjectId
            val project = repo.getProject(id) ?: projects.value.firstOrNull()
            if (project != null) {
                activeFolder = project.folderName
                _files.value = workspace.listFiles(activeFolder)
                _projectSizeBytes.value = workspace.projectSizeBytes(activeFolder)
            }
        }
    }

    fun selectProject(project: ProjectEntity) {
        viewModelScope.launch {
            container.settings.updateActiveProject(project.id)
            activeFolder = project.folderName
            _editor.value = EditorState()
            _files.value = workspace.listFiles(activeFolder)
            _projectSizeBytes.value = workspace.projectSizeBytes(activeFolder)
        }
    }

    fun createProject(name: String, description: String) {
        viewModelScope.launch {
            val created = repo.createProject(name, description)
            container.settings.updateActiveProject(created.id)
            activeFolder = created.folderName
            _editor.value = EditorState()
            _files.value = workspace.listFiles(activeFolder)
            _projectSizeBytes.value = workspace.projectSizeBytes(activeFolder)
            _snackbar.tryEmit(tf("Created project %s", created.name))
        }
    }

    fun deleteProject(project: ProjectEntity) {
        viewModelScope.launch {
            if (project.id == "default-workspace") {
                _snackbar.tryEmit(t("Starter Workspace cannot be deleted."))
                return@launch
            }
            repo.deleteProject(project.id)
            container.settings.updateActiveProject("default-workspace")
            refreshActiveProject()
            _snackbar.tryEmit(tf("Deleted %s", project.name))
        }
    }

    fun openFile(entry: WorkspaceEntry) {
        if (entry.isDirectory) return
        viewModelScope.launch {
            workspace.readFile(activeFolder, entry.relativePath)
                .onSuccess { text ->
                    _editor.value = EditorState(
                        relativePath = entry.relativePath,
                        originalContent = text,
                        content = text,
                        isDirty = false
                    )
                }
                .onFailure { err ->
                    _snackbar.tryEmit(tf("Could not open file: %s", err.message))
                }
        }
    }

    fun closeEditor() {
        _editor.value = EditorState()
    }

    fun updateEditorContent(newText: String) {
        val current = _editor.value
        if (newText == current.content) return
        _editor.value = current.copy(
            content = newText,
            undoStack = (current.undoStack + current.content).takeLast(40),
            redoStack = emptyList(),
            isDirty = newText != current.originalContent,
            diffLines = workspace.computeSimpleDiff(current.originalContent, newText)
        )
    }

    fun undo() {
        val current = _editor.value
        val previous = current.undoStack.lastOrNull() ?: return
        _editor.value = current.copy(
            content = previous,
            undoStack = current.undoStack.dropLast(1),
            redoStack = (current.redoStack + current.content).takeLast(40),
            isDirty = previous != current.originalContent,
            diffLines = workspace.computeSimpleDiff(current.originalContent, previous)
        )
    }

    fun redo() {
        val current = _editor.value
        val next = current.redoStack.lastOrNull() ?: return
        _editor.value = current.copy(
            content = next,
            undoStack = (current.undoStack + current.content).takeLast(40),
            redoStack = current.redoStack.dropLast(1),
            isDirty = next != current.originalContent,
            diffLines = workspace.computeSimpleDiff(current.originalContent, next)
        )
    }

    fun saveCurrentFile() {
        val current = _editor.value
        val path = current.relativePath ?: return
        viewModelScope.launch {
            _editor.value = current.copy(isSaving = true)
            workspace.writeFileAtomic(activeFolder, path, current.content)
                .onSuccess {
                    _editor.value = current.copy(
                        originalContent = current.content,
                        isDirty = false,
                        isSaving = false,
                        diffLines = emptyList()
                    )
                    _files.value = workspace.listFiles(activeFolder)
                    _projectSizeBytes.value = workspace.projectSizeBytes(activeFolder)
                    _snackbar.tryEmit(tf("Saved %s", path))
                }
                .onFailure { err ->
                    _editor.value = current.copy(isSaving = false)
                    _snackbar.tryEmit(tf("Save failed: %s", err.message))
                }
        }
    }

    fun createFile(relativePath: String, initialContent: String = "") {
        val clean = relativePath.trim().trimStart('/')
        if (clean.isEmpty()) return
        viewModelScope.launch {
            workspace.writeFileAtomic(activeFolder, clean, initialContent)
                .onSuccess {
                    _files.value = workspace.listFiles(activeFolder)
                    _projectSizeBytes.value = workspace.projectSizeBytes(activeFolder)
                    _snackbar.tryEmit(tf("Created %s", clean))
                }
                .onFailure { err -> _snackbar.tryEmit(tf("Error: %s", err.message)) }
        }
    }

    fun createFolder(relativePath: String) {
        val clean = relativePath.trim().trimStart('/')
        if (clean.isEmpty()) return
        viewModelScope.launch {
            workspace.createFolder(activeFolder, clean)
                .onSuccess {
                    _files.value = workspace.listFiles(activeFolder)
                    _snackbar.tryEmit(tf("Created folder %s", clean))
                }
                .onFailure { err -> _snackbar.tryEmit(tf("Error: %s", err.message)) }
        }
    }

    fun deleteEntry(entry: WorkspaceEntry) {
        viewModelScope.launch {
            workspace.deleteEntry(activeFolder, entry.relativePath)
                .onSuccess {
                    if (_editor.value.relativePath == entry.relativePath) _editor.value = EditorState()
                    _files.value = workspace.listFiles(activeFolder)
                    _projectSizeBytes.value = workspace.projectSizeBytes(activeFolder)
                    _snackbar.tryEmit(tf("Deleted %s", entry.name))
                }
                .onFailure { err -> _snackbar.tryEmit(tf("Delete failed: %s", err.message)) }
        }
    }
}
