package com.zhigzhog.vaultsync

import org.eclipse.jgit.api.CheckoutCommand
import org.eclipse.jgit.api.Git
import org.eclipse.jgit.api.ResetCommand
import org.eclipse.jgit.merge.MergeStrategy
import org.eclipse.jgit.revwalk.RevTree
import org.eclipse.jgit.transport.UsernamePasswordCredentialsProvider
import org.eclipse.jgit.treewalk.TreeWalk
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object GitSync {

    private val tsFmt = SimpleDateFormat("yyyy-MM-dd HHmm", Locale.US)

    /** All sync runs share one process-wide lock — a "Sync now" one-shot and
     *  the periodic worker would otherwise run concurrently and kill each
     *  other's index.lock. */
    private val MUTEX = java.util.concurrent.locks.ReentrantLock()

    class SyncResult(
        val summary: String,
        val conflicts: List<String> = emptyList(),
    )

    fun sync(v: VaultConfig, pat: String, deviceTag: String,
             log: (String) -> Unit = {}): SyncResult {
        val dir = File(v.path)
        val cp = if (pat.isBlank()) null
            else UsernamePasswordCredentialsProvider("x-access-token", pat)

        val gitDir = File(dir, ".git")
        var seedFromRemote = false
        val git = when {
            gitDir.isDirectory -> {
                log("opening repo"); Git.open(dir)
            }
            !dir.exists() || dir.listFiles()?.isEmpty() != false -> {
                dir.mkdirs()
                log("cloning ${v.remote}")
                Git.cloneRepository()
                    .setURI(v.remote)
                    .setDirectory(dir)
                    .setBranch("refs/heads/" + v.branch)
                    .apply { if (cp != null) setCredentialsProvider(cp) }
                    .setTransportConfigCallback { it.timeout = 300 }
                    .call()
            }
            else -> {
                // folder exists with files but no .git — init + seed from remote
                log("initializing repo in existing folder, seeding from remote")
                seedFromRemote = true
                Git.init().setDirectory(dir).setInitialBranch(v.branch).call()
            }
        }

        MUTEX.lock()
        try {
            return git.use { g ->
                if (seedFromRemote) seedRepo(g, v, cp, log)
                syncInner(g, v, dir, cp, deviceTag, log)
            }
        } finally {
            MUTEX.unlock()
        }
    }

    private fun seedRepo(g: Git, v: VaultConfig,
                         cp: UsernamePasswordCredentialsProvider?, log: (String) -> Unit) {
        ensureRemote(g, v)
        log("fetching origin/${v.branch}…")
        g.fetch()
            .apply { if (cp != null) setCredentialsProvider(cp) }
            .setRefSpecs(org.eclipse.jgit.transport.RefSpec(
                "+refs/heads/*:refs/remotes/origin/*"))
            .setTransportConfigCallback { it.timeout = 300 }
            .call()
        g.reset().setMode(ResetCommand.ResetType.HARD)
            .setRef("origin/" + v.branch).call()
        checkoutBranch(g, v.branch)
        log("seeded at origin/${v.branch}")
    }

    private fun syncInner(
        g: Git, v: VaultConfig, dir: File,
        cp: UsernamePasswordCredentialsProvider?, deviceTag: String,
        log: (String) -> Unit,
    ): SyncResult {
            val startedAt = System.currentTimeMillis()
            val conflicts = mutableListOf<String>()
            ensureRemote(g, v)
            checkoutBranch(g, v.branch)

            // 1. ONE worktree walk via status(), then targeted adds/rms —
            //    `git add .` + `git status` used to walk ~2k files TWICE.
            //    index.lock leftovers are healed inline.
            log("scanning worktree…")
            val st = statusWithLockHeal(g, dir, startedAt)
            val toAdd = st.modified + st.untracked
            val toRm = st.missing
            if (toAdd.isNotEmpty()) {
                log("staging ${toAdd.size} new/changed…")
                g.add().apply { toAdd.forEach { addFilepattern(it) } }.call()
            }
            if (toRm.isNotEmpty()) {
                g.rm().apply { toRm.forEach { addFilepattern(it) } }.call()
            }
            val staged = toAdd.isNotEmpty() || toRm.isNotEmpty() ||
                st.added.isNotEmpty() || st.changed.isNotEmpty() || st.removed.isNotEmpty()
            log("staged: +${st.untracked.size} ~${st.modified.size} -${toRm.size}")
            var committed = false
            if (staged) {
                val c = g.commit()
                    .setMessage("vault sync (${deviceTag}): ${tsFmt.format(Date())}")
                    .setAllowEmpty(false)
                    .call()
                committed = true
                log("committed ${c.name.take(8)}")
            } else {
                log("nothing to commit")
            }

            // 2. pull (fetch + merge)
            log("fetching + merging origin/${v.branch}…")
            val pull = g.pull()
                .apply { if (cp != null) setCredentialsProvider(cp) }
                .setRemoteBranchName(v.branch)
                .setStrategy(MergeStrategy.RECURSIVE)
                .setTransportConfigCallback { it.timeout = 300 }
                .call()
            val mr = pull.mergeResult

            if (mr != null && !mr.mergeStatus.isSuccessful) {
                // conflict: park OURS as a "(conflict ts)" copy, take THEIRS,
                // then commit the merge. Nothing is ever lost or corrupted.
                log("merge conflict — parking local copies")
                val bad = mr.conflicts?.keys ?: mr.failingPaths?.keys ?: emptySet()
                for (p in bad) {
                    log("  conflict: $p")
                    parkOursCopy(g, dir, p)
                    g.checkout()
                        .setStage(CheckoutCommand.Stage.THEIRS)
                        .addPath(p)
                        .call()
                    g.add().addFilepattern(p).call()
                    conflicts += p
                }
                if (conflicts.isNotEmpty()) {
                    g.commit().setMessage("merge: resolve ${conflicts.size} conflict(s) (remote wins, local parked)").call()
                } else {
                    // unresolvable state (e.g. checkout problems) — back off cleanly
                    g.reset().setMode(ResetCommand.ResetType.HARD).call()
                    return SyncResult("merge failed — reset to last commit, retry next cycle")
                }
            }

            // 3. push
            log("pushing…")
            val pushRes = g.push()
                .apply { if (cp != null) setCredentialsProvider(cp) }
                .setTransportConfigCallback { it.timeout = 300 }
                .call()
            val rejected = pushRes.flatMap { it.remoteUpdates }.any {
                it.status == org.eclipse.jgit.transport.RemoteRefUpdate.Status.REJECTED_NONFASTFORWARD ||
                it.status == org.eclipse.jgit.transport.RemoteRefUpdate.Status.REJECTED_OTHER_REASON
            }
            if (rejected) {
                return SyncResult("push rejected (non-fast-forward) — will merge next cycle", conflicts)
            }

            val mergeNote = when {
                mr == null -> ""
                mr.mergeStatus == org.eclipse.jgit.api.MergeResult.MergeStatus.ALREADY_UP_TO_DATE -> ""
                else -> ", merged ${mr.mergeStatus}"
            }
            return SyncResult(
                (if (committed) "committed" else "no local changes") + mergeNote +
                    if (conflicts.isNotEmpty()) ", ${conflicts.size} conflict(s) parked" else "",
                conflicts,
            )
    }

    private fun statusWithLockHeal(g: Git, dir: File, startedAt: Long) =
        try {
            g.status().call()
        } catch (e: Exception) {
            // The mutex serializes OUR runs, so any lock that predates this
            // run is stranded (a killed run or a leaked DirCache) — safe to
            // delete. A lock from another live process would be newer.
            val lock = File(dir, ".git/index.lock")
            if (!lock.exists() || lock.lastModified() >= startedAt) throw e
            lock.delete()
            g.status().call()
        }

    private fun ensureRemote(g: Git, v: VaultConfig) {
        val cfg = g.repository.config
        // /sdcard is FUSE: no exec bits, coarse mtimes. Minimal stat checks
        // stop JGit from re-hashing all ~1.7k part zips every run.
        var dirty = false
        for ((k, kv) in listOf(
            "filemode" to "false", "symlinks" to "false",
            "checkStat" to "minimal", "trustctime" to "false",
        )) {
            if (cfg.getString("core", null, k) != kv) {
                cfg.setString("core", null, k, kv); dirty = true
            }
        }
        if (dirty) cfg.save()
        if (cfg.getString("remote", "origin", "url") != v.remote) {
            cfg.setString("remote", "origin", "url", v.remote)
            cfg.setString(
                "remote", "origin", "fetch",
                "+refs/heads/*:refs/remotes/origin/*",
            )
            cfg.save()
        }
        if (cfg.getString("branch", v.branch, "remote") == null) {
            cfg.setString("branch", v.branch, "remote", "origin")
            cfg.setString("branch", v.branch, "merge", "refs/heads/" + v.branch)
            cfg.save()
        }
    }

    private fun checkoutBranch(g: Git, branch: String) {
        if (g.repository.branch != branch) {
            val exists = g.branchList().call().any { it.name == "refs/heads/$branch" }
            val cmd = g.checkout().setName(branch)
            if (!exists) {
                cmd.setCreateBranch(true)
                    .setStartPoint("origin/$branch")
            }
            cmd.call()
        }
    }

    /** Save the local (HEAD) version of a conflicted path beside the file as
     *  `name (conflict <ts>).ext`. */
    private fun parkOursCopy(g: Git, dir: File, path: String) {
        try {
            val repo = g.repository
            val head: RevTree = repo.parseCommit(repo.resolve("HEAD")).tree
            val tw = TreeWalk.forPath(repo, path, head) ?: return
            val blob = repo.open(tw.getObjectId(0))
            val f = File(dir, path)
            val stamped = File(
                f.parentFile,
                "${f.nameWithoutExtension} (conflict ${tsFmt.format(Date())}).${f.extension}",
            )
            stamped.outputStream().use { blob.copyTo(it) }
        } catch (_: Exception) {
            // parking is best-effort — resolution still proceeds
        }
    }
}
