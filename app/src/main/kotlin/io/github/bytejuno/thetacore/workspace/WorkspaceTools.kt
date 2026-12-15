package io.github.bytejuno.thetacore.workspace

import io.github.bytejuno.thetacore.sdk.Tool
import io.github.bytejuno.thetacore.sdk.ToolEffect
import io.github.bytejuno.thetacore.sdk.ToolEnv
import io.github.bytejuno.thetacore.sdk.ToolResult
import io.github.bytejuno.thetacore.sdk.ToolRisk
import io.github.bytejuno.thetacore.sdk.ToolSpec
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

internal fun workspaceBuiltInTools(operations: WorkspaceFileOperations): List<Tool> = listOf(
    FsReadTool(operations),
    FsWriteTool(operations),
    FsEditTool(operations),
    FsListTool(operations),
    FsGlobTool(operations),
    FsGrepTool(operations),
)

private class FsReadTool(private val ops: WorkspaceFileOperations) : Tool {
    override val id = "fs_read"
    override val spec = ToolSpec(
        name = "fs_read",
        description = "Read a text file with line-based pagination (offset/limit). Relative paths resolve against the shared workspace; absolute device paths are accessed directly.",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("additionalProperties", false)
            putJsonObject("properties") {
                putJsonObject("path") { put("type", "string"); put("minLength", 1) }
                putJsonObject("offset") { put("type", "integer"); put("minimum", 1) }
                putJsonObject("limit") { put("type", "integer"); put("minimum", 1); put("maximum", WORKSPACE_MAX_READ_LIMIT) }
            }
            putJsonArray("required") { add(kotlinx.serialization.json.JsonPrimitive("path")) }
        },
        risk = ToolRisk.READ,
        idempotent = true,
        parallelSafe = true,
        timeoutMs = 30_000L,
    )

    override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult = runWorkspaceTool(ToolEffect.NONE) {
        val path = args["path"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: return@runWorkspaceTool ToolResult("Missing required 'path' argument", isError = true, effect = ToolEffect.NONE)
        val offset = args["offset"]?.jsonPrimitive?.intOrNull ?: 1
        val limit = args["limit"]?.jsonPrimitive?.intOrNull ?: WORKSPACE_DEFAULT_READ_LIMIT
        val res = ops.forRun(env).readFile(path, offsetLine = offset, limitLines = limit)
        val numbered = if (res.content.isEmpty()) {
            ""
        } else {
            res.content.lines().mapIndexed { idx, line -> "${res.startLine + idx}: $line" }.joinToString("\n")
        }
        val header = buildString {
            append("File: ${res.path} (lines ${res.startLine}..${res.endLine} of ${res.totalLines}, ${res.sizeBytes} bytes")
            if (res.hasMore) append(", hasMore=true")
            if (res.truncated) append(", truncated=true")
            append(")")
        }
        val structured = buildJsonObject {
            put("path", res.path)
            put("startLine", res.startLine)
            put("endLine", res.endLine)
            put("totalLines", res.totalLines)
            put("hasMore", res.hasMore)
            put("truncated", res.truncated)
            put("sizeBytes", res.sizeBytes)
            put("content", res.content)
        }
        ToolResult(
            text = if (numbered.isEmpty()) header else "$header\n$numbered",
            structured = structured,
            effect = ToolEffect.NONE,
        )
    }
}

private class FsWriteTool(private val ops: WorkspaceFileOperations) : Tool {
    override val id = "fs_write"
    override val spec = ToolSpec(
        name = "fs_write",
        description = "Write or append UTF-8 text content to a file in the shared workspace or any writable device path. Creates parent directories by default.",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("additionalProperties", false)
            putJsonObject("properties") {
                putJsonObject("path") { put("type", "string"); put("minLength", 1) }
                putJsonObject("content") { put("type", "string") }
                putJsonObject("append") { put("type", "boolean") }
                putJsonObject("createDirs") { put("type", "boolean") }
            }
            putJsonArray("required") {
                add(kotlinx.serialization.json.JsonPrimitive("path"))
                add(kotlinx.serialization.json.JsonPrimitive("content"))
            }
        },
        risk = ToolRisk.WRITE,
        idempotent = false,
        parallelSafe = false,
        timeoutMs = 30_000L,
    )

    override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult = runWorkspaceTool(ToolEffect.UNKNOWN) {
        val path = args["path"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: return@runWorkspaceTool ToolResult("Missing required 'path' argument", isError = true, effect = ToolEffect.NONE)
        val content = args["content"]?.jsonPrimitive?.contentOrNull
            ?: return@runWorkspaceTool ToolResult("Missing required 'content' argument", isError = true, effect = ToolEffect.NONE)
        val append = args["append"]?.jsonPrimitive?.booleanOrNull ?: false
        val createDirs = args["createDirs"]?.jsonPrimitive?.booleanOrNull ?: true
        val res = ops.forRun(env).writeFile(path, content, append = append, createDirs = createDirs)
        val structured = buildJsonObject {
            put("path", res.path)
            put("bytesWritten", res.bytesWritten)
            put("appended", res.appended)
        }
        val verb = if (res.appended) "Appended" else "Wrote"
        ToolResult("$verb ${res.bytesWritten} bytes to ${res.path}", structured = structured, effect = ToolEffect.APPLIED)
    }
}

