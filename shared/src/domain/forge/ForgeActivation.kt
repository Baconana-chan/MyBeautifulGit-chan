package org.baconana.mybeautifulgit_chan.domain.forge

import org.baconana.mybeautifulgit_chan.domain.parseRemoteUrl

/**
 * Why a binding is or is not allowed to talk to a provider. The distinction
 * between a connected account and an active binding is deliberate: a connection
 * is global, while API access exists only for an explicitly activated binding in
 * one repository.
 */
enum class ForgeBindingState {
    PushOnly,
    Inactive,
    Active,
    RemoteMissing,
    RemoteChanged,
    ConnectionMissing,
    ConnectionDisabled,
    ConnectionExpired,
    ConnectionError,
    ProviderUnknown,
    NoCapabilities,
}

enum class ForgeRemoteState {
    /** The caller did not supply the current remote, so no comparison is made. */
    Unknown,
    /** The named remote no longer exists, for example after a rename. */
    Missing,
    Matches,
    /** The remote resolves to a different host/owner/repo than the binding saved. */
    Changed,
}

enum class ForgeBindingIssue {
    None,
    PushOnly,
    BindingDisabled,
    RemoteMissing,
    RemoteChanged,
    MissingConnection,
    ConnectionDisabled,
    ConnectionExpired,
    ConnectionError,
    UnknownProvider,
    NoCapabilities,
}

data class ForgeBindingStatus(
    val binding: RepoAdapterBinding,
    val state: ForgeBindingState,
    val issue: ForgeBindingIssue = ForgeBindingIssue.None,
    val connection: ForgeConnection? = null,
    val provider: ForgeProvider? = null,
    val capabilities: Set<ForgeCapability> = emptySet(),
    val pendingConfirmation: Set<ForgeCapability> = emptySet(),
) {
    val isActive: Boolean get() = state == ForgeBindingState.Active

    /** API access needs an active binding, a usable connection and capabilities. */
    val usesProviderApi: Boolean
        get() = isActive && capabilities.isNotEmpty()
}

/**
 * Resolves one repository binding against the global connection list.
 *
 * Order matters: push-only is always push-only, an inactive binding never
 * becomes active just because a connection exists, and expired or disabled
 * connections stop API access without deleting the binding.
 */
fun resolveAdapterBinding(
    binding: RepoAdapterBinding,
    connection: ForgeConnection?,
    provider: ForgeProvider? = connection?.let { ForgeProviders.byId(it.providerId) },
    remoteState: ForgeRemoteState = ForgeRemoteState.Unknown,
): ForgeBindingStatus {
    fun status(
        state: ForgeBindingState,
        issue: ForgeBindingIssue,
        conn: ForgeConnection? = connection,
        prov: ForgeProvider? = provider,
        capabilities: Set<ForgeCapability> = emptySet(),
        pending: Set<ForgeCapability> = emptySet(),
    ) = ForgeBindingStatus(
        binding = binding,
        state = state,
        issue = issue,
        connection = conn,
        provider = prov,
        capabilities = capabilities,
        pendingConfirmation = pending,
    )

    if (binding.mode == AdapterMode.PushOnly) {
        return status(ForgeBindingState.PushOnly, ForgeBindingIssue.PushOnly)
    }
    if (remoteState == ForgeRemoteState.Missing) {
        return status(ForgeBindingState.RemoteMissing, ForgeBindingIssue.RemoteMissing)
    }
    if (remoteState == ForgeRemoteState.Changed) {
        return status(ForgeBindingState.RemoteChanged, ForgeBindingIssue.RemoteChanged)
    }
    if (!binding.active) {
        return status(ForgeBindingState.Inactive, ForgeBindingIssue.BindingDisabled)
    }
    if (connection == null) {
        return status(
            state = ForgeBindingState.ConnectionMissing,
            issue = ForgeBindingIssue.MissingConnection,
            prov = null,
        )
    }
    if (provider == null || !provider.id.equals(connection.providerId, ignoreCase = true)) {
        return status(ForgeBindingState.ProviderUnknown, ForgeBindingIssue.UnknownProvider)
    }
    if (!connection.enabled) {
        return status(ForgeBindingState.ConnectionDisabled, ForgeBindingIssue.ConnectionDisabled)
    }
    when (connection.state) {
        ForgeConnectionState.Expired ->
            return status(ForgeBindingState.ConnectionExpired, ForgeBindingIssue.ConnectionExpired)
        ForgeConnectionState.Error ->
            return status(ForgeBindingState.ConnectionError, ForgeBindingIssue.ConnectionError)
        else -> Unit
    }

    val plan = planAdapterBinding(
        mode = binding.mode,
        selected = binding.capabilities,
        supported = provider.capabilities,
        confirmed = binding.confirmedCapabilities,
    )
    if (plan.capabilities.isEmpty()) {
        return status(
            state = ForgeBindingState.NoCapabilities,
            issue = ForgeBindingIssue.NoCapabilities,
            pending = plan.pendingConfirmation,
        )
    }
    return status(
        state = ForgeBindingState.Active,
        issue = ForgeBindingIssue.None,
        capabilities = plan.capabilities,
        pending = plan.pendingConfirmation,
    )
}

