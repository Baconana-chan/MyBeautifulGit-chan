package org.baconana.mybeautifulgit_chan.platform

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.baconana.mybeautifulgit_chan.domain.forge.PublishRun
import org.baconana.mybeautifulgit_chan.domain.forge.PublishRunEntry

class PublishRunStoreTest {
    @Test
    fun `keeps newest first and redacts credentials`() {
        val directory = Files.createTempDirectory("git-chan-publish-runs").toFile()
        try {
            val store = PublishRunStore(directory.toPath().resolve("publish-runs.properties"))
            store.record(
                run(
                    id = "old",
                    remote = "https://alice:hunter2@example.com/repo.git",
                    command = "git push https://alice:hunter2@example.com/repo.git main:main",
                    message = "fatal: could not read https://alice:hunter2@example.com/repo.git",
                ),
            )
            store.record(run(id = "new", remote = "origin", command = "git push origin main:main"))

            val runs = store.load()
            assertEquals(listOf("new", "old"), runs.map { it.id })
            val old = runs[1]
            val entry = old.results.single()
            assertTrue(!entry.command.contains("hunter2"))
            assertTrue(!entry.message.contains("hunter2"))
            assertTrue(entry.message.contains("example.com"))
            assertEquals(1, old.failed)
            assertEquals(0, runs.first().failed)
        } finally {
            directory.deleteRecursively()
        }
    }

    private fun run(
        id: String,
        remote: String,
        command: String,
        message: String = "",
    ) = PublishRun(
        id = id,
        startedAtEpochMillis = 1_700_000_000_000,
        sourceBranch = "main",
        setUpstream = true,
        results = listOf(
            PublishRunEntry(
                remote = remote,
                refspec = "main:main",
                command = command,
                succeeded = message.isEmpty(),
                durationMs = 42,
                message = message,
            ),
        ),
    )
}
