package org.baconana.mybeautifulgit_chan.platform

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.Locale
import java.util.Properties
import java.util.UUID
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeAccounts
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeConnection
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeConnectionState
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeProviders

/**
 * Global provider account metadata in `forge-connections.properties`.
 *
 * The file stores provider, host, login, scopes, state and the credential lookup
 * key. It never stores a token. The explicit active account per provider lives
 * here too, but it is only a UI selection: repository bindings decide API use.
 */
class ForgeAccountStore(
    val file: Path = AppPaths.forgeConnectionsFile(),
) {
    fun load(): ForgeAccounts {
        file.parent?.let(OwnerOnlyPermissions::restrictDirectory)
        if (!Files.isRegularFile(file)) return ForgeAccounts()
        OwnerOnlyPermissions.restrictFile(file)
        val properties = runCatching {
            Properties().apply { Files.newInputStream(file).use(::load) }
        }.getOrElse { return ForgeAccounts() }
        val schema = properties.getProperty(KEY_SCHEMA)?.trim()?.toIntOrNull()
        if (schema != null && schema > SCHEMA_VERSION) return ForgeAccounts()

        val connections = readCount(properties, "connection.count", MAX_CONNECTIONS).mapNotNull { index ->
            val prefix = "connection.$index."
            val id = safeId(properties.getProperty(prefix + "id")) ?: return@mapNotNull null
            val providerId = safeProviderId(properties.getProperty(prefix + "provider"))
                ?: return@mapNotNull null
            val host = safeHost(properties.getProperty(prefix + "host")) ?: return@mapNotNull null
            val account = safeAccount(properties.getProperty(prefix + "account"))
                ?: return@mapNotNull null
            val credentialKey = safeCredentialKey(properties.getProperty(prefix + "credentialKey"))
                ?: return@mapNotNull null
            ForgeConnection(
                id = id,
                providerId = providerId,
                host = host,
                account = account,
                displayName = safeDisplayName(properties.getProperty(prefix + "displayName")).orEmpty(),
                credentialKey = credentialKey,
                enabled = properties.booleanOr(prefix + "enabled", default = true),
                state = parseState(properties.getProperty(prefix + "state")),
                scopes = parseScopes(properties.getProperty(prefix + "scopes")),
                lastValidatedAt = properties.getProperty(prefix + "lastValidatedAt")
                    ?.trim()
                    ?.toLongOrNull()
                    ?.takeIf { it > 0 },
            )
        }.distinctBy { it.id }

        val active = mutableMapOf<String, String>()
        readCount(properties, "active.count", MAX_CONNECTIONS).forEach { index ->
            val prefix = "active.$index."
            val providerId = safeProviderId(properties.getProperty(prefix + "provider")) ?: return@forEach
            val connectionId = safeId(properties.getProperty(prefix + "connection")) ?: return@forEach
            val connection = connections.firstOrNull {
                it.id == connectionId && it.providerId.equals(providerId, ignoreCase = true)
            } ?: return@forEach
            if (active.keys.none { it.equals(providerId, ignoreCase = true) }) {
                active[providerId] = connection.id
            }
        }

        return ForgeAccounts(connections = connections, activeByProvider = active)
    }

    fun save(accounts: ForgeAccounts) {
        val parent = file.parent ?: return
        Files.createDirectories(parent)
        OwnerOnlyPermissions.restrictDirectory(parent)

        val connections = accounts.connections
            .mapNotNull(::normalized)
            .distinctBy { it.id }
            .take(MAX_CONNECTIONS)

        val properties = Properties()
        properties.setProperty(KEY_SCHEMA, SCHEMA_VERSION.toString())
        properties.setProperty("connection.count", connections.size.toString())
        connections.forEachIndexed { index, connection ->
            val prefix = "connection.$index."
            properties.setProperty(prefix + "id", connection.id)
            properties.setProperty(prefix + "provider", connection.providerId)
            properties.setProperty(prefix + "host", connection.host)
            properties.setProperty(prefix + "account", connection.account)
            connection.displayName.takeIf { it.isNotBlank() }
                ?.let { properties.setProperty(prefix + "displayName", it) }
            properties.setProperty(prefix + "credentialKey", connection.credentialKey)
            properties.setProperty(prefix + "enabled", connection.enabled.toString())
            properties.setProperty(prefix + "state", connection.state.name)
            if (connection.scopes.isNotEmpty()) {
                properties.setProperty(prefix + "scopes", connection.scopes.joinToString(","))
            }
            connection.lastValidatedAt?.let {
                properties.setProperty(prefix + "lastValidatedAt", it.toString())
            }
        }

        val active = accounts.activeByProvider.entries.mapNotNull { (providerId, connectionId) ->
            val provider = safeProviderId(providerId) ?: return@mapNotNull null
            val id = safeId(connectionId) ?: return@mapNotNull null
            val target = connections.firstOrNull {
                it.id == id && it.providerId.equals(provider, ignoreCase = true)
            } ?: return@mapNotNull null
            provider to target.id
        }.distinctBy { it.first.lowercase(Locale.ROOT) }
        properties.setProperty("active.count", active.size.toString())
        active.forEachIndexed { index, (providerId, connectionId) ->
            properties.setProperty("active.$index.provider", providerId)
            properties.setProperty("active.$index.connection", connectionId)
        }

        val temp = Files.createTempFile(parent, "forge-connections-", ".tmp")
        try {
            OwnerOnlyPermissions.restrictFile(temp)
            Files.newOutputStream(temp).use {
                properties.store(it, "MyBeautifulGit-chan provider accounts")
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

    private fun normalized(connection: ForgeConnection): ForgeConnection? {
        val id = safeId(connection.id) ?: return null
        val providerId = safeProviderId(connection.providerId) ?: return null
        val host = safeHost(connection.host) ?: return null
        val account = safeAccount(connection.account) ?: return null
        val credentialKey = safeCredentialKey(connection.credentialKey) ?: return null
        return connection.copy(
            id = id,
            providerId = providerId,
            host = host,
            account = account,
            displayName = safeDisplayName(connection.displayName).orEmpty(),
            credentialKey = credentialKey,
            scopes = connection.scopes
                .mapNotNull(::safeScope)
                .distinct()
                .take(MAX_SCOPES),
            lastValidatedAt = connection.lastValidatedAt?.takeIf { it > 0 },
        )
    }

    private fun readCount(properties: Properties, key: String, limit: Int): List<Int> {
        val count = properties.getProperty(key)?.trim()?.toIntOrNull()?.coerceIn(0, limit) ?: 0
        return (0 until count).toList()
    }

    private fun Properties.booleanOr(key: String, default: Boolean): Boolean {
        val value = getProperty(key)?.trim() ?: return default
        return value.equals("true", ignoreCase = true)
    }

    private fun parseState(value: String?): ForgeConnectionState {
        val clean = value?.trim().orEmpty()
        return ForgeConnectionState.entries
            .firstOrNull { it.name.equals(clean, ignoreCase = true) }
            ?: ForgeConnectionState.Configured
    }

    private fun parseScopes(value: String?): List<String> =
        value.orEmpty()
            .split(',')
            .mapNotNull(::safeScope)
            .distinct()
            .take(MAX_SCOPES)

    private fun safeId(value: String?): String? {
        val clean = value?.trim().orEmpty()
        if (clean.isEmpty() || clean.length > MAX_ID_CHARS) return null
        if (clean.any { !(it.isLetterOrDigit() || it == '-' || it == '_' || it == '.') }) return null
        return clean
    }

    private fun safeProviderId(value: String?): String? {
        val clean = value?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (clean.isEmpty() || clean.length > MAX_PROVIDER_CHARS) return null
        if (clean.any { !(it.isLetterOrDigit() || it == '-' || it == '_') }) return null
        return clean
    }

    private fun safeHost(value: String?): String? {
        val clean = value?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (clean.isEmpty() || clean.length > MAX_HOST_CHARS) return null
        if (clean.contains("://") || clean.contains('/') || clean.contains('@') || clean.contains(':')) {
            return null
        }
        if (clean.any { it.isWhitespace() || it.isISOControl() }) return null
        if (clean.any { !(it.isLetterOrDigit() || it == '.' || it == '-') }) return null
        return clean
    }

    private fun safeAccount(value: String?): String? {
        val clean = value?.trim().orEmpty()
        if (clean.isEmpty() || clean.length > MAX_ACCOUNT_CHARS) return null
        if (clean.any { it.isISOControl() }) return null
        return clean
    }

    private fun safeDisplayName(value: String?): String? {
        val clean = value?.trim().orEmpty()
        if (clean.isEmpty() || clean.length > MAX_DISPLAY_NAME_CHARS) return null
        if (clean.any { it.isISOControl() }) return null
        return clean
    }

    private fun safeCredentialKey(value: String?): String? {
        val clean = value?.trim().orEmpty()
        if (clean.isEmpty() || clean.length > MAX_CREDENTIAL_KEY_CHARS) return null
        if (clean.any {
                !(it.isLetterOrDigit() || it == '.' || it == '-' || it == '_' || it == '/' || it == ':')
            }
        ) {
            return null
        }
        return clean
    }

    private fun safeScope(value: String?): String? {
        val clean = value?.trim().orEmpty()
        if (clean.isEmpty() || clean.length > MAX_SCOPE_CHARS) return null
        if (clean.any {
                !(it.isLetterOrDigit() || it == ':' || it == '.' || it == '_' || it == '-')
            }
        ) {
            return null
        }
        return clean
    }

    companion object {
        const val SCHEMA_VERSION = 1
        const val MAX_CONNECTIONS = 64
        const val MAX_SCOPES = 32
        const val MAX_ID_CHARS = 80
        const val MAX_PROVIDER_CHARS = 40
        const val MAX_HOST_CHARS = 253
        const val MAX_ACCOUNT_CHARS = 160
        const val MAX_DISPLAY_NAME_CHARS = 120
        const val MAX_CREDENTIAL_KEY_CHARS = 240
        const val MAX_SCOPE_CHARS = 80
        const val KEY_SCHEMA = "schema.version"
    }
}

/**
 * Coordinates account metadata with the encrypted token store.
 *
 * `connect` never activates a repository adapter and never selects an account
 * implicitly. `setActive` only records the account the user picked for API
 * calls; the binding toggle in each repository remains the only activation.
 */
class ForgeAccountManager(
    private val store: ForgeAccountStore = ForgeAccountStore(),
    private val credentials: ForgeCredentialStore = ForgeCredentialStore(),
    private val now: () -> Long = System::currentTimeMillis,
    private val newId: () -> String = { UUID.randomUUID().toString() },
) {
    @Synchronized
    fun accounts(): ForgeAccounts = store.load()

    @Synchronized
    fun connect(
        providerId: String,
        host: String,
        account: String,
        token: String,
        displayName: String = "",
        scopes: List<String> = emptyList(),
    ): ForgeConnection {
        val provider = ForgeProviders.byId(providerId)
            ?: throw IllegalArgumentException("Unknown provider")
        val cleanHost = host.trim().lowercase(Locale.ROOT)
        require(provider.supports(cleanHost)) { "Provider does not serve this host" }
        val cleanAccount = account.trim()
        require(cleanAccount.isNotEmpty() && cleanAccount.length <= 160) { "Invalid account" }
        require(cleanAccount.none { it.isISOControl() }) { "Invalid account" }
        val cleanDisplay = displayName.trim()
        require(cleanDisplay.length <= 120 && cleanDisplay.none { it.isISOControl() }) {
            "Invalid display name"
        }

        val current = store.load()
        val duplicate = current.connections.any {
            it.providerId.equals(provider.id, ignoreCase = true) &&
                it.host.equals(cleanHost, ignoreCase = true) &&
                it.account.equals(cleanAccount, ignoreCase = true)
        }
        require(!duplicate) { "A connection for this account already exists" }

        val id = newId().trim()
        require(id.isNotEmpty() && current.byId(id) == null) { "Invalid connection id" }
        val credentialKey = "${provider.id}/$cleanHost/$id"
        val connection = ForgeConnection(
            id = id,
            providerId = provider.id,
            host = cleanHost,
            account = cleanAccount,
            displayName = cleanDisplay,
            credentialKey = credentialKey,
            enabled = true,
            state = ForgeConnectionState.Configured,
            scopes = scopes.map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(32),
        )

        credentials.put(credentialKey, token)
        try {
            store.save(current.withConnection(connection))
        } catch (failure: Throwable) {
            runCatching { credentials.remove(credentialKey) }
            throw failure
        }
        return connection
    }

    /** Removes metadata and the token; repository bindings stay and wait for re-auth. */
    @Synchronized
    fun remove(connectionId: String): Boolean {
        val current = store.load()
        val connection = current.byId(connectionId) ?: return false
        credentials.remove(connection.credentialKey)
        store.save(current.withoutConnection(connection.id))
        return true
    }

    @Synchronized
    fun setEnabled(connectionId: String, enabled: Boolean): ForgeConnection? =
        update(connectionId) { it.copy(enabled = enabled) }

    /** Explicit account selection; it does not activate any repository binding. */
    @Synchronized
    fun setActive(providerId: String, connectionId: String?): ForgeAccounts {
        val provider = ForgeProviders.byId(providerId)
            ?: throw IllegalArgumentException("Unknown provider")
        val current = store.load()
        if (connectionId == null) {
            return current.copy(
                activeByProvider = current.activeByProvider.filterKeys {
                    !it.equals(provider.id, ignoreCase = true)
                },
            ).also(store::save)
        }
        val connection = current.byId(connectionId)
            ?: throw IllegalArgumentException("Unknown connection")
        require(connection.providerId.equals(provider.id, ignoreCase = true)) {
            "Connection belongs to another provider"
        }
        val next = current.activeByProvider.filterKeys {
            !it.equals(provider.id, ignoreCase = true)
        } + (provider.id to connection.id)
        return current.copy(activeByProvider = next).also(store::save)
    }

    @Synchronized
    fun markVerified(
        connectionId: String,
        account: String? = null,
        scopes: List<String>? = null,
    ): ForgeConnection? = update(connectionId) { connection ->
        connection.copy(
            account = account?.trim()?.takeIf { it.isNotEmpty() } ?: connection.account,
            scopes = scopes?.map { it.trim() }?.filter { it.isNotEmpty() }?.distinct()
                ?.take(32) ?: connection.scopes,
            state = ForgeConnectionState.Verified,
            lastValidatedAt = now(),
        )
    }

    @Synchronized
    fun markExpired(connectionId: String): ForgeConnection? =
        update(connectionId) { it.copy(state = ForgeConnectionState.Expired) }

    @Synchronized
    fun markError(connectionId: String): ForgeConnection? =
        update(connectionId) { it.copy(state = ForgeConnectionState.Error) }

    @Synchronized
    fun reauthenticate(connectionId: String, token: String): ForgeConnection? {
        val current = store.load()
        val connection = current.byId(connectionId) ?: return null
        credentials.put(connection.credentialKey, token)
        return update(connectionId) {
            it.copy(state = ForgeConnectionState.Configured, lastValidatedAt = null)
        }
    }

    @Synchronized
    fun tokenFor(connectionId: String): String? {
        val connection = store.load().byId(connectionId) ?: return null
        return credentials.token(connection.credentialKey)
    }

    @Synchronized
    fun hasToken(connectionId: String): Boolean = tokenFor(connectionId) != null

    private fun update(
        connectionId: String,
        transform: (ForgeConnection) -> ForgeConnection,
    ): ForgeConnection? {
        val current = store.load()
        val connection = current.byId(connectionId) ?: return null
        val updated = transform(connection)
        store.save(current.withConnection(updated))
        return updated
    }
}
