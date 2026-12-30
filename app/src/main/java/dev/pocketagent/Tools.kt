package dev.pocketagent

import java.io.File
import java.io.IOException
import java.nio.file.FileSystems
import java.nio.file.PathMatcher
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

enum class ToolKind { READ, EDIT, SHELL }

class ToolSpec(
    val name: String,
    val kind: ToolKind,
    val description: String,
    /** Property name to (JSON type, description). */
    val params: Map<String, Pair<String, String>>,
    val required: List<String>,
)

/** What a tool hands back to Claude. [image] and [pdf] are raw file bytes. */
class ToolOutput(
    val text: String,
    val isError: Boolean = false,
    val image: ByteArray? = null,
    val pdf: ByteArray? = null,
)

class ToolException(message: String) : Exception(message)

/**
 * File and shell tools. Plain JVM code with no Android dependencies, so it is unit-testable.
 *
 * @param privateDirs directories the file tools must never touch (the app's own data).
 */
class Tools(
    workspace: File,
    private val privateDirs: List<File> = emptyList(),
    private val tmpDir: File? = null,
) {
    val root: File = workspace.canonicalFile

    /** Resolves symlinks and `..`, so the result can be trusted for permission checks. */
    fun resolve(path: String): File {
        val trimmed = path.trim()
        val raw = when {
            trimmed.isEmpty() || trimmed == "~" -> root
            trimmed.startsWith("~/") -> File(root, trimmed.drop(2))
            trimmed.startsWith("/") -> File(trimmed)
            else -> File(root, trimmed)
        }
        val file = raw.canonicalFile
        if (privateDirs.any { file.isInside(it.canonicalFile) }) {
            throw ToolException("$path is private to the Pocket Agent app and can't be accessed.")
        }
        return file
    }

    fun isInWorkspace(file: File) = file.isInside(root)

    /** Path relative to the workspace when possible, for display. */
    fun display(file: File): String = if (isInWorkspace(file)) file.relativeTo(root).path.ifEmpty { "." } else file.path

    /** Checks required fields and types. Returns an error message, or null when the input is usable. */
    fun validate(spec: ToolSpec, input: Map<String, Any?>): String? {
        for (name in spec.required) if (input[name] == null) return "Missing required parameter: $name"
        for ((name, value) in input) {
            val type = spec.params[name]?.first ?: return "Unknown parameter: $name"
            val ok = value == null || when (type) {
                "string" -> value is String
                "integer" -> value is Number
                "boolean" -> value is Boolean
                else -> true
            }
            if (!ok) return "Parameter $name must be a $type"
        }
        return null
    }

    /** Runs a validated call. Failures come back as error outputs rather than exceptions. */
    fun run(name: String, input: Map<String, Any?>, cancelled: () -> Boolean = { false }): ToolOutput = try {
        fun str(key: String) = input[key] as? String
        fun int(key: String) = (input[key] as? Number)?.toInt()
        when (name) {
            "read_file" -> read(resolve(str("path")!!), int("offset"), int("limit"))
            "list_dir" -> list(resolve(str("path") ?: "."))
            "glob" -> glob(str("pattern")!!, resolve(str("path") ?: "."), cancelled)
            "grep" -> grep(str("pattern")!!, resolve(str("path") ?: "."), str("glob"), input["ignore_case"] == true, cancelled)
            "write_file" -> write(resolve(str("path")!!), str("content")!!)
            "edit_file" -> {
                val file = resolve(str("path")!!)
                val updated = editedText(file, str("old_string")!!, str("new_string")!!, input["replace_all"] == true)
                file.writeText(updated)
                ToolOutput("Edited ${display(file)}")
            }
            "run_shell" -> shell(str("command")!!, int("timeout_seconds") ?: 60, cancelled)
            else -> throw ToolException("Unknown tool: $name")
        }
    } catch (e: ToolException) {
        ToolOutput(e.message!!, isError = true)
    } catch (e: IOException) {
        ToolOutput("I/O error: ${e.message}", isError = true)
    } catch (e: SecurityException) {
        ToolOutput("Permission denied: ${e.message}", isError = true)
    }

    private fun requireFile(file: File) {
        if (!file.exists()) throw ToolException("No such file: ${display(file)}")
        if (file.isDirectory) throw ToolException("${display(file)} is a folder. Use list_dir.")
        if (!file.canRead()) throw ToolException("Android denied access to ${file.path}")
    }

    private fun read(file: File, offset: Int?, limit: Int?): ToolOutput {
        requireFile(file)
        when (file.extension.lowercase()) {
            in IMAGE_EXTENSIONS -> return ToolOutput("Image ${display(file)}", image = file.readCapped())
            "pdf" -> return ToolOutput("PDF ${display(file)}", pdf = file.readCapped())
        }
        if (file.looksBinary()) throw ToolException("${display(file)} is a binary file (${file.length()} bytes).")
        val first = (offset ?: 1).coerceAtLeast(1)
        val max = (limit ?: 2000).coerceIn(1, 5000)
        val out = StringBuilder()
        var number = 0
        var more = false
        file.bufferedReader().useLines { lines ->
            for (line in lines) {
                number++
                if (number < first) continue
                if (number >= first + max || out.length > MAX_READ_CHARS) { more = true; break }
                out.append(number).append('\t')
                if (line.length > 2000) out.append(line, 0, 2000).append("… [line cut]") else out.append(line)
                out.append('\n')
            }
        }
        if (more) out.append("[More lines follow. Continue with offset=$number.]")
        return ToolOutput(if (out.isEmpty()) "[Empty file, or offset is past the end ($number lines)]" else out.toString())
    }

    private fun list(dir: File): ToolOutput {
        if (!dir.exists()) throw ToolException("No such folder: ${display(dir)}")
        if (!dir.isDirectory) throw ToolException("${display(dir)} is a file, not a folder.")
        val files = dir.listFiles() ?: throw ToolException("Android denied access to ${dir.path}")
        if (files.isEmpty()) return ToolOutput("${dir.path} is empty.")
        val sorted = files.sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() }))
        val body = sorted.take(500).joinToString("\n") { if (it.isDirectory) "${it.name}/" else "${it.name}  (${it.length()} bytes)" }
        return ToolOutput("${dir.path}\n$body" + if (sorted.size > 500) "\n[${sorted.size - 500} more entries not shown]" else "")
    }

    private fun walk(dir: File) = dir.walkTopDown().onEnter { it == dir || it.name !in SKIPPED_DIRS }.filter { it.isFile }

    private fun matcher(pattern: String): (String) -> Boolean {
        fun compile(p: String): PathMatcher = try {
            FileSystems.getDefault().getPathMatcher("glob:$p")
        } catch (e: IllegalArgumentException) {
            throw ToolException("Bad glob pattern: ${e.message}")
        }
        // A bare name matches at any depth, and `**/x` also matches x at the top level.
        val full = if ('/' in pattern) pattern else "**/$pattern"
        val matchers = listOfNotNull(compile(full), if (full.startsWith("**/")) compile(full.drop(3)) else null)
        return { path -> File(path).toPath().let { p -> matchers.any { it.matches(p) } } }
    }

    private fun glob(pattern: String, dir: File, cancelled: () -> Boolean): ToolOutput {
        if (!dir.isDirectory) throw ToolException("No such folder: ${display(dir)}")
        val matches = matcher(pattern)
        val found = walk(dir).takeWhile { !cancelled() }.filter { matches(it.relativeTo(dir).path) }.toList()
        if (found.isEmpty()) return ToolOutput("No files match $pattern")
        val shown = found.sortedByDescending { it.lastModified() }.take(300)
        return ToolOutput(shown.joinToString("\n") { display(it) } + if (found.size > 300) "\n[${found.size - 300} more not shown]" else "")
    }

    private fun grep(pattern: String, start: File, glob: String?, ignoreCase: Boolean, cancelled: () -> Boolean): ToolOutput {
        if (!start.exists()) throw ToolException("No such path: ${display(start)}")
        val regex = try {
            if (ignoreCase) Regex(pattern, RegexOption.IGNORE_CASE) else Regex(pattern)
        } catch (e: IllegalArgumentException) {
            throw ToolException("Bad regular expression: ${e.message}")
        }
        val matches = glob?.let(::matcher)
        val hits = mutableListOf<String>()
        val files = if (start.isFile) sequenceOf(start) else walk(start).filter { matches == null || matches(it.relativeTo(start).path) }
        for (file in files) {
            if (cancelled() || hits.size >= MAX_HITS) break
            if (file.length() > 5_000_000 || !file.canRead() || file.looksBinary()) continue
            file.bufferedReader().useLines { lines ->
                lines.forEachIndexed { i, line ->
                    if (hits.size < MAX_HITS && regex.containsMatchIn(line)) hits += "${display(file)}:${i + 1}: ${line.take(300)}"
                }
            }
        }
        if (hits.isEmpty()) return ToolOutput("No matches for $pattern")
        return ToolOutput(hits.joinToString("\n") + if (hits.size >= MAX_HITS) "\n[Stopped at $MAX_HITS matches]" else "")
    }

    private fun write(file: File, content: String): ToolOutput {
        if (file.isDirectory) throw ToolException("${display(file)} is a folder.")
        val existed = file.exists()
        file.parentFile?.let { if (!it.isDirectory && !it.mkdirs()) throw ToolException("Couldn't create folder ${it.path}") }
        file.writeText(content)
        return ToolOutput("${if (existed) "Overwrote" else "Created"} ${display(file)} (${content.length} characters)")
    }

    /** The file's text after an edit. Also used to check an edit before asking the user to approve it. */
    fun editedText(file: File, old: String, new: String, all: Boolean): String {
        requireFile(file)
        if (old.isEmpty()) throw ToolException("old_string must not be empty. Use write_file to create a file.")
        if (old == new) throw ToolException("old_string and new_string are identical.")
        val text = file.readText()
        val count = text.windowedCount(old)
        if (count == 0) throw ToolException("old_string was not found in ${display(file)}. Read the file again and copy the text exactly.")
        if (count > 1 && !all) throw ToolException("old_string appears $count times. Add surrounding lines to make it unique, or set replace_all.")
        return text.replace(old, new)
    }

    private fun shell(command: String, timeoutSeconds: Int, cancelled: () -> Boolean): ToolOutput {
        val timeout = timeoutSeconds.coerceIn(1, 600)
        val sh = firstExisting("/system/bin/sh", "/bin/sh")
        // Every process the command starts inherits this marker, which is how killRun finds them all.
        val marker = "POCKET_AGENT_RUN=${UUID.randomUUID()}"
        val process = ProcessBuilder(sh, "-c", command)
            .directory(root)
            .redirectErrorStream(true)
            .redirectInput(File("/dev/null"))
            .apply {
                environment()["HOME"] = root.path
                tmpDir?.let { environment()["TMPDIR"] = it.path }
                marker.split('=').let { (name, value) -> environment()[name] = value }
            }
            .start()
        val output = OutputBuffer()
        val pump = thread(isDaemon = true) {
            val chunk = CharArray(4096)
            try {
                val reader = process.inputStream.reader()
                while (true) {
                    val n = reader.read(chunk)
                    if (n < 0) break
                    output.append(chunk, n)
                }
            } catch (_: IOException) {
                // The stream closes under us when the process is killed.
            }
        }
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeout.toLong())
        var problem: String? = null
        while (!process.waitFor(100, TimeUnit.MILLISECONDS)) {
            if (cancelled()) problem = "Stopped by the user" else if (System.nanoTime() > deadline) problem = "Timed out after $timeout s"
            if (problem != null) {
                killRun(marker, sh)
                process.destroyForcibly()
                break
            }
        }
        // A background child can hold the pipe open after the shell exits, so don't wait for it forever.
        pump.join(1000)
        val text = output.text().trimEnd()
        if (problem != null) return ToolOutput("$text\n[$problem]".trim(), isError = true)
        val code = process.exitValue()
        return ToolOutput(
            listOf(text, if (code != 0) "[exit code $code]" else "").filter { it.isNotEmpty() }.joinToString("\n").ifEmpty { "[no output]" },
            isError = code != 0,
        )
    }

    /** Kills the command and everything it started. Destroying the shell alone would leave its children running. */
    private fun killRun(marker: String, sh: String) {
        repeat(3) { // Again in case something forked while we were looking.
            val pids = File("/proc").listFiles { f -> f.name.all(Char::isDigit) }.orEmpty().filter { dir ->
                try { marker in File(dir, "environ").readText().split('\u0000') } catch (_: IOException) { false }
            }.map { it.name }
            if (pids.isEmpty()) return
            ProcessBuilder(sh, "-c", "kill -9 ${pids.joinToString(" ")}").redirectErrorStream(true).start().waitFor()
        }
    }

    /** Keeps the start and the end of long output. */
    private class OutputBuffer {
        private val head = StringBuilder()
        private val tail = StringBuilder()
        private var dropped = 0L

        @Synchronized fun append(chars: CharArray, n: Int) {
            val toHead = minOf(n, HALF - head.length)
            head.appendRange(chars, 0, toHead)
            tail.appendRange(chars, toHead, n)
            if (tail.length > 2 * HALF) {
                dropped += tail.length - HALF
                tail.delete(0, tail.length - HALF)
            }
        }

        @Synchronized fun text(): String {
            val cut = maxOf(0, tail.length - HALF)
            val missing = dropped + cut
            return head.toString() + (if (missing > 0) "\n[… $missing characters left out …]\n" else "") + tail.substring(cut)
        }

        private companion object { const val HALF = 15_000 }
    }

    companion object {
        val IMAGE_EXTENSIONS = setOf("png", "jpg", "jpeg", "webp", "gif")
        private val SKIPPED_DIRS = setOf(".git", "node_modules", ".thumbnails", ".trash")
        private const val MAX_READ_CHARS = 100_000
        private const val MAX_HITS = 200

        // Order and wording are part of the cached prompt: keep them stable.
        val SPECS = listOf(
            ToolSpec("read_file", ToolKind.READ, "Read a file. Text comes back with line numbers. Images and PDFs are shown to you directly.",
                mapOf("path" to ("string" to "Path, absolute or relative to the working folder"),
                    "offset" to ("integer" to "First line to read, from 1"),
                    "limit" to ("integer" to "Number of lines to read (default 2000)")), listOf("path")),
            ToolSpec("list_dir", ToolKind.READ, "List the files and folders in a folder.",
                mapOf("path" to ("string" to "Folder path. Default: the working folder")), emptyList()),
            ToolSpec("glob", ToolKind.READ, "Find files by name pattern, such as **/*.html. Newest first.",
                mapOf("pattern" to ("string" to "Glob pattern"), "path" to ("string" to "Folder to search. Default: the working folder")), listOf("pattern")),
            ToolSpec("grep", ToolKind.READ, "Search inside text files with a regular expression. Returns path:line: text.",
                mapOf("pattern" to ("string" to "Regular expression"), "path" to ("string" to "File or folder to search. Default: the working folder"),
                    "glob" to ("string" to "Only search files whose name matches this pattern"),
                    "ignore_case" to ("boolean" to "Ignore upper and lower case")), listOf("pattern")),
            ToolSpec("write_file", ToolKind.EDIT, "Create a file, or replace all of an existing one. Missing folders are created. Prefer edit_file for changes to existing files.",
                mapOf("path" to ("string" to "Path, absolute or relative to the working folder"), "content" to ("string" to "The full file contents")), listOf("path", "content")),
            ToolSpec("edit_file", ToolKind.EDIT, "Replace an exact piece of text in a file. old_string must match the file exactly, without the line numbers read_file adds, and be unique unless replace_all is true.",
                mapOf("path" to ("string" to "Path, absolute or relative to the working folder"), "old_string" to ("string" to "Text to replace"),
                    "new_string" to ("string" to "Replacement text"), "replace_all" to ("boolean" to "Replace every occurrence")), listOf("path", "old_string", "new_string")),
            ToolSpec("run_shell", ToolKind.SHELL, "Run a command with Android's /system/bin/sh in the working folder. Each call starts a fresh shell. Use it to move, copy, rename and delete files, and for unzip, tar, curl and similar.",
                mapOf("command" to ("string" to "The command"), "timeout_seconds" to ("integer" to "Default 60, at most 600")), listOf("command")),
        )

        fun spec(name: String) = SPECS.find { it.name == name }
    }
}

private fun firstExisting(vararg paths: String) = paths.firstOrNull { File(it).exists() } ?: paths.first()

fun File.isInside(dir: File) = path == dir.path || path.startsWith(dir.path.trimEnd('/') + "/")

private fun File.looksBinary(): Boolean = inputStream().use { stream ->
    val buffer = ByteArray(1024)
    val n = stream.read(buffer)
    (0 until n).any { buffer[it] == 0.toByte() }
}

private fun File.readCapped(): ByteArray {
    if (length() > 20_000_000) throw ToolException("$name is too large to view (${length() / 1_000_000} MB, limit 20 MB).")
    return readBytes()
}

private fun String.windowedCount(part: String): Int {
    var count = 0
    var at = indexOf(part)
    while (at >= 0) { count++; at = indexOf(part, at + part.length) }
    return count
}
