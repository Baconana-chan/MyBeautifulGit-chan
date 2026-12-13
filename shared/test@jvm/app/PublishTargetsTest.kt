package org.baconana.mybeautifulgit_chan.app

import com.sun.net.httpserver.HttpServer
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.baconana.mybeautifulgit_chan.domain.forge.PublishTarget
import org.baconana.mybeautifulgit_chan.domain.forge.PublishTargetStatus
import org.baconana.mybeautifulgit_chan.git.GitBackend
import org.baconana.mybeautifulgit_chan.git.GitResult
import org.baconana.mybeautifulgit_chan.git.GitRunControl
import org.baconana.mybeautifulgit_chan.git.cli.CliGitBackend

class PublishTargetsTest {

    @Test
    fun `one branch goes to two remotes and only primary gets upstream`() = runBlocking {
        withRemotes { work, backend, controller, remotes ->
            val outcome = controller.publish(
                targets = listOf(
                    PublishTarget("origin", "origin", "main", primary = true),
                    PublishTarget("mirror", "mirror", "release", required = false),
                ),
                setUpstream = true,
            )

            assertNotNull(outcome)
            val detail = outcome.results.joinToString { "${it.target.remote}: ${it.message}" }
            assertEquals(2, outcome.succeeded.size, detail)
            assertTrue(outcome.ok, detail)
            assertEquals(
                listOf("main:main", "main:release"),
                outcome.results.map { it.refspec },
                detail,
            )
            assertEquals(
                "origin/main",
                backend.run(work.path, listOf("rev-parse", "--abbrev-ref", "main@{upstream}"))
                    .stdout.trim(),
            )
            assertTrue(
                backend.run(remotes.getValue("origin").path, listOf("rev-parse", "--verify", "refs/heads/main"))
                    .ok,
            )
            assertTrue(
                backend.run(remotes.getValue("mirror").path, listOf("rev-parse", "--verify", "refs/heads/release"))
                    .ok,
            )
            assertTrue(
                !backend.run(remotes.getValue("mirror").path, listOf("rev-parse", "--verify", "refs/heads/main"))
                    .ok,
            )
        }
    }

    @Test
    fun `a rejected optional target does not undo successful ones`() = runBlocking {
        withRemotes { work, backend, controller, remotes ->
            // An unrelated commit on the mirror makes git reject a non-fast-forward push.
            diverge(backend, work, remotes.getValue("mirror"))

            val outcome = controller.publish(
                targets = listOf(
                    PublishTarget("origin", "origin", "main", primary = true),
                    PublishTarget("mirror", "mirror", "main", required = false),
                ),
            )

            assertNotNull(outcome)
            val detail = outcome.results.joinToString { "${it.target.remote}: ${it.message}" }
            assertEquals(1, outcome.succeeded.size, detail)
            assertEquals(1, outcome.failed.size, detail)
            assertTrue(outcome.requiredFailed.isEmpty())
            assertTrue(outcome.ok)
            assertEquals("origin", outcome.succeeded.single().target.remote)
            assertEquals("mirror", outcome.failed.single().target.remote)
            assertEquals("main:main", outcome.failed.single().refspec)
            assertTrue(outcome.failed.single().message.isNotBlank())
            // The optional push failure must not leave a red banner behind.
            assertNull(controller.error)
        }
    }

    @Test
    fun `a rejected required target keeps the error banner`() = runBlocking {
        withRemotes { work, backend, controller, remotes ->
            diverge(backend, work, remotes.getValue("origin"))

            val outcome = controller.publish(
                targets = listOf(
                    PublishTarget("origin", "origin", "main", primary = true),
                    PublishTarget("mirror", "mirror", "main", required = false),
                ),
            )

            assertNotNull(outcome)
            assertEquals(1, outcome.failed.size)
            assertTrue(!outcome.ok)
            assertNotNull(controller.error)
        }
    }

    @Test
    fun `a run without a primary target is rejected before pushing`() = runBlocking {
        withRemotes { _, backend, controller, remotes ->
            val outcome = controller.publish(
                targets = listOf(PublishTarget("origin", "origin", "main")),
            )

            assertNull(outcome)
            assertNotNull(controller.error)
            assertTrue(
                !backend.run(remotes.getValue("origin").path, listOf("rev-parse", "--verify", "refs/heads/main"))
                    .ok,
            )
        }
    }

