package com.soultechnologies.soulmindx.data

import android.content.Context
import com.soultechnologies.soulmindx.core.AppLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.charset.StandardCharsets

data class WorkspaceEntry(
    val relativePath: String,
    val name: String,
    val isDirectory: Boolean,
    val sizeBytes: Long,
    val lastModified: Long
)

data class DiffLine(
    val prefix: Char, // ' ', '+', '-'
    val content: String
)

/**
 * Manages app-private coding workspaces with strict canonical path confinement
 * and atomic UTF-8 file writes (temp file + rename).
 */
class WorkspaceManager(context: Context) {
    private val rootDir = File(context.filesDir, "workspaces").apply { mkdirs() }

    fun ensureProjectFolder(folderName: String, seedStarterFiles: Boolean = false): File {
        val dir = resolveSafe(rootDir, folderName)
        if (!dir.exists()) {
            dir.mkdirs()
        }
        if (seedStarterFiles && dir.listFiles().isNullOrEmpty()) {
            seedStarter(dir)
        }
        return dir
    }

    suspend fun listFiles(folderName: String): List<WorkspaceEntry> = withContext(Dispatchers.IO) {
        val projectDir = ensureProjectFolder(folderName)
        val basePath = projectDir.canonicalFile.path
        projectDir.walkTopDown()
            .filter { it != projectDir }
            .filterNot { it.name.startsWith(".tmp_") }
            .map { file ->
                val rel = file.canonicalFile.path.removePrefix(basePath).trimStart(File.separatorChar)
                WorkspaceEntry(
                    relativePath = rel,
                    name = file.name,
                    isDirectory = file.isDirectory,
                    sizeBytes = if (file.isFile) file.length() else 0L,
                    lastModified = file.lastModified()
                )
            }
            .sortedWith(compareBy<WorkspaceEntry> { !it.isDirectory }.thenBy { it.relativePath.lowercase() })
            .toList()
    }