private class FsEditTool(private val ops: WorkspaceFileOperations) : Tool {
    override val id = "fs_edit"
    override val spec = ToolSpec(
        name = "fs_edit",
        description = "Replace an exact text snippet in a file. Fails if oldText is missing or ambiguous (multiple matches) unless replaceAll=true.",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("additionalProperties", false)
            putJsonObject("properties") {
                putJsonObject("path") { put("type", "string"); put("minLength", 1) }
                putJsonObject("oldText") { put("type", "string"); put("minLength", 1) }
                putJsonObject("newText") { put("type", "string") }
                putJsonObject("replaceAll") { put("type", "boolean") }
            }
            putJsonArray("required") {
                add(kotlinx.serialization.json.JsonPrimitive("path"))
                add(kotlinx.serialization.json.JsonPrimitive("oldText"))
                add(kotlinx.serialization.json.JsonPrimitive("newText"))
            }
        },
        risk = ToolRisk.WRITE,
        idempotent = false,
        parallelSafe = false,
        timeoutMs = 30_000L,
    )

    override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult = runWorkspaceTool(ToolEffect.NONE) {
        val path = args["path"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: return@runWorkspaceTool ToolResult("Missing required 'path' argument", isError = true, effect = ToolEffect.NONE)
        val oldText = args["oldText"]?.jsonPrimitive?.contentOrNull
            ?: return@runWorkspaceTool ToolResult("Missing required 'oldText' argument", isError = true, effect = ToolEffect.NONE)
        val newText = args["newText"]?.jsonPrimitive?.contentOrNull
            ?: return@runWorkspaceTool ToolResult("Missing required 'newText' argument", isError = true, effect = ToolEffect.NONE)
        val replaceAll = args["replaceAll"]?.jsonPrimitive?.booleanOrNull ?: false
        val res = ops.forRun(env).editFile(path, oldText, newText, replaceAll = replaceAll)
        val structured = buildJsonObject {
            put("path", res.path)
            put("replacements", res.replacements)
        }
        ToolResult("Replaced ${res.replacements} occurrence(s) in ${res.path}", structured = structured, effect = ToolEffect.APPLIED)
    }
}

private class FsListTool(private val ops: WorkspaceFileOperations) : Tool {
    override val id = "fs_list"
    override val spec = ToolSpec(
        name = "fs_list",
        description = "List files and directories under the shared workspace or a specified device path.",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("additionalProperties", false)
            putJsonObject("properties") {
                putJsonObject("path") { put("type", "string") }
                putJsonObject("recursive") { put("type", "boolean") }
                putJsonObject("maxEntries") { put("type", "integer"); put("minimum", 1); put("maximum", WORKSPACE_MAX_LIST_ENTRIES) }
            }
            putJsonArray("required") {}
        },
        risk = ToolRisk.READ,
        idempotent = true,
        parallelSafe = true,
        timeoutMs = 30_000L,
    )

    override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult = runWorkspaceTool(ToolEffect.NONE) {
        val path = args["path"]?.jsonPrimitive?.contentOrNull
        val recursive = args["recursive"]?.jsonPrimitive?.booleanOrNull ?: false
        val maxEntries = args["maxEntries"]?.jsonPrimitive?.intOrNull ?: 200
        val res = ops.forRun(env).listDir(path = path, recursive = recursive, maxEntries = maxEntries)
        val text = buildString {
            append("Directory: ${res.directory} (${res.entries.size} entries")
            if (res.truncated) append(", truncated=true")
            append(")")
            for (entry in res.entries) {
                append('\n')
                append(if (entry.isDirectory) "[DIR]  " else "[FILE] ")
                append(entry.name)
                if (!entry.isDirectory) append(" (${entry.sizeBytes}B)")
            }
        }
        val structured = buildJsonObject {
            put("directory", res.directory)
            put("truncated", res.truncated)
            put("entries", buildJsonArray {
                res.entries.forEach { e ->
                    add(buildJsonObject {
                        put("name", e.name)
                        put("path", e.path)
                        put("isDirectory", e.isDirectory)
                        put("sizeBytes", e.sizeBytes)
                        put("lastModifiedMillis", e.lastModifiedMillis)
                    })
                }
            })
        }
        ToolResult(text, structured = structured, effect = ToolEffect.NONE)
    }
}