    @Test
    fun `a duplicate remote and destination pair is rejected with the pair in the message`() = runBlocking {
        withRemotes { _, backend, controller, remotes ->
            val outcome = controller.publish(
                targets = listOf(
                    PublishTarget("origin", "origin", "main", primary = true),
                    PublishTarget("origin-copy", "origin", "main", required = false),
                ),
            )

            assertNull(outcome)
            val message = assertNotNull(controller.error)
            assertTrue(message.contains("origin:main"), message)
            assertTrue(
                !backend.run(remotes.getValue("origin").path, listOf("rev-parse", "--verify", "refs/heads/main"))
                    .ok,
            )
        }
    }

    @Test
    fun `an invalid target is rejected before any remote is contacted`() = runBlocking {
        withRemotes { _, backend, controller, remotes ->
            val outcome = controller.publish(
                targets = listOf(PublishTarget("origin", "missing-remote", "main")),
            )

            assertNull(outcome)
            assertNotNull(controller.error)
            assertTrue(
                !backend.run(remotes.getValue("origin").path, listOf("rev-parse", "--verify", "refs/heads/main"))
                    .ok,
            )
        }
    }

    @Test
    fun `targets run sequentially and the journal keeps their order`() = runBlocking {
        withRemotes { work, backend, controller, remotes ->
            diverge(backend, work, remotes.getValue("mirror"))

            val outcome = controller.publish(
                targets = listOf(
                    PublishTarget("origin", "origin", "main", primary = true),
                    PublishTarget("mirror", "mirror", "main", required = false),
                    PublishTarget("backup", "backup", "release"),
                ),
            )

            assertNotNull(outcome)
            assertEquals(
                listOf("origin", "mirror", "backup"),
                outcome.results.map { it.target.remote },
            )
            assertEquals(
                listOf(
                    PublishTargetStatus.Succeeded,
                    PublishTargetStatus.Failed,
                    PublishTargetStatus.Succeeded,
                ),
                outcome.results.map { it.status },
            )

            val run = controller.loadPublishRuns().single()
            assertEquals(listOf("origin", "mirror", "backup"), run.results.map { it.remote })
            assertEquals(2, run.succeeded)
            assertEquals(1, run.failed)
            assertTrue(run.results.all { it.command.startsWith("git push") })
            assertEquals("main", run.sourceBranch)
        }
    }

    @Test
    fun `check targets reports an existing and a missing branch`() = runBlocking {
        withRemotes { _, _, controller, _ ->
            val published = controller.publish(
                targets = listOf(
                    PublishTarget("origin", "origin", "main", primary = true),
                ),
            )
            assertNotNull(published)
            assertTrue(published.ok)

            val checks = controller.checkPublishTargets(
                listOf(
                    PublishTarget("origin", "origin", "main", primary = true),
                    PublishTarget("backup", "backup", "release"),
                ),
            )

            assertEquals(2, checks.size)
            assertTrue(checks[0].reachable)
            assertTrue(checks[0].destinationExists)
            assertTrue(checks[1].reachable)
            assertTrue(!checks[1].destinationExists)
        }
    }

    @Test
    fun `invalid targets are rejected before ls-remote starts`() = runBlocking {
        withRemotes { _, backend, controller, _ ->
            val before = controller.log.map { it.text }
            val runCallsBefore = backend.runCalls.toList()
            val controlledCallsBefore = backend.controlledCalls.toList()

            val checks = controller.checkPublishTargets(
                listOf(
                    PublishTarget("missing-remote", "missing", "main", primary = true),
                    PublishTarget("bad-branch", "origin", "bad branch"),
                ),
            )

            assertEquals(2, checks.size)
            assertTrue(checks.all { it.invalid })
            assertTrue(checks.none { it.reachable })
            assertTrue(checks.all { it.message.isNotBlank() })
            assertTrue(checks.all { it.durationMs == 0L })
            assertEquals(before, controller.log.map { it.text })
            assertEquals(runCallsBefore, backend.runCalls)
            assertEquals(controlledCallsBefore, backend.controlledCalls)
            assertTrue(backend.controlledCalls.none { args -> "ls-remote" in args })
        }
    }

