package org.baconana.mybeautifulgit_chan.domain.forge

import org.baconana.mybeautifulgit_chan.domain.PushForce

/**
 * How a repository participates in a forge adapter.
 *
 * [PushOnly] is the default: the binding only contributes publish targets and
 * never talks to a provider API. [Selected] enables an explicit capability set,
 * [Full] enables every capability the provider supports. Dangerous operations
 * still need their own confirmation in [Full].
 */
enum class AdapterMode {
    PushOnly,
    Selected,
    Full,
}

/**
 * Provider API features. Push and Git credentials are deliberately not here:
 * they belong to the publish layer and work without a token.
 */
enum class ForgeCapability(
    val label: String,
    val dependencies: Set<ForgeCapability> = emptySet(),
    val requiresConfirmation: Boolean = false,
) {
    Identity("identity"),
    RepositoryMetadata("repository metadata", setOf(Identity)),
    Permissions("permissions", setOf(RepositoryMetadata)),
    ContributionState("contribution state", setOf(Permissions)),
    PullRequestLookup("pull request lookup", setOf(RepositoryMetadata)),
    PullRequestCreate(
        "create pull request",
        setOf(PullRequestLookup),
        requiresConfirmation = true,
    ),
    Checks("checks", setOf(PullRequestLookup)),
    Reviews("reviews", setOf(PullRequestLookup)),
    ;

    /** Every capability needed directly or transitively to use this one. */
    fun closure(): Set<ForgeCapability> = buildSet {
        fun visit(capability: ForgeCapability) {
            if (!add(capability)) return
            capability.dependencies.forEach(::visit)
        }
        visit(this@ForgeCapability)
    }
}

/** How a provider expects its token in an API request. */
enum class ForgeAuthScheme {
    Bearer,
    PrivateToken,
}

/**
 * A provider descriptor, not an account. One descriptor can back several
 * connections (github.com and an enterprise host, two accounts, ...).
 *
 * 1.1 only resolves descriptors for exact known hosts. Self-hosted and unknown
 * hosts stay Level 1 instead of being guessed. [apiBaseUrl] is fixed here, never
 * supplied by a remote URL, so a token can only ever be sent to the known API.
 */
data class ForgeProvider(
    val id: String,
    val hosts: Set<String>,
    val capabilities: Set<ForgeCapability>,
    val apiBaseUrl: String? = null,
    val authScheme: ForgeAuthScheme = ForgeAuthScheme.Bearer,
    val requestHeaders: Map<String, String> = emptyMap(),
) {
    fun supports(host: String?): Boolean {
        val normalized = host?.trim()?.lowercase() ?: return false
        return normalized in hosts
    }
}

object ForgeProviders {
    val GitHub = ForgeProvider(
        id = "github",
        hosts = setOf("github.com"),
        capabilities = ForgeCapability.entries.toSet(),
        apiBaseUrl = "https://api.github.com",
        requestHeaders = mapOf(
            "Accept" to "application/vnd.github+json",
            "X-GitHub-Api-Version" to "2022-11-28",
        ),
    )

    val GitLab = ForgeProvider(
        id = "gitlab",
        hosts = setOf("gitlab.com"),
        capabilities = ForgeCapability.entries.toSet(),
        apiBaseUrl = "https://gitlab.com/api/v4",
        authScheme = ForgeAuthScheme.PrivateToken,
        requestHeaders = mapOf("Accept" to "application/json"),
    )

    val All: List<ForgeProvider> = listOf(GitHub, GitLab)

    fun byId(id: String?): ForgeProvider? =
        All.firstOrNull { it.id.equals(id?.trim(), ignoreCase = true) }

    fun byHost(host: String?): ForgeProvider? =
        All.firstOrNull { it.supports(host) }
}

/** Why a capability cannot be enabled right now. UI shows every row anyway. */
enum class ForgeCapabilityBlock {
    None,
    PushOnly,
    Unsupported,
    Dependency,
    NeedsConfirmation,
    NotSelected,
}

/** One capability row of the binding editor. */
data class ForgeCapabilityEntry(
    val capability: ForgeCapability,
    val enabled: Boolean,
    val selected: Boolean,
    val blocked: ForgeCapabilityBlock,
)

/**
 * The effective capability set plus every row an editor needs to show.
 *
 * [pendingConfirmation] contains dangerous capabilities that [AdapterMode.Full]
 * would enable but the user has not confirmed separately yet. They stay out of
 * [capabilities] until [AdapterMode.Full] is given an explicit confirmation.
 */
data class ForgeBindingPlan(
    val mode: AdapterMode,
    val capabilities: Set<ForgeCapability>,
    val pendingConfirmation: Set<ForgeCapability>,
    val entries: List<ForgeCapabilityEntry>,
) {
    fun entry(capability: ForgeCapability): ForgeCapabilityEntry =
        entries.first { it.capability == capability }
}

/**
 * Resolves a binding mode into effective capabilities and visible rows.
 *
 * Unsupported capabilities and capabilities with an unsupported dependency
 * stay in the list as disabled rows with a reason instead of disappearing.
 * [AdapterMode.Selected] treats an explicit checkbox as consent, so a selected
 * dangerous capability is enabled. [AdapterMode.Full] never enables a
 * dangerous capability on its own: it waits in [ForgeBindingPlan.pendingConfirmation]
 * until it is present in [confirmed].
 */
