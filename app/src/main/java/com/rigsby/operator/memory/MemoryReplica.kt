package com.rigsby.operator.memory

import org.eclipse.jgit.api.Git
import org.eclipse.jgit.lib.Constants
import org.eclipse.jgit.lib.NullProgressMonitor
import org.eclipse.jgit.lib.ObjectId
import org.eclipse.jgit.lib.Repository
import org.eclipse.jgit.revwalk.RevWalk
import org.eclipse.jgit.transport.BundleWriter
import org.eclipse.jgit.transport.RefSpec
import org.eclipse.jgit.transport.TransportBundleStream
import org.eclipse.jgit.transport.URIish
import org.eclipse.jgit.treewalk.TreeWalk
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * The phone's copy of Rigsby's memory: a bare git repository (JGit) holding memory.md, kept in step
 * with the laptops by the server (server/rigsby_server/sync.py). The phone never edits the memory, so
 * it only fast-forwards: history that diverged from it is reported as "deferred" and the server merges
 * it on a laptop instead (where the user can resolve conflicts). Its value is availability: a laptop
 * that is new, or was offline, can get the whole history from the phone when no other laptop is online.
 *
 * Same history format as the laptops' repos (rigsby_client/memory_repo.py): branch main, bundles of
 * refs/heads/main, the received history at refs/rigsby/peer.
 */
class MemoryReplica(private val dir: File) {
    @Synchronized
    private fun repo(): Repository {
        if (!File(dir, "HEAD").exists()) {
            dir.mkdirs()
            Git.init().setBare(true).setDirectory(dir).setInitialBranch(BRANCH).call().close()
        }
        return Git.open(dir).repository
    }

    @Synchronized
    fun head(): String? = repo().use { r -> r.resolve("$MAIN^{commit}")?.name }

    /** Every commit this repository has (what a peer need not send). */
    @Synchronized
    fun commits(): List<String> = repo().use { r ->
        val tips = listOfNotNull(r.resolve(MAIN), r.resolve(PEER_REF))
        if (tips.isEmpty()) return emptyList()
        RevWalk(r).use { walk ->
            tips.forEach { walk.markStart(walk.parseCommit(it)) }
            walk.map { it.name }
        }
    }

    @Synchronized
    fun read(): String = repo().use { r ->
        val head = r.resolve("$MAIN^{commit}") ?: return ""
        RevWalk(r).use { walk ->
            val tree = walk.parseCommit(head).tree
            TreeWalk.forPath(r, FILE, tree)?.use { tw -> String(r.open(tw.getObjectId(0)).bytes, Charsets.UTF_8) } ?: ""
        }
    }

    /** A bundle of our history minus the commits the peer has; null when there is nothing to send. */
    @Synchronized
    fun bundle(exclude: List<String>): ByteArray? = repo().use { r ->
        val head = r.resolve("$MAIN^{commit}") ?: return null
        val ours = commits().toSet()
        val have = exclude.filter { it in ours }
        if (head.name in have) return null
        RevWalk(r).use { walk ->
            val writer = BundleWriter(r)
            writer.include(MAIN, head)
            have.forEach { writer.assume(walk.parseCommit(ObjectId.fromString(it))) }
            val out = ByteArrayOutputStream()
            writer.writeBundle(NullProgressMonitor.INSTANCE, out)
            out.toByteArray()
        }
    }

    /** "up_to_date", "fast_forward", or "deferred" (diverged: a laptop merges it instead). */
    @Synchronized
    fun apply(bundle: ByteArray): String = repo().use { r ->
        TransportBundleStream(r, URIish("bundle:peer"), ByteArrayInputStream(bundle)).use { transport ->
            transport.fetch(NullProgressMonitor.INSTANCE, listOf(RefSpec("+$MAIN:$PEER_REF")))
        }
        val peer = r.resolve(PEER_REF) ?: throw IllegalStateException("the bundle had no history")
        val head = r.resolve("$MAIN^{commit}")
        RevWalk(r).use { walk ->
            val peerCommit = walk.parseCommit(peer)
            when {
                head == null -> setMain(r, peer).let { "fast_forward" }
                walk.isMergedInto(peerCommit, walk.parseCommit(head)) -> "up_to_date"
                walk.isMergedInto(walk.parseCommit(head), peerCommit) -> setMain(r, peer).let { "fast_forward" }
                else -> "deferred"
            }
        }
    }

    /** For the status screen: how many notes, when the memory last changed, when the server last synced it. */
    data class Summary(val notes: Int, val changedAtMs: Long?, val syncedAtMs: Long?)

    @Synchronized
    fun summary(): Summary {
        val changed = repo().use { r ->
            val head = r.resolve("$MAIN^{commit}") ?: return@use null
            RevWalk(r).use { walk -> walk.parseCommit(head).commitTime * 1000L }
        }
        val notes = notesOf(read()).size
        val synced = runCatching { File(dir, SYNCED_MARK).readText().trim().toLong() }.getOrNull()
        return Summary(notes, changed, synced)
    }

    /** One change to the memory, newest first in [history]. */
    data class Change(val id: String, val device: String, val atMs: Long, val message: String, val merge: Boolean)

    /** The memory's recent history (what `rigsby memory log` shows on a laptop). */
    @Synchronized
    fun history(limit: Int = 30): List<Change> = repo().use { r ->
        val head = r.resolve("$MAIN^{commit}") ?: return emptyList()
        RevWalk(r).use { walk ->
            walk.markStart(walk.parseCommit(head))
            walk.asSequence().take(limit).map { c ->
                Change(c.name.take(7), c.authorIdent.name.removeSuffix(" (Rigsby)"), c.commitTime * 1000L,
                    c.shortMessage, c.parentCount > 1)
            }.toList()
        }
    }

    /** The server compared or sent history just now. */
    @Synchronized
    fun markSynced() {
        repo().close()
        File(dir, SYNCED_MARK).writeText(System.currentTimeMillis().toString())
    }

    private fun setMain(r: Repository, id: ObjectId) {
        val update = r.updateRef(MAIN)
        update.setNewObjectId(id)
        update.setForceUpdate(true)
        update.update()
        if (r.exactRef(Constants.HEAD)?.target?.name != MAIN) r.updateRef(Constants.HEAD).link(MAIN)
    }

    companion object {
        const val FILE = "memory.md"
        const val BRANCH = "main"
        const val MAIN = "refs/heads/main"
        const val PEER_REF = "refs/rigsby/peer"
        private const val SYNCED_MARK = "rigsby-synced"

        /** The notes in memory.md, as rigsby_core/notes.py reads them: any non-empty line, without a
         *  leading "- " or "* " bullet; headings and HTML comments aren't notes. */
        fun notesOf(text: String): List<String> = text.lines().mapNotNull { raw ->
            var line = raw.trim()
            if (line.isEmpty() || line.startsWith("#") || line.startsWith("<!--")) return@mapNotNull null
            if (line.startsWith("- ") || line.startsWith("* ") || line == "-" || line == "*") line = line.drop(2).trim()
            line.ifEmpty { null }
        }

        @Volatile
        private var instance: MemoryReplica? = null

        /** The app's one replica, in filesDir/memory (shared by the server commands and the status screen). */
        fun get(context: android.content.Context): MemoryReplica = instance ?: synchronized(this) {
            instance ?: MemoryReplica(File(context.applicationContext.filesDir, "memory")).also { instance = it }
        }
    }
}
