package org.baconana.mybeautifulgit_chan.platform

import org.baconana.mybeautifulgit_chan.domain.PushForce
import org.baconana.mybeautifulgit_chan.domain.forge.AdapterMode
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeCapability
import org.baconana.mybeautifulgit_chan.domain.forge.PublishRequest
import org.baconana.mybeautifulgit_chan.domain.forge.PublishTarget
import org.baconana.mybeautifulgit_chan.domain.forge.RepoAdapterBinding
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.StandardCopyOption
import java.util.Properties

/**
 * Per-repository adapter settings: activated bindings and publish targets.
 *
 * The file lives in the common Git directory (`git-chan/adapters.properties`),
 * so linked worktrees share one copy and the settings never travel with a
 * clone. It contains remote names and a normalised identity, never URLs with
 * credentials and never tokens: provider secrets belong to the encrypted
 * account store, push credentials to the Git credential helper or SSH agent.
 */
class AdapterStore(
    val file: Path,
) {
    fun load(): AdapterSettings {
        file.parent?.let(OwnerOnlyPermissions::restrictDirectory)
        if (!Files.isRegularFile(file)) return AdapterSettings()
        OwnerOnlyPermissions.restrictFile(file)
        val properties = runCatching {
            Properties().apply { Files.newInputStream(file).use(::load) }
        }.getOrElse { return AdapterSettings() }
        val schema = properties.getProperty(KEY_SCHEMA)?.trim()?.toIntOrNull()
        // Future schemas are left alone instead of being half-read.
        if (schema != null && schema > SCHEMA_VERSION) return AdapterSettings()

        val bindings = readCount(properties, "binding.count", MAX_BINDINGS).mapNotNull { index ->
            val prefix = "binding.$index."
            val id = properties.getProperty(prefix + "id")?.trim().orEmpty()
            val remote = properties.getProperty(prefix + "remote")?.trim().orEmpty()
            if (id.isEmpty() || remote.isEmpty() || !safeName(remote)) return@mapNotNull null
            RepoAdapterBinding(
                id = id.take(MAX_ID_CHARS),
                connectionId = properties.getProperty(prefix + "connectionId")
                    ?.trim()?.takeIf { it.isNotEmpty() }?.take(MAX_ID_CHARS),
                remote = remote.take(MAX_REMOTE_CHARS),
                remoteIdentity = safeIdentity(properties.getProperty(prefix + "identity")),
                active = properties.boolean(prefix + "active"),
                mode = parseMode(properties.getProperty(prefix + "mode")),
                capabilities = parseCapabilities(properties.getProperty(prefix + "capabilities")),
                confirmedCapabilities = parseCapabilities(properties.getProperty(prefix + "confirmed")),
            )
        }.distinctBy { it.id }

        val targets = mutableListOf<PublishTarget>()
        var primarySeen = false
        readCount(properties, "target.count", MAX_TARGETS).forEach { index ->
            val prefix = "target.$index."
            val id = properties.getProperty(prefix + "id")?.trim().orEmpty()
            val remote = properties.getProperty(prefix + "remote")?.trim().orEmpty()
            val destination = properties.getProperty(prefix + "destination")?.trim().orEmpty()
            if (id.isEmpty() || remote.isEmpty() || destination.isEmpty()) return@forEach
            if (!safeName(remote)) return@forEach
            if (targets.any { it.id == id }) return@forEach
            val requestedPrimary = properties.boolean(prefix + "primary")
            val primary = requestedPrimary && !primarySeen
            if (primary) primarySeen = true
            targets += PublishTarget(
                id = id.take(MAX_ID_CHARS),
                remote = remote.take(MAX_REMOTE_CHARS),
                destinationBranch = destination.take(MAX_BRANCH_CHARS),
                force = parseForce(properties.getProperty(prefix + "force")),
                pushTags = properties.boolean(prefix + "tags"),
                required = properties.booleanOr(prefix + "required", default = true),
                primary = primary,
                bindingId = properties.getProperty(prefix + "bindingId")
                    ?.trim()?.takeIf { it.isNotEmpty() }?.take(MAX_ID_CHARS),
            )
        }

        return AdapterSettings(
            bindings = bindings,
            publishTargets = targets,
            setUpstream = properties.boolean(KEY_UPSTREAM),
            publishTimeoutSeconds = properties.getProperty(KEY_PUBLISH_TIMEOUT)
                ?.toLongOrNull()
                ?.coerceIn(PublishRequest.MIN_TIMEOUT_SECONDS, PublishRequest.MAX_TIMEOUT_SECONDS)
                ?: PublishRequest.DEFAULT_TIMEOUT_SECONDS,
            cacheTtlSeconds = properties.getProperty(KEY_CACHE_TTL)
                ?.toLongOrNull()
                ?.coerceIn(MIN_CACHE_TTL_SECONDS, MAX_CACHE_TTL_SECONDS)
                ?: DEFAULT_CACHE_TTL_SECONDS,
            prBaseBranch = safeBranch(properties.getProperty(KEY_PR_BASE)).orEmpty(),
            prDraft = properties.boolean(KEY_PR_DRAFT),
            prTitleTemplate = template(properties.getProperty(KEY_PR_TITLE)),
            prBodyTemplate = template(properties.getProperty(KEY_PR_BODY)),
        )
    }

    fun save(settings: AdapterSettings) {
        val parent = file.parent ?: return
        Files.createDirectories(parent)
        OwnerOnlyPermissions.restrictDirectory(parent)
        val properties = Properties()
        properties.setProperty(KEY_SCHEMA, SCHEMA_VERSION.toString())
        properties.setProperty(KEY_UPSTREAM, settings.setUpstream.toString())
        properties.setProperty(
            KEY_PUBLISH_TIMEOUT,
            settings.publishTimeoutSeconds
                .coerceIn(PublishRequest.MIN_TIMEOUT_SECONDS, PublishRequest.MAX_TIMEOUT_SECONDS)
                .toString(),
        )
        properties.setProperty(
            KEY_CACHE_TTL,
            settings.cacheTtlSeconds.coerceIn(MIN_CACHE_TTL_SECONDS, MAX_CACHE_TTL_SECONDS).toString(),
        )
        safeBranch(settings.prBaseBranch)?.let { properties.setProperty(KEY_PR_BASE, it) }
        properties.setProperty(KEY_PR_DRAFT, settings.prDraft.toString())
        template(settings.prTitleTemplate).takeIf { it.isNotEmpty() }
            ?.let { properties.setProperty(KEY_PR_TITLE, it) }
        template(settings.prBodyTemplate).takeIf { it.isNotEmpty() }
            ?.let { properties.setProperty(KEY_PR_BODY, it) }
        val bindings = settings.bindings
            .filter { it.id.isNotBlank() && it.remote.isNotBlank() && safeName(it.remote) }
            .distinctBy { it.id }
            .take(MAX_BINDINGS)
        properties.setProperty("binding.count", bindings.size.toString())
        bindings.forEachIndexed { index, binding ->
            val prefix = "binding.$index."
            properties.setProperty(prefix + "id", binding.id.take(MAX_ID_CHARS))
            binding.connectionId?.let { properties.setProperty(prefix + "connectionId", it.take(MAX_ID_CHARS)) }
            properties.setProperty(prefix + "remote", binding.remote.take(MAX_REMOTE_CHARS))
            safeIdentity(binding.remoteIdentity)?.let { properties.setProperty(prefix + "identity", it) }
            properties.setProperty(prefix + "active", binding.active.toString())
            properties.setProperty(prefix + "mode", binding.mode.name)
            properties.setProperty(
                prefix + "capabilities",
                binding.capabilities.joinToString(",") { it.name },
            )
            properties.setProperty(
                prefix + "confirmed",
                binding.confirmedCapabilities.joinToString(",") { it.name },
            )
        }
        val targets = settings.publishTargets
            .filter { it.id.isNotBlank() && it.remote.isNotBlank() && safeName(it.remote) }
            .filter { it.destinationBranch.isNotBlank() }
            .distinctBy { it.id }
            .take(MAX_TARGETS)
        properties.setProperty("target.count", targets.size.toString())
        var primaryWritten = false
        targets.forEachIndexed { index, target ->
            val prefix = "target.$index."
            properties.setProperty(prefix + "id", target.id.take(MAX_ID_CHARS))
            properties.setProperty(prefix + "remote", target.remote.take(MAX_REMOTE_CHARS))
            properties.setProperty(prefix + "destination", target.destinationBranch.take(MAX_BRANCH_CHARS))
            properties.setProperty(prefix + "force", target.force.name)
            properties.setProperty(prefix + "tags", target.pushTags.toString())
            properties.setProperty(prefix + "required", target.required.toString())
            val primary = target.primary && !primaryWritten
            if (primary) primaryWritten = true
            properties.setProperty(prefix + "primary", primary.toString())
            target.bindingId?.let { properties.setProperty(prefix + "bindingId", it.take(MAX_ID_CHARS)) }
        }

        val temp = Files.createTempFile(parent, "adapters-", ".tmp")
        try {
            OwnerOnlyPermissions.restrictFile(temp)
            Files.newOutputStream(temp).use {
                properties.store(it, "MyBeautifulGit-chan adapter settings")
            }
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

    private fun readCount(properties: Properties, key: String, limit: Int): List<Int> {
        val count = properties.getProperty(key)?.trim()?.toIntOrNull()?.coerceIn(0, limit) ?: 0
        return (0 until count).toList()
    }

    private fun Properties.boolean(key: String): Boolean =
        getProperty(key)?.trim()?.equals("true", ignoreCase = true) == true

    private fun Properties.booleanOr(key: String, default: Boolean): Boolean {
        val value = getProperty(key)?.trim() ?: return default
        return value.equals("true", ignoreCase = true)
    }

    private fun parseMode(value: String?): AdapterMode =
        AdapterMode.entries.firstOrNull { it.name.equals(value?.trim(), ignoreCase = true) }
            ?: AdapterMode.PushOnly

    private fun parseForce(value: String?): PushForce {
        val normalized = value?.trim().orEmpty()
        PushForce.entries.firstOrNull { it.name.equals(normalized, ignoreCase = true) }?.let { return it }
        return when (normalized) {
            "--force-with-lease" -> PushForce.Lease
            "--force" -> PushForce.Force
            else -> PushForce.None
        }
    }

    private fun safeBranch(value: String?): String? {
        val clean = value?.trim() ?: return null
        if (clean.isEmpty() || clean.length > MAX_BRANCH_CHARS) return null
        if (clean.any { it.isWhitespace() || it.isISOControl() }) return null
        return clean
    }

    private fun template(value: String?): String =
        value?.trim()?.take(MAX_TEMPLATE_CHARS).orEmpty()

    private fun parseCapabilities(value: String?): Set<ForgeCapability> =
        value.orEmpty()
            .split(',')
            .mapNotNull { name ->
                ForgeCapability.entries.firstOrNull { it.name.equals(name.trim(), ignoreCase = true) }
            }
            .toSet()

    /** A remote name is an argument, never a URL or an option. */
    private fun safeName(value: String): Boolean =
        value.isNotBlank() &&
            !value.startsWith("-") &&
            value.none { it.isWhitespace() || it.isISOControl() }

    /** Store only `host/owner/repo`; credentials or URLs are dropped. */
    private fun safeIdentity(value: String?): String? {
        val clean = value?.trim() ?: return null
        if (clean.isEmpty() || clean.length > MAX_IDENTITY_CHARS) return null
        if (clean.contains('@') || clean.contains(':') || clean.contains("://")) return null
        if (clean.any { it.isWhitespace() || it.isISOControl() }) return null
        if (clean.any { !(it.isLetterOrDigit() || it == '.' || it == '-' || it == '_' || it == '/') }) {
            return null
        }
        return clean
    }

    companion object {
        const val SCHEMA_VERSION = 1
        const val DIRECTORY = "git-chan"
        const val FILE_NAME = "adapters.properties"
        const val KEY_SCHEMA = "schema.version"
        const val KEY_UPSTREAM = "publish.setUpstream"
        const val KEY_PUBLISH_TIMEOUT = "publish.timeout"
        const val KEY_CACHE_TTL = "api.cacheTtl"
        const val KEY_PR_BASE = "api.prBase"
        const val KEY_PR_DRAFT = "api.prDraft"
        const val KEY_PR_TITLE = "api.prTitle"
        const val KEY_PR_BODY = "api.prBody"
        const val DEFAULT_CACHE_TTL_SECONDS = 300L
        const val MIN_CACHE_TTL_SECONDS = 30L
        const val MAX_CACHE_TTL_SECONDS = 3_600L
        const val MAX_TEMPLATE_CHARS = 4_000
        const val MAX_BINDINGS = 64
        const val MAX_TARGETS = 64
        const val MAX_ID_CHARS = 80
        const val MAX_REMOTE_CHARS = 120
        const val MAX_BRANCH_CHARS = 255
        const val MAX_IDENTITY_CHARS = 300

        fun forRepository(commonDir: String): AdapterStore =
            AdapterStore(Paths.get(commonDir, DIRECTORY, FILE_NAME))
    }
}

/** Adapter state for one repository; global connections live in app config. */
data class AdapterSettings(
    val bindings: List<RepoAdapterBinding> = emptyList(),
    val publishTargets: List<PublishTarget> = emptyList(),
    val setUpstream: Boolean = false,
    val publishTimeoutSeconds: Long = PublishRequest.DEFAULT_TIMEOUT_SECONDS,
    val cacheTtlSeconds: Long = 300,
    val prBaseBranch: String = "",
    val prDraft: Boolean = false,
    val prTitleTemplate: String = "",
    val prBodyTemplate: String = "",
)