fun planAdapterBinding(
    mode: AdapterMode,
    selected: Set<ForgeCapability>,
    supported: Set<ForgeCapability>,
    confirmed: Set<ForgeCapability> = emptySet(),
): ForgeBindingPlan {
    val satisfiable = supported.filter { capability ->
        capability.closure().all { it in supported }
    }.toSet()
    val requested = when (mode) {
        AdapterMode.PushOnly -> emptySet()
        AdapterMode.Full -> satisfiable
        AdapterMode.Selected -> selected.filter { it in satisfiable }
            .flatMap { it.closure() }
            .toSet()
    }
    val entries = ForgeCapability.entries.map { capability ->
        val blocked = when {
            capability !in supported -> ForgeCapabilityBlock.Unsupported
            capability !in satisfiable -> ForgeCapabilityBlock.Dependency
            mode == AdapterMode.PushOnly -> ForgeCapabilityBlock.PushOnly
            capability !in requested -> ForgeCapabilityBlock.NotSelected
            mode == AdapterMode.Full &&
                capability.requiresConfirmation &&
                capability !in confirmed -> ForgeCapabilityBlock.NeedsConfirmation
            else -> ForgeCapabilityBlock.None
        }
        ForgeCapabilityEntry(
            capability = capability,
            enabled = blocked == ForgeCapabilityBlock.None,
            selected = capability in requested,
            blocked = blocked,
        )
    }
    return ForgeBindingPlan(
        mode = mode,
        capabilities = entries.filter { it.enabled }.map { it.capability }.toSet(),
        pendingConfirmation = entries
            .filter { it.blocked == ForgeCapabilityBlock.NeedsConfirmation }
            .map { it.capability }
            .toSet(),
        entries = entries,
    )
}

/** Capabilities actually enabled by [mode]. */
fun resolveAdapterCapabilities(
    mode: AdapterMode,
    selected: Set<ForgeCapability>,
    supported: Set<ForgeCapability>,
    confirmed: Set<ForgeCapability> = emptySet(),
): Set<ForgeCapability> = planAdapterBinding(mode, selected, supported, confirmed).capabilities

/** Requested capabilities that cannot be enabled with this provider. */
fun unavailableCapabilities(
    mode: AdapterMode,
    selected: Set<ForgeCapability>,
    supported: Set<ForgeCapability>,
): Set<ForgeCapability> = planAdapterBinding(mode, selected, supported).entries
    .filter {
        it.blocked == ForgeCapabilityBlock.Unsupported ||
            it.blocked == ForgeCapabilityBlock.Dependency
    }
    .map { it.capability }
    .toSet()

enum class ForgeConnectionState {
    Configured,
    Verified,
    Expired,
    Error,
}

/**
 * A global account. [credentialKey] is a lookup key in the encrypted provider
 * store, never the token itself. [enabled] is a global pause; it does not
 * activate anything in a repository.
 */
data class ForgeConnection(
    val id: String,
    val providerId: String,
    val host: String,
    val account: String,
    val displayName: String = "",
    val credentialKey: String,
    val enabled: Boolean = true,
    val state: ForgeConnectionState = ForgeConnectionState.Configured,
    val scopes: List<String> = emptyList(),
    val lastValidatedAt: Long? = null,
)

/**
 * Activation of an adapter in one repository. A binding without [connectionId]
 * is valid and means push-only: no provider API, no token.
 *
 * [active] is independent from [ForgeConnection.enabled]. Removing a connection
 * disables its bindings without deleting them; they wait for re-authentication.
 * [confirmedCapabilities] holds the explicit consent for dangerous capabilities
 * that [AdapterMode.Full] would otherwise include silently.
 */
data class RepoAdapterBinding(
    val id: String,
    val connectionId: String? = null,
    val remote: String,
    val remoteIdentity: String? = null,
    val active: Boolean = false,
    val mode: AdapterMode = AdapterMode.PushOnly,
    val capabilities: Set<ForgeCapability> = emptySet(),
    val confirmedCapabilities: Set<ForgeCapability> = emptySet(),
) {
    /** True when this binding is allowed to make provider API requests. */
    fun usesProviderApi(connection: ForgeConnection?): Boolean =
        active &&
            connection != null &&
            connection.enabled &&
            connection.state != ForgeConnectionState.Expired &&
            connection.state != ForgeConnectionState.Error &&
            mode != AdapterMode.PushOnly
}

/**
 * One push destination. It never contains an API token; Git credentials stay
 * in the credential helper or SSH agent.
 *
 * The source branch belongs to the publish run, not to the target: one run
 * pushes one local branch. [destinationBranch] maps it per host.
 */
data class PublishTarget(
    val id: String,
    val remote: String,
    val destinationBranch: String,
    val force: PushForce = PushForce.None,
    val pushTags: Boolean = false,
    val required: Boolean = true,
    val primary: Boolean = false,
    val bindingId: String? = null,
)

enum class ContributionKind {
    Own,
    Collaborator,
    Fork,
    ReadOnly,
    Unknown,
}

enum class ContributionConfidence {
    Confirmed,
    Probable,
    Unknown,
}

/**
 * Provider contribution state with its evidence. [ReadOnly] must never be
 * derived from a 404 or a missing token; those are [Unknown].
 */
data class ContributionState(
    val kind: ContributionKind = ContributionKind.Unknown,
    val reason: String = "",
    val evidence: List<String> = emptyList(),
    val confidence: ContributionConfidence = ContributionConfidence.Unknown,
)