/**
 * Compares the saved `host/owner/repo` identity with the current remote URL.
 * A binding without a saved identity is treated as a legacy binding and is
 * allowed once; the caller backfills the identity on the next save.
 */
fun RepoAdapterBinding.remoteState(currentUrl: String?): ForgeRemoteState {
    if (currentUrl.isNullOrBlank()) return ForgeRemoteState.Missing
    val currentIdentity = parseRemoteUrl(currentUrl).fullName
    val saved = remoteIdentity?.trim()?.takeIf { it.isNotEmpty() }
        ?: return ForgeRemoteState.Unknown
    return if (currentIdentity == saved) ForgeRemoteState.Matches else ForgeRemoteState.Changed
}

fun ForgeAccounts.resolveBinding(
    binding: RepoAdapterBinding,
    remoteState: ForgeRemoteState = ForgeRemoteState.Unknown,
): ForgeBindingStatus =
    resolveAdapterBinding(
        binding = binding,
        connection = byId(binding.connectionId),
        remoteState = remoteState,
    )

/** Only these bindings may make provider API requests. */
fun resolveActiveBindings(
    accounts: ForgeAccounts,
    bindings: Collection<RepoAdapterBinding>,
): List<ForgeBindingStatus> =
    bindings.map { accounts.resolveBinding(it) }.filter { it.usesProviderApi }

/**
 * Global provider accounts. [activeByProvider] is an explicit UI selection and
 * never activates anything by itself: repository bindings decide that.
 */
data class ForgeAccounts(
    val connections: List<ForgeConnection> = emptyList(),
    val activeByProvider: Map<String, String> = emptyMap(),
) {
    fun byId(id: String?): ForgeConnection? {
        val key = id?.trim().orEmpty()
        if (key.isEmpty()) return null
        return connections.firstOrNull { it.id == key }
    }

    fun forProvider(providerId: String): List<ForgeConnection> {
        val id = providerId.trim()
        if (id.isEmpty()) return emptyList()
        return connections.filter { it.providerId.equals(id, ignoreCase = true) }
    }

    /** Explicitly selected account, if it still exists and belongs to the provider. */
    fun activeFor(providerId: String): ForgeConnection? {
        val id = providerId.trim()
        if (id.isEmpty()) return null
        val selected = activeByProvider[id]
            ?: activeByProvider.entries.firstOrNull { it.key.equals(id, ignoreCase = true) }?.value
        return byId(selected)?.takeIf { it.providerId.equals(id, ignoreCase = true) }
    }

    fun withConnection(connection: ForgeConnection): ForgeAccounts =
        copy(connections = connections.filterNot { it.id == connection.id } + connection)

    fun withoutConnection(id: String): ForgeAccounts =
        copy(
            connections = connections.filterNot { it.id == id },
            activeByProvider = activeByProvider.filterValues { it != id },
        )
}

/**
 * Account a new binding can start from: the provider default for the remote's
 * host. Only [RepoAdapterBinding.connectionId] is pre-filled; the binding still
 * needs its own mode and activation before any API call.
 */
fun ForgeAccounts.defaultForRemote(url: String?): ForgeConnection? {
    val raw = url?.trim().orEmpty()
    if (raw.isEmpty()) return null
    val host = parseRemoteUrl(raw).host?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
    val providerId = ForgeProviders.byHost(host)?.id
        ?: connections.firstOrNull { it.host.equals(host, ignoreCase = true) }?.providerId
        ?: return null
    return activeFor(providerId)?.takeIf { it.host.equals(host, ignoreCase = true) }
}

/**
 * Fills a push-only binding that has no account with [connection] when the
 * remote host matches. Mode, activation, capabilities and an already selected
 * account are left unchanged.
 */
fun RepoAdapterBinding.adoptProviderDefault(
    connection: ForgeConnection,
    remoteUrl: String?,
): RepoAdapterBinding {
    if (mode != AdapterMode.PushOnly || connectionId != null) return this
    val raw = remoteUrl?.trim().orEmpty()
    if (raw.isEmpty()) return this
    val host = parseRemoteUrl(raw).host?.lowercase() ?: return this
    if (!host.equals(connection.host, ignoreCase = true)) return this
    return copy(connectionId = connection.id)
}