private class FsGlobTool(private val ops: WorkspaceFileOperations) : Tool {
    override val id = "fs_glob"
    override val spec = ToolSpec(
        name = "fs_glob",
        description = "Find files matching a glob pattern (supports *, **, ?, [abc], {a,b}) under the shared workspace or a specified root directory.",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("additionalProperties", false)
            putJsonObject("properties") {
                putJsonObject("pattern") { put("type", "string"); put("minLength", 1) }
                putJsonObject("path") { put("type", "string") }
                putJsonObject("maxResults") { put("type", "integer"); put("minimum", 1); put("maximum", WORKSPACE_MAX_LIST_ENTRIES) }
            }
            putJsonArray("required") { add(kotlinx.serialization.json.JsonPrimitive("pattern")) }
        },
        risk = ToolRisk.READ,
        idempotent = true,
        parallelSafe = true,
        timeoutMs = 30_000L,
    )

    override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult = runWorkspaceTool(ToolEffect.NONE) {
        val pattern = args["pattern"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: return@runWorkspaceTool ToolResult("Missing required 'pattern' argument", isError = true, effect = ToolEffect.NONE)
        val rootPath = args["path"]?.jsonPrimitive?.contentOrNull
        val maxResults = args["maxResults"]?.jsonPrimitive?.intOrNull ?: 200
        val res = ops.forRun(env).glob(pattern = pattern, rootPath = rootPath, maxResults = maxResults)
        val text = buildString {
            append("Glob '${res.pattern}' in ${res.root}: ${res.matches.size} match(es)")
            if (res.truncated) append(" (truncated)")
            res.matches.forEach { append('\n').append(it) }
        }
        val structured = buildJsonObject {
            put("root", res.root)
            put("pattern", res.pattern)
            put("truncated", res.truncated)
            put("matches", buildJsonArray { res.matches.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } })
        }
        ToolResult(text, structured = structured, effect = ToolEffect.NONE)
    }
}

private class FsGrepTool(private val ops: WorkspaceFileOperations) : Tool {
    override val id = "fs_grep"
    override val spec = ToolSpec(
        name = "fs_grep",
        description = "Search text files by regular expression or literal text in the shared workspace or a specified path. Automatically skips binary files when searching directories.",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("additionalProperties", false)
            putJsonObject("properties") {
                putJsonObject("pattern") { put("type", "string"); put("minLength", 1) }
                putJsonObject("path") { put("type", "string") }
                putJsonObject("isRegex") { put("type", "boolean") }
                putJsonObject("ignoreCase") { put("type", "boolean") }
                putJsonObject("glob") { put("type", "string") }
                putJsonObject("maxMatches") { put("type", "integer"); put("minimum", 1); put("maximum", WORKSPACE_MAX_LIST_ENTRIES) }
            }
            putJsonArray("required") { add(kotlinx.serialization.json.JsonPrimitive("pattern")) }
        },
        risk = ToolRisk.READ,
        idempotent = true,
        parallelSafe = true,
        timeoutMs = 30_000L,
    )

    override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult = runWorkspaceTool(ToolEffect.NONE) {
        val pattern = args["pattern"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotEmpty() }
            ?: return@runWorkspaceTool ToolResult("Missing required 'pattern' argument", isError = true, effect = ToolEffect.NONE)
        val path = args["path"]?.jsonPrimitive?.contentOrNull
        val isRegex = args["isRegex"]?.jsonPrimitive?.booleanOrNull ?: true
        val ignoreCase = args["ignoreCase"]?.jsonPrimitive?.booleanOrNull ?: false
        val glob = args["glob"]?.jsonPrimitive?.contentOrNull
        val maxMatches = args["maxMatches"]?.jsonPrimitive?.intOrNull ?: 200
        val res = ops.forRun(env).grep(
            pattern = pattern,
            path = path,
            isRegex = isRegex,
            ignoreCase = ignoreCase,
            glob = glob,
            maxMatches = maxMatches,
        )
        val text = buildString {
            append("Grep '${res.pattern}' in ${res.root}: ${res.matches.size} match(es)")
            if (res.truncated) append(" (truncated)")
            if (res.skippedBinaryFiles > 0) append(" (${res.skippedBinaryFiles} binary skipped)")
            res.matches.forEach { m -> append('\n').append("${m.path}:${m.lineNumber}: ${m.lineText}") }
        }
        val structured = buildJsonObject {
            put("root", res.root)
            put("pattern", res.pattern)
            put("truncated", res.truncated)
            put("skippedBinaryFiles", res.skippedBinaryFiles)
            put("matches", buildJsonArray {
                res.matches.forEach { m ->
                    add(buildJsonObject {
                        put("path", m.path)
                        put("lineNumber", m.lineNumber)
                        put("lineText", m.lineText)
                    })
                }
            })
        }
        ToolResult(text, structured = structured, effect = ToolEffect.NONE)
    }
}

private suspend inline fun runWorkspaceTool(
    errorEffect: ToolEffect,
    block: () -> ToolResult,
): ToolResult = try {
    block()
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (error: Exception) {
    ToolResult(
        text = error.message ?: error.javaClass.simpleName,
        isError = true,
        effect = errorEffect,
    )
}
