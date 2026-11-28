package com.rigsby.operator.memory

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** The phone's replica against bundles from the real `git` CLI, as the laptops make them. */
class MemoryReplicaTest {
    private lateinit var root: File

    @Before
    fun setUp() {
        assumeTrue("needs the git command", runCatching { git(File("."), "--version") }.isSuccess)
        root = Files.createTempDirectory("replica").toFile()
    }

    private fun git(dir: File, vararg args: String): String {
        val p = ProcessBuilder(listOf("git", "-C", dir.path) + args).redirectErrorStream(true).apply {
            environment().putAll(mapOf("GIT_AUTHOR_NAME" to "t", "GIT_AUTHOR_EMAIL" to "t@x.io",
                "GIT_COMMITTER_NAME" to "t", "GIT_COMMITTER_EMAIL" to "t@x.io"))
        }.start()
        val out = p.inputStream.bufferedReader().readText()
        check(p.waitFor() == 0) { "git ${args.joinToString(" ")}: $out" }
        return out.trim()
    }

    private fun laptop(name: String): File = File(root, name).also {
        it.mkdirs()
        git(it, "init", "-q", "-b", "main")
    }

    private fun commit(repo: File, text: String) {
        File(repo, "memory.md").writeText(text)
        git(repo, "add", "memory.md")
        git(repo, "commit", "-q", "-m", "edit")
    }

    private fun bundleOf(repo: File, vararg exclude: String): ByteArray {
        val out = File(root, "b-${System.nanoTime()}.bundle")
        git(repo, "bundle", "create", "-q", out.path, "main", *exclude.map { "^$it" }.toTypedArray())
        return out.readBytes()
    }

    @Test
    fun receivesHistoryFastForwardsAndServesItBack() {
        val a = laptop("a")
        commit(a, "- one\n")
        val phone = MemoryReplica(File(root, "phone"))
        assertNull(phone.head())
        assertEquals("fast_forward", phone.apply(bundleOf(a)))
        assertEquals("- one\n", phone.read())
        assertEquals(git(a, "rev-parse", "HEAD"), phone.head())

        commit(a, "- one\n- two\n")
        assertEquals("fast_forward", phone.apply(bundleOf(a, *phone.commits().toTypedArray())))
        assertEquals("- one\n- two\n", phone.read())
        assertEquals("up_to_date", phone.apply(bundleOf(a)))
        assertNull(phone.bundle(listOf(git(a, "rev-parse", "HEAD"))))

        // A new laptop gets the whole history from the phone, with the real git.
        val b = laptop("b")
        val bundle = File(root, "from-phone.bundle").apply { writeBytes(phone.bundle(emptyList())!!) }
        git(b, "fetch", "-q", bundle.path, "+main:refs/rigsby/peer")
        git(b, "reset", "-q", "--hard", "refs/rigsby/peer")
        assertEquals("- one\n- two\n", File(b, "memory.md").readText())
        assertEquals(phone.head(), git(b, "rev-parse", "HEAD"))
    }

    @Test
    fun divergedHistoryIsDeferredToALaptop() {
        val a = laptop("a")
        commit(a, "- base\n")
        val phone = MemoryReplica(File(root, "phone"))
        phone.apply(bundleOf(a))
        val c = laptop("c")
        commit(c, "- unrelated\n")
        val before = phone.head()
        assertEquals("deferred", phone.apply(bundleOf(c)))
        assertEquals(before, phone.head())
        assertEquals("- base\n", phone.read())
    }

    @Test
    fun notesAreReadLikeTheLaptopsReadThem() {
        assertEquals(
            listOf("bounce", "hello", "tea, not coffee"),
            MemoryReplica.notesOf("# Rigsby\n\nbounce\n- hello\n* tea, not coffee\n<!-- c -->\n-\n"),
        )
    }

    @Test
    fun historyListsChangesNewestFirstWithMerges() {
        val a = laptop("a")
        commit(a, "- one\n")
        git(a, "checkout", "-q", "-b", "side")
        commit(a, "- one\n- side\n")
        git(a, "checkout", "-q", "main")
        commit(a, "- zero\n- one\n")
        git(a, "merge", "-q", "--no-edit", "-m", "Merge memory from another device", "side")
        val phone = MemoryReplica(File(root, "phone"))
        assertEquals(emptyList<MemoryReplica.Change>(), phone.history())
        phone.apply(bundleOf(a))
        val history = phone.history()
        assertEquals(4, history.size)
        assertEquals("Merge memory from another device", history.first().message)
        assertEquals(true, history.first().merge)
        assertEquals(git(a, "rev-parse", "--short=7", "HEAD"), history.first().id)
        assertEquals("t", history.first().device)
        assertEquals(listOf("one", "side", "zero").sorted(), MemoryReplica.notesOf(phone.read()).sorted())
    }
}