    @Test
    fun `an authentication failure is reported per target`() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            exchange.responseHeaders.add("WWW-Authenticate", "Basic realm=\"test\"")
            exchange.sendResponseHeaders(401, -1)
            exchange.close()
        }
        server.start()
        try {
            withRemotes { work, backend, controller, _ ->
                val url = "http://127.0.0.1:${server.address.port}/repo.git"
                assertTrue(backend.run(work.path, listOf("remote", "add", "auth", url)).ok)
                controller.refresh()

                val outcome = controller.publish(
                    targets = listOf(
                        PublishTarget("auth", "auth", "main", primary = true),
                    ),
                )

                val failure = assertNotNull(outcome).failed.single()
                assertTrue(!outcome.ok)
                assertTrue(failure.message.isNotBlank())
                assertTrue(
                    failure.message.contains("auth", ignoreCase = true) ||
                        failure.message.contains("401"),
                    failure.message,
                )
                assertEquals(1, controller.loadPublishRuns().single().failed)
            }
        } finally {
            server.stop(0)
        }
    }

    /** Pushes an unrelated main commit to [remote] so the next push is rejected. */
    private fun diverge(backend: GitBackend, work: File, remote: File) {
        val other = File(work.parentFile, "other-${remote.name}").apply { mkdirs() }
        assertTrue(backend.run(other.path, listOf("init", "-b", "main")).ok)
        assertTrue(backend.run(other.path, listOf("config", "user.name", "Other")).ok)
        assertTrue(backend.run(other.path, listOf("config", "user.email", "other@example.com")).ok)
        File(other, "foreign.txt").writeText("foreign\n")
        assertTrue(backend.run(other.path, listOf("add", "foreign.txt")).ok)
        assertTrue(backend.run(other.path, listOf("commit", "-m", "foreign")).ok)
        assertTrue(backend.run(other.path, listOf("push", remote.path, "main:main")).ok)
    }

    private suspend fun withRemotes(
        block: suspend (File, RecordingGitBackend, RepoController, Map<String, File>) -> Unit,
    ) {
        val root = Files.createTempDirectory("git-chan-publish").toFile()
        val work = File(root, "work").apply { mkdirs() }
        val origin = File(root, "origin.git").apply { mkdirs() }
        val mirror = File(root, "mirror.git").apply { mkdirs() }
        val backup = File(root, "backup.git").apply { mkdirs() }
        try {
            val backend = RecordingGitBackend(CliGitBackend())
            assertTrue(backend.run(origin.path, listOf("init", "--bare", "-b", "main")).ok)
            assertTrue(backend.run(mirror.path, listOf("init", "--bare", "-b", "main")).ok)
            assertTrue(backend.run(backup.path, listOf("init", "--bare", "-b", "main")).ok)
            assertTrue(backend.run(work.path, listOf("init", "-b", "main")).ok)
            assertTrue(backend.run(work.path, listOf("config", "user.name", "Git Chan Test")).ok)
            assertTrue(backend.run(work.path, listOf("config", "user.email", "test@example.com")).ok)
            assertTrue(backend.run(work.path, listOf("config", "commit.gpgsign", "false")).ok)
            File(work, "a.txt").writeText("one\n")
            assertTrue(backend.run(work.path, listOf("add", "a.txt")).ok)
            assertTrue(backend.run(work.path, listOf("commit", "-m", "initial")).ok)
            assertTrue(backend.run(work.path, listOf("remote", "add", "origin", origin.path)).ok)
            assertTrue(backend.run(work.path, listOf("remote", "add", "mirror", mirror.path)).ok)
            assertTrue(backend.run(work.path, listOf("remote", "add", "backup", backup.path)).ok)

            val repository = backend.open(work.path)
            val controller = RepoController(repository, backend, backend.version())
            controller.refresh()
            block(
                work,
                backend,
                controller,
                mapOf("origin" to origin, "mirror" to mirror, "backup" to backup),
            )
        } finally {
            root.deleteRecursively()
        }
    }
}

/** Records every raw git invocation so a test can prove that none happened. */
private class RecordingGitBackend(
    private val delegate: GitBackend,
) : GitBackend by delegate {
    val runCalls = mutableListOf<List<String>>()
    val controlledCalls = mutableListOf<List<String>>()

    override fun run(
        cwd: String?,
        args: List<String>,
        stdin: String?,
        timeoutSeconds: Long,
        environment: Map<String, String>,
    ): GitResult {
        runCalls += args
        return delegate.run(cwd, args, stdin, timeoutSeconds, environment)
    }

    override fun runControlled(
        cwd: String?,
        args: List<String>,
        stdin: String?,
        timeoutSeconds: Long,
        environment: Map<String, String>,
        control: GitRunControl,
    ): GitResult {
        controlledCalls += args
        return delegate.runControlled(cwd, args, stdin, timeoutSeconds, environment, control)
    }
}
