package dev.pocketagent

import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class ToolsTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var root: File
    private lateinit var secret: File
    private lateinit var tools: Tools

    @Before fun setUp() {
        root = tmp.newFolder("work").canonicalFile
        secret = tmp.newFolder("private").canonicalFile
        File(secret, "key").writeText("sk")
        tools = Tools(root, listOf(secret))
    }

    private fun run(name: String, vararg input: Pair<String, Any?>) = tools.run(name, mapOf(*input))

    @Test fun writeReadEditRoundTrip() {
        assertFalse(run("write_file", "path" to "a/b.txt", "content" to "one\ntwo\n").isError)
        assertEquals("1\tone\n2\ttwo\n", run("read_file", "path" to "a/b.txt").text)
        assertFalse(run("edit_file", "path" to "a/b.txt", "old_string" to "two", "new_string" to "\$1 three").isError)
        assertEquals("one\n\$1 three\n", File(root, "a/b.txt").readText())
    }

    @Test fun ambiguousEditIsRefusedAndLeavesFileAlone() {
        File(root, "x").writeText("a a")
        assertTrue(run("edit_file", "path" to "x", "old_string" to "a", "new_string" to "b").isError)
        assertEquals("a a", File(root, "x").readText())
        run("edit_file", "path" to "x", "old_string" to "a", "new_string" to "b", "replace_all" to true)
        assertEquals("b b", File(root, "x").readText())
    }

    @Test fun pagingReportsNextOffset() {
        File(root, "long").writeText((1..10).joinToString("\n"))
        val out = run("read_file", "path" to "long", "offset" to 3, "limit" to 2).text
        assertTrue(out, out.startsWith("3\t3\n4\t4\n") && out.contains("offset=5"))
    }

    @Test fun privateFilesAreBlockedDirectlyAndThroughSymlinks() {
        Files.createSymbolicLink(File(root, "link").toPath(), secret.toPath())
        assertTrue(run("read_file", "path" to "${secret.path}/key").isError)
        assertTrue(run("read_file", "path" to "link/key").isError)
        assertTrue(run("read_file", "path" to "../private/key").isError)
    }

    @Test fun workspaceCheckIsNotFooledByPrefixOrDots() {
        assertTrue(tools.isInWorkspace(tools.resolve("sub/file")))
        assertFalse(tools.isInWorkspace(tools.resolve("../work2/file")))
        assertFalse(tools.isInWorkspace(tools.resolve("sub/../../x")))
    }

    @Test fun globAndGrep() {
        File(root, "index.html").writeText("<h1>Hello</h1>")
        File(root, "sub").mkdir(); File(root, "sub/page.html").writeText("bye")
        assertEquals(setOf("index.html", "sub/page.html"), run("glob", "pattern" to "**/*.html").text.lines().toSet())
        assertEquals(2, run("glob", "pattern" to "*.html").text.lines().size)
        assertEquals("index.html:1: <h1>Hello</h1>", run("grep", "pattern" to "hello", "ignore_case" to true).text)
        assertTrue(run("grep", "pattern" to "(").isError)
    }

    @Test fun shellReportsOutputAndExitCode() {
        assertEquals("hi there", run("run_shell", "command" to "echo 'hi there'").text)
        val bad = run("run_shell", "command" to "echo oops; exit 3")
        assertTrue(bad.isError); assertEquals("oops\n[exit code 3]", bad.text)
        assertEquals("to stderr", run("run_shell", "command" to "echo 'to stderr' >&2").text)
        assertEquals("it's \"quoted\" \$5", run("run_shell", "command" to "echo \"it's \\\"quoted\\\" \\\$5\"").text)
    }

    @Test fun backgroundJobDoesNotBlockTheResult() {
        val start = System.nanoTime()
        assertEquals("started", run("run_shell", "command" to "sleep 8 & echo started").text)
        assertTrue((System.nanoTime() - start) / 1e9 < 4)
    }

    @Test fun shellTimeoutKillsChildren() {
        val start = System.nanoTime()
        val out = run("run_shell", "command" to "(sleep 4; touch survived) & sleep 30", "timeout_seconds" to 1)
        assertTrue(out.isError && out.text.contains("Timed out"))
        assertTrue((System.nanoTime() - start) / 1e9 < 4)
        Thread.sleep(4000)
        assertFalse(File(root, "survived").exists())
    }

    @Test fun shellCanBeCancelledAndLongOutputIsTrimmed() {
        assertTrue(tools.run("run_shell", mapOf("command" to "sleep 30")) { true }.text.contains("Stopped"))
        val out = run("run_shell", "command" to "seq 1 60000").text
        assertTrue(out.length < 31_000 && out.startsWith("1\n") && out.endsWith("60000"))
    }

    @Test fun validationCatchesTruncatedInput() {
        val spec = Tools.spec("write_file")!!
        assertNotNull(tools.validate(spec, mapOf("path" to "x")))
        assertNotNull(tools.validate(spec, mapOf("path" to 5, "content" to "")))
        assertNull(tools.validate(spec, mapOf("path" to "x", "content" to "")))
    }
}
