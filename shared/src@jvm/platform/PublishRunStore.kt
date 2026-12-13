package org.baconana.mybeautifulgit_chan.platform

import org.baconana.mybeautifulgit_chan.domain.forge.PublishRun
import org.baconana.mybeautifulgit_chan.domain.forge.PublishRunEntry
import org.baconana.mybeautifulgit_chan.domain.redactUrlCredentials
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.StandardCopyOption
import java.util.Properties

/**
 * Per-repository publish journal in `git-chan/publish-runs.properties`.
 *
 * It stores the last [MAX_RUNS] runs with redacted commands and bounded
 * messages. It never stores tokens or URLs with credentials, and it is not an
 * undo log: a push that reached a remote is not rolled back.
 */
class PublishRunStore(
    val file: Path,
) {
    fun load(): List<PublishRun> {
        file.parent?.let(OwnerOnlyPermissions::restrictDirectory)
        if (!Files.isRegularFile(file)) return emptyList()
        OwnerOnlyPermissions.restrictFile(file)
        val properties = runCatching {
            Properties().apply { Files.newInputStream(file).use(::load) }
        }.getOrElse { return emptyList() }
        val schema = properties.getProperty(KEY_SCHEMA)?.trim()?.toIntOrNull()
        if (schema != null && schema > SCHEMA_VERSION) return emptyList()
        val count = properties.getProperty("run.count")?.trim()?.toIntOrNull()
            ?.coerceIn(0, MAX_RUNS) ?: 0
        return (0 until count).mapNotNull { index -> readRun(properties, index) }
    }

    fun record(run: PublishRun) {
        save((listOf(run) + load()).take(MAX_RUNS))
    }

    private fun readRun(properties: Properties, index: Int): PublishRun? {
        val prefix = "run.$index."
        val id = properties.getProperty(prefix + "id")?.trim()?.take(MAX_ID_CHARS).orEmpty()
        if (id.isEmpty()) return null
        val startedAt = properties.getProperty(prefix + "started")
            ?.toLongOrNull()?.coerceAtLeast(0) ?: 0
        val source = properties.getProperty(prefix + "source")?.trim()
            ?.take(MAX_BRANCH_CHARS).orEmpty()
        val results = readCount(properties, prefix + "result.count").mapNotNull { resultIndex ->
            readEntry(properties, "$prefix$resultIndex.")
        }
        return PublishRun(
            id = id,
            startedAtEpochMillis = startedAt,
            sourceBranch = source,
            setUpstream = properties.getProperty(prefix + "upstream")
                ?.equals("true", ignoreCase = true) == true,
            results = results,
        )
    }

    private fun readEntry(properties: Properties, prefix: String): PublishRunEntry? {
        val remote = properties.getProperty(prefix + "remote")?.trim()?.take(MAX_REMOTE_CHARS)
        if (remote.isNullOrEmpty()) return null
        return PublishRunEntry(
            remote = remote,
            refspec = properties.getProperty(prefix + "refspec").orEmpty().take(MAX_BRANCH_CHARS),
            command = properties.getProperty(prefix + "command").orEmpty().take(MAX_TEXT_CHARS),
            succeeded = properties.getProperty(prefix + "ok")?.equals("true", ignoreCase = true) == true,
            durationMs = properties.getProperty(prefix + "duration")?.toLongOrNull()
                ?.coerceAtLeast(0) ?: 0,
            message = properties.getProperty(prefix + "message").orEmpty().take(MAX_MESSAGE_CHARS),
        )
    }

    private fun save(runs: List<PublishRun>) {
        val parent = file.parent ?: return
        Files.createDirectories(parent)
        OwnerOnlyPermissions.restrictDirectory(parent)
        val properties = Properties()
        properties.setProperty(KEY_SCHEMA, SCHEMA_VERSION.toString())
        properties.setProperty("run.count", runs.size.toString())
        runs.forEachIndexed { index, run ->
            val prefix = "run.$index."
            properties.setProperty(prefix + "id", run.id.take(MAX_ID_CHARS))
            properties.setProperty(prefix + "started", run.startedAtEpochMillis.toString())
            properties.setProperty(prefix + "source", safe(run.sourceBranch, MAX_BRANCH_CHARS))
            properties.setProperty(prefix + "upstream", run.setUpstream.toString())
            properties.setProperty(prefix + "result.count", run.results.size.toString())
            run.results.forEachIndexed { resultIndex, entry ->
                val resultPrefix = "$prefix$resultIndex."
                properties.setProperty(resultPrefix + "remote", safe(entry.remote, MAX_REMOTE_CHARS))
                properties.setProperty(resultPrefix + "refspec", safe(entry.refspec, MAX_BRANCH_CHARS))
                properties.setProperty(resultPrefix + "command", safe(entry.command, MAX_TEXT_CHARS))
                properties.setProperty(resultPrefix + "ok", entry.succeeded.toString())
                properties.setProperty(resultPrefix + "duration", entry.durationMs.toString())
                properties.setProperty(resultPrefix + "message", safe(entry.message, MAX_MESSAGE_CHARS))
            }
        }

        val temp = Files.createTempFile(parent, "publish-runs-", ".tmp")
        try {
            OwnerOnlyPermissions.restrictFile(temp)
            Files.newOutputStream(temp).use { properties.store(it, "MyBeautifulGit-chan publish journal") }
            runCatching {
                Files.move(
                    temp,
                    file,
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE,
                )
            }.getOrElse {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING)
            }
            OwnerOnlyPermissions.restrictFile(file)
        } finally {
            Files.deleteIfExists(temp)
        }
    }

    private fun readCount(properties: Properties, key: String): List<Int> {
        val count = properties.getProperty(key)?.trim()?.toIntOrNull()?.coerceIn(0, MAX_RESULTS) ?: 0
        return (0 until count).toList()
    }

    private fun safe(value: String, limit: Int): String =
        value.lineSequence()
            .joinToString(" ") { redactUrlCredentials(it) }
            .filterNot { it.isISOControl() }
            .take(limit)

    companion object {
        const val SCHEMA_VERSION = 1
        const val FILE_NAME = "publish-runs.properties"
        const val DIRECTORY = "git-chan"
        const val KEY_SCHEMA = "schema.version"
        const val MAX_RUNS = 20
        const val MAX_RESULTS = 64
        const val MAX_ID_CHARS = 80
        const val MAX_REMOTE_CHARS = 120
        const val MAX_BRANCH_CHARS = 255
        const val MAX_TEXT_CHARS = 500
        const val MAX_MESSAGE_CHARS = 800

        fun forRepository(commonDir: String): PublishRunStore =
            PublishRunStore(Paths.get(commonDir, DIRECTORY, FILE_NAME))
    }
}