    suspend fun readFile(folderName: String, relativePath: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val projectDir = ensureProjectFolder(folderName)
            val target = resolveSafe(projectDir, relativePath)
            require(target.isFile) { "File not found: $relativePath" }
            target.readText(StandardCharsets.UTF_8)
        }.onFailure { err ->
            AppLogger.warn("WorkspaceManager", "Read failed for $relativePath", err)
        }
    }

    suspend fun writeFileAtomic(folderName: String, relativePath: String, content: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                val projectDir = ensureProjectFolder(folderName)
                val target = resolveSafe(projectDir, relativePath)
                target.parentFile?.mkdirs()
                val temp = File(target.parentFile, ".tmp_${target.name}_${System.nanoTime()}")
                temp.writeText(content, StandardCharsets.UTF_8)
                if (!temp.renameTo(target)) {
                    temp.copyTo(target, overwrite = true)
                    temp.delete()
                }
            }.onFailure { err ->
                // A failed write used to leave its .tmp_ file behind.
                runCatching {
                    target.parentFile?.listFiles()
                        ?.filter { it.name.startsWith(".tmp_${target.name}_") }
                        ?.forEach { it.delete() }
                }
                AppLogger.error("WorkspaceManager", "Atomic write failed for $relativePath", err)
            }
        }

    suspend fun createFolder(folderName: String, relativePath: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val projectDir = ensureProjectFolder(folderName)
            val target = resolveSafe(projectDir, relativePath)
            check(target.mkdirs() || target.isDirectory) { "Could not create folder: $relativePath" }
        }
    }

    suspend fun deleteEntry(folderName: String, relativePath: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val projectDir = ensureProjectFolder(folderName)
            val target = resolveSafe(projectDir, relativePath)
            require(target.canonicalFile != projectDir.canonicalFile) { "Cannot delete workspace root." }
            target.deleteRecursively()
            Unit
        }
    }

    suspend fun deleteProjectFolder(folderName: String) = withContext(Dispatchers.IO) {
        runCatching {
            val dir = resolveSafe(rootDir, folderName)
            dir.deleteRecursively()
        }.onFailure { err ->
            AppLogger.warn("WorkspaceManager", "Failed deleting project folder $folderName", err)
        }
    }

    suspend fun projectSizeBytes(folderName: String): Long = withContext(Dispatchers.IO) {
        val dir = ensureProjectFolder(folderName)
        dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    suspend fun summarizeContext(folderName: String, maxChars: Int = 2400): String = withContext(Dispatchers.IO) {
        val entries = listFiles(folderName)
        if (entries.isEmpty()) return@withContext "Workspace is empty."
        buildString {
            appendLine("Project files (${entries.size}):")
            entries.take(40).forEach { entry ->
                appendLine(if (entry.isDirectory) "- ${entry.relativePath}/" else "- ${entry.relativePath} (${entry.sizeBytes} B)")
            }
        }.take(maxChars)
    }

    fun computeSimpleDiff(before: String, after: String): List<DiffLine> {
        val oldLines = before.lines()
        val newLines = after.lines()
        val result = mutableListOf<DiffLine>()
        val max = maxOf(oldLines.size, newLines.size)
        for (i in 0 until max) {
            val oldLine = oldLines.getOrNull(i)
            val newLine = newLines.getOrNull(i)
            when {
                oldLine == newLine && oldLine != null -> result.add(DiffLine(' ', oldLine))
                else -> {
                    if (oldLine != null) result.add(DiffLine('-', oldLine))
                    if (newLine != null) result.add(DiffLine('+', newLine))
                }
            }
        }
        return result
    }

    private fun resolveSafe(baseDir: File, relativePath: String): File {
        require(!relativePath.contains('\u0000')) { "Invalid path characters." }
        val baseCanonical = baseDir.canonicalFile
        val resolved = File(baseCanonical, relativePath).canonicalFile
        val prefix = baseCanonical.path + File.separator
        require(resolved.path == baseCanonical.path || resolved.path.startsWith(prefix)) {
            "Path escapes workspace boundary: $relativePath"
        }
        return resolved
    }

    private fun seedStarter(dir: File) {
        File(dir, "README.md").writeText(
            """
            # Starter Workspace

            Welcome to **SoulMindX**. Edit files here, inspect diffs, or ask the Code agent to explain and refactor code.

            ## Structure
            - `src/Main.kt` — sample Kotlin entry point
            - `web/index.html` — sample offline preview page
            """.trimIndent() + "\n"
        )
        val src = File(dir, "src").apply { mkdirs() }
        File(src, "Main.kt").writeText(
            """
            package starter

            data class TaskItem(val id: Int, val title: String, val done: Boolean = false)

            fun main() {
                val tasks = listOf(
                    TaskItem(1, "Configure an AI provider in Settings", done = false),
                    TaskItem(2, "Review workspace files in SoulMindX", done = true)
                )
                tasks.forEach { task ->
                    val mark = if (task.done) "[x]" else "[ ]"
                    println("${'$'}mark ${'$'}{task.title}")
                }
            }
            """.trimIndent() + "\n"
        )
        val web = File(dir, "web").apply { mkdirs() }
        File(web, "index.html").writeText(
            """
            <!doctype html>
            <html lang="en">
            <head>
              <meta charset="utf-8" />
              <meta name="viewport" content="width=device-width, initial-scale=1" />
              <title>SoulMindX Preview</title>
              <style>
                body { font-family: system-ui, sans-serif; background: #121215; color: #f2f4f7; padding: 24px; }
                .card { background: #1d1f25; border: 1px solid #2d313b; border-radius: 16px; padding: 20px; }
                .accent { color: #3ddc84; }
              </style>
            </head>
            <body>
              <div class="card">
                <h1 class="accent">SoulMindX</h1>
                <p>Local workspace web preview rendered in a strict sandbox.</p>
              </div>
            </body>
            </html>
            """.trimIndent() + "\n"
        )
    }
}
