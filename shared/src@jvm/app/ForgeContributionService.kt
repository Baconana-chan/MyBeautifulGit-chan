package org.baconana.mybeautifulgit_chan.app

import org.baconana.mybeautifulgit_chan.domain.forge.ContributionKind
import org.baconana.mybeautifulgit_chan.domain.forge.ContributionState
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeAccounts
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeCapability
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeCompareLink
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeConnection
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeError
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeErrorKind
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeIdentity
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeMergeRequestRequest
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeOutcome
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeProviders
import org.baconana.mybeautifulgit_chan.domain.forge.ForgePullRequest
import org.baconana.mybeautifulgit_chan.domain.forge.ForgePullRequestEditPreview
import org.baconana.mybeautifulgit_chan.domain.forge.ForgePullRequestRequest
import org.baconana.mybeautifulgit_chan.domain.forge.ForgePullRequestStatus
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeRepository
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeRepositoryRef
import org.baconana.mybeautifulgit_chan.domain.forge.RepoAdapterBinding
import org.baconana.mybeautifulgit_chan.domain.forge.contributionState
import org.baconana.mybeautifulgit_chan.domain.forge.errorOrNull
import org.baconana.mybeautifulgit_chan.domain.forge.remoteState
import org.baconana.mybeautifulgit_chan.domain.forge.resolveBinding
import org.baconana.mybeautifulgit_chan.domain.forge.validForgeBranchName
import org.baconana.mybeautifulgit_chan.domain.forge.valueOrNull
import org.baconana.mybeautifulgit_chan.domain.parseRemoteUrl
import org.baconana.mybeautifulgit_chan.forge.ForgeApiClient
import org.baconana.mybeautifulgit_chan.forge.GitHubAdapter
import org.baconana.mybeautifulgit_chan.forge.GitLabAdapter

/** Why the panel refuses to create, independent of localization. */
enum class ContributionBlock {
    None,
    NoTarget,
    ReadOnly,
    UnknownState,
    MissingCreateCapability,
    InvalidBranch,
    SameBranch,
    BranchMissing,
    ExistingOpen,
}

/**
 * Everything the contribution panel shows for one binding and one branch pair.
 *
 * The snapshot is read-only provider metadata plus local preflight results.
 * [existingError] and [branchError] are partial failures: they never hide the
 * repository that was already loaded, and they never turn into a false
 * "ready" or "read-only" conclusion.
 */
data class ContributionSnapshot(
    val providerId: String,
    val connection: ForgeConnection,
    val identity: ForgeIdentity,
    val repository: ForgeRepository,
    val target: ForgeRepositoryRef?,
    val targetDefaultBranch: String,
    val contribution: ContributionState,
    val baseBranch: String,
    val headBranch: String,
    val existing: ForgePullRequest?,
    val existingChecked: Boolean,
    val existingError: ForgeError?,
    val compare: ForgeCompareLink,
    val forkUrl: String? = null,
    val branchExists: Boolean?,
    val branchError: ForgeError?,
    val canCreate: Boolean,
    val block: ContributionBlock,
    val stale: Boolean,
    val fetchedAtEpochMillis: Long,
)

/** The exact request shown before the user confirms PR/MR creation. */
data class ContributionPreview(
    val providerId: String,
    val method: String,
    val path: String,
    val title: String,
    val source: String,
    val headBranch: String,
    val target: String,
    val baseBranch: String,
    val draft: Boolean,
    val bodyChars: Int,
    val crossProject: Boolean,
)

/**
 * Provider-neutral orchestration for the CONTRIBUTION panel.
 *
 * It resolves the remote only through the binding's exact host, loads identity
 * and repository metadata, derives the contribution state, looks up an existing
 * PR/MR and checks the head branch on the source project. Creation is delegated
 * to the provider adapter, which re-checks the open duplicate and capability.
 *
 * The class holds no token: [tokenFor] resolves the current account secret on
 * every call.
 */
class ForgeContributionService(
    private val api: ForgeApiClient,
    private val tokenFor: (ForgeConnection) -> String?,
) : AutoCloseable {
    private val github = GitHubAdapter(api, tokenFor)
    private val gitlab = GitLabAdapter(api, tokenFor)

    suspend fun load(
        binding: RepoAdapterBinding,
        accounts: ForgeAccounts,
        remoteUrl: String,
        currentBranch: String,
        baseBranch: String? = null,
        headBranch: String? = null,
    ): ForgeOutcome<ContributionSnapshot> {
        val status = accounts.resolveBinding(
            binding,
            remoteState = binding.remoteState(remoteUrl),
        )
        val connection = status.connection
            ?: return failure(ForgeErrorKind.Unauthorized, "Sign-in required")
        val provider = status.provider
            ?: return failure(ForgeErrorKind.InvalidRequest, "Unknown provider")
        if (!status.usesProviderApi) {
            return failure(
                ForgeErrorKind.Forbidden,
                "Provider API is not active for this binding",
            )
        }
        if (currentBranch.isBlank()) {
            return failure(ForgeErrorKind.InvalidRequest, "No current branch")
        }
        val remote = parseRemoteUrl(remoteUrl)
        if (!remote.host.equals(connection.host, ignoreCase = true)) {
            return failure(
                ForgeErrorKind.InvalidRequest,
                "Remote host does not match the account",
            )
        }
        val sourceRef = when (provider.id) {
            ForgeProviders.GitHub.id -> ForgeRepositoryRef.fromRemote(remote)
            ForgeProviders.GitLab.id -> ForgeRepositoryRef.fromGitLabRemote(remote)
            else -> null
        } ?: return failure(ForgeErrorKind.InvalidRequest, "Remote is not a supported project")

        return when (provider.id) {
            ForgeProviders.GitHub.id -> loadGitHub(
                providerId = provider.id,
                status = status,
                connection = connection,
                sourceRef = sourceRef,
                currentBranch = currentBranch,
                baseOverride = baseBranch,
                headOverride = headBranch,
            )

            ForgeProviders.GitLab.id -> loadGitLab(
                providerId = provider.id,
                status = status,
                connection = connection,
                sourceRef = sourceRef,
                currentBranch = currentBranch,
                baseOverride = baseBranch,
                headOverride = headBranch,
            )

            else -> failure(ForgeErrorKind.InvalidRequest, "Unsupported provider")
        }
    }

    /**
     * Builds the confirmation preview without sending anything. Null means the
     * input is not yet valid (no target, empty title or invalid branches).
     */
    fun preview(
        snapshot: ContributionSnapshot,
        title: String,
        body: String,
        draft: Boolean,
        baseBranch: String,
        headBranch: String,
    ): ContributionPreview? {
        val target = snapshot.target ?: return null
        val cleanTitle = title.trim()
        if (cleanTitle.isEmpty()) return null
        if (!validForgeBranchName(baseBranch) || !validForgeBranchName(headBranch)) return null
        return when (snapshot.providerId) {
            ForgeProviders.GitLab.id -> {
                val preview = gitlab.createPreview(
                    ForgeMergeRequestRequest(
                        target = target,
                        source = snapshot.repository.ref,
                        title = cleanTitle,
                        body = body,
                        sourceBranch = headBranch,
                        targetBranch = baseBranch,
                        draft = draft,
                    ),
                )
                ContributionPreview(
                    providerId = snapshot.providerId,
                    method = preview.method,
                    path = preview.path,
                    title = preview.title,
                    source = preview.sourceProject,
                    headBranch = preview.sourceBranch,
                    target = preview.targetProject,
                    baseBranch = preview.targetBranch,
                    draft = preview.draft,
                    bodyChars = preview.bodyChars,
                    crossProject = preview.crossProject,
                )
            }

            else -> {
                val preview = github.createPreview(
                    ForgePullRequestRequest(
                        target = target,
                        title = cleanTitle,
                        body = body,
                        base = baseBranch,
                        headOwner = snapshot.repository.ref.owner,
                        headBranch = headBranch,
                        draft = draft,
                    ),
                )
                ContributionPreview(
                    providerId = snapshot.providerId,
                    method = preview.method,
                    path = preview.path,
                    title = preview.title,
                    source = snapshot.repository.ref.fullName,
                    headBranch = headBranch,
                    target = target.fullName,
                    baseBranch = baseBranch,
                    draft = preview.draft,
                    bodyChars = preview.bodyChars,
                    crossProject = snapshot.repository.fork,
                )
            }
        }
    }

    /**
     * Sends the creation request after the user confirmed [preview]. The
     * binding is resolved again, so a removed account or disabled capability
     * fails before any POST.
     */
    suspend fun create(
        snapshot: ContributionSnapshot,
        binding: RepoAdapterBinding,
        accounts: ForgeAccounts,
        title: String,
        body: String,
        draft: Boolean,
        baseBranch: String,
        headBranch: String,
    ): ForgeOutcome<ForgePullRequest> {
        val target = snapshot.target
            ?: return failure(ForgeErrorKind.InvalidRequest, "Upstream repository is unknown")
        val cleanTitle = title.trim()
        if (cleanTitle.isEmpty()) {
            return failure(ForgeErrorKind.InvalidRequest, "Title is required")
        }
        val status = accounts.resolveBinding(binding)
        if (!status.usesProviderApi) {
            return failure(
                ForgeErrorKind.Forbidden,
                "Provider API is not active for this binding",
            )
        }
        return when (snapshot.providerId) {
            ForgeProviders.GitLab.id -> gitlab.createMergeRequest(
                status = status,
                request = ForgeMergeRequestRequest(
                    target = target,
                    source = snapshot.repository.ref,
                    title = cleanTitle,
                    body = body,
                    sourceBranch = headBranch,
                    targetBranch = baseBranch,
                    draft = draft,
                ),
            )

            else -> github.createPullRequest(
                status = status,
                request = ForgePullRequestRequest(
                    target = target,
                    title = cleanTitle,
                    body = body,
                    base = baseBranch,
                    headOwner = snapshot.repository.ref.owner,
                    headBranch = headBranch,
                    draft = draft,
                ),
            )
        }
    }

    /**
     * Reads the current PR/MR state on an explicit refresh. The binding is
     * resolved again, so a removed account or disabled API fails before the
     * request. A provider success with unknown checks is still a success.
     */
    suspend fun refreshStatus(
        snapshot: ContributionSnapshot,
        binding: RepoAdapterBinding,
        accounts: ForgeAccounts,
        number: Int,
    ): ForgeOutcome<ForgePullRequestStatus> {
        val status = accounts.resolveBinding(binding)
        if (!status.usesProviderApi) {
            return failure(
                ForgeErrorKind.Forbidden,
                "Provider API is not active for this binding",
            )
        }
        return when (snapshot.providerId) {
            ForgeProviders.GitLab.id -> gitlab.mergeRequestStatus(
                status = status,
                source = snapshot.repository.ref,
                iid = number,
            )

            ForgeProviders.GitHub.id -> github.pullRequestStatus(
                status = status,
                target = snapshot.target ?: snapshot.repository.ref,
                number = number,
            )

            else -> failure(ForgeErrorKind.InvalidRequest, "Unsupported provider")
        }
    }

    /** Exact edit request for confirmation; null when the title is blank. */
    fun editPreview(
        snapshot: ContributionSnapshot,
        number: Int,
        title: String,
        body: String,
        draft: Boolean,
    ): ForgePullRequestEditPreview? {
        if (title.isBlank()) return null
        return when (snapshot.providerId) {
            ForgeProviders.GitLab.id -> gitlab.updatePreview(
                source = snapshot.repository.ref,
                iid = number,
                title = title,
                body = body,
                draft = draft,
            )

            ForgeProviders.GitHub.id -> github.updatePreview(
                target = snapshot.target ?: snapshot.repository.ref,
                number = number,
                title = title,
                body = body,
            )

            else -> null
        }
    }

    /**
     * Updates title/body after the user confirmed [editPreview]. The binding is
     * resolved again, so a removed account fails before any request.
     */
    suspend fun update(
        snapshot: ContributionSnapshot,
        binding: RepoAdapterBinding,
        accounts: ForgeAccounts,
        number: Int,
        title: String,
        body: String,
        draft: Boolean,
    ): ForgeOutcome<ForgePullRequest> {
        val status = accounts.resolveBinding(binding)
        if (!status.usesProviderApi) {
            return failure(
                ForgeErrorKind.Forbidden,
                "Provider API is not active for this binding",
            )
        }
        return when (snapshot.providerId) {
            ForgeProviders.GitLab.id -> gitlab.updateMergeRequest(
                status = status,
                source = snapshot.repository.ref,
                target = snapshot.target ?: snapshot.repository.ref,
                iid = number,
                title = title,
                body = body,
                draft = draft,
            )

            ForgeProviders.GitHub.id -> github.updatePullRequest(
                status = status,
                target = snapshot.target ?: snapshot.repository.ref,
                number = number,
                title = title,
                body = body,
            )

            else -> failure(ForgeErrorKind.InvalidRequest, "Unsupported provider")
        }
    }

    private suspend fun loadGitHub(
        providerId: String,
        status: org.baconana.mybeautifulgit_chan.domain.forge.ForgeBindingStatus,
        connection: ForgeConnection,
        sourceRef: ForgeRepositoryRef,
        currentBranch: String,
        baseOverride: String?,
        headOverride: String?,
    ): ForgeOutcome<ContributionSnapshot> {
        val identityOutcome = when (val result = github.identity(status)) {
            is ForgeOutcome.Success -> result
            is ForgeOutcome.Failure -> return ForgeOutcome.Failure(result.error)
        }
        val repositoryOutcome = when (val result = github.repository(status, sourceRef)) {
            is ForgeOutcome.Success -> result
            is ForgeOutcome.Failure -> return ForgeOutcome.Failure(result.error)
        }
        val repository = repositoryOutcome.value
        val target = repository.canonical?.ref
        val base = baseOverride?.trim()?.takeIf { it.isNotEmpty() } ?: defaultBase(repository)
        val head = headOverride?.trim()?.takeIf { it.isNotEmpty() } ?: currentBranch
        val existing = target?.let {
            github.findPullRequest(status, it, repository.ref.owner, head, base)
        }
        val branch = github.branchExists(status, repository.ref, head)
        val compare = github.compareUrl(
            connection = connection,
            repository = repository,
            base = base,
            head = if (repository.fork) "${repository.ref.owner}:$head" else head,
        )
        return ForgeOutcome.Success(
            buildSnapshot(
                providerId = providerId,
                status = status,
                connection = connection,
                identity = identityOutcome.value,
                repository = repository,
                target = target,
                base = base,
                head = head,
                existingOutcome = existing,
                branchOutcome = branch,
                compare = compare,
                stale = identityOutcome.stale || repositoryOutcome.stale,
                fetchedAt = maxOf(
                    identityOutcome.fetchedAtEpochMillis,
                    repositoryOutcome.fetchedAtEpochMillis,
                ),
            ),
        )
    }

    private suspend fun loadGitLab(
        providerId: String,
        status: org.baconana.mybeautifulgit_chan.domain.forge.ForgeBindingStatus,
        connection: ForgeConnection,
        sourceRef: ForgeRepositoryRef,
        currentBranch: String,
        baseOverride: String?,
        headOverride: String?,
    ): ForgeOutcome<ContributionSnapshot> {
        val identityOutcome = when (val result = gitlab.identity(status)) {
            is ForgeOutcome.Success -> result
            is ForgeOutcome.Failure -> return ForgeOutcome.Failure(result.error)
        }
        val repositoryOutcome = when (val result = gitlab.repository(status, sourceRef)) {
            is ForgeOutcome.Success -> result
            is ForgeOutcome.Failure -> return ForgeOutcome.Failure(result.error)
        }
        val repository = repositoryOutcome.value
        val target = repository.canonical?.ref
        val base = baseOverride?.trim()?.takeIf { it.isNotEmpty() } ?: defaultBase(repository)
        val head = headOverride?.trim()?.takeIf { it.isNotEmpty() } ?: currentBranch
        val existing = target?.let {
            gitlab.findMergeRequest(
                status = status,
                target = it,
                sourceBranch = head,
                targetBranch = base,
                source = repository.ref,
            )
        }
        val branch = gitlab.branchExists(status, repository.ref, head)
        val compare = gitlab.compareUrl(connection, repository, base, head)
        return ForgeOutcome.Success(
            buildSnapshot(
                providerId = providerId,
                status = status,
                connection = connection,
                identity = identityOutcome.value,
                repository = repository,
                target = target,
                base = base,
                head = head,
                existingOutcome = existing,
                branchOutcome = branch,
                compare = compare,
                stale = identityOutcome.stale || repositoryOutcome.stale,
                fetchedAt = maxOf(
                    identityOutcome.fetchedAtEpochMillis,
                    repositoryOutcome.fetchedAtEpochMillis,
                ),
            ),
        )
    }

    private fun buildSnapshot(
        providerId: String,
        status: org.baconana.mybeautifulgit_chan.domain.forge.ForgeBindingStatus,
        connection: ForgeConnection,
        identity: ForgeIdentity,
        repository: ForgeRepository,
        target: ForgeRepositoryRef?,
        base: String,
        head: String,
        existingOutcome: ForgeOutcome<ForgePullRequest?>?,
        branchOutcome: ForgeOutcome<Boolean>,
        compare: ForgeCompareLink,
        stale: Boolean,
        fetchedAt: Long,
    ): ContributionSnapshot {
        val contribution = contributionState(identity.login, repository)
        val existing = existingOutcome?.valueOrNull()
        val branchExists = branchOutcome.valueOrNull()
        val block = when {
            target == null -> ContributionBlock.NoTarget
            contribution.kind == ContributionKind.ReadOnly -> ContributionBlock.ReadOnly
            contribution.kind == ContributionKind.Unknown -> ContributionBlock.UnknownState
            ForgeCapability.PullRequestCreate !in status.capabilities ->
                ContributionBlock.MissingCreateCapability

            !validForgeBranchName(base) || !validForgeBranchName(head) ->
                ContributionBlock.InvalidBranch

            base == head -> ContributionBlock.SameBranch
            branchExists == false -> ContributionBlock.BranchMissing
            existing?.isOpen == true -> ContributionBlock.ExistingOpen
            else -> ContributionBlock.None
        }
        val forkUrl = if (block == ContributionBlock.ReadOnly) {
            forkPageUrl(providerId, repository.htmlUrl)
        } else {
            null
        }
        return ContributionSnapshot(
            providerId = providerId,
            connection = connection,
            identity = identity,
            repository = repository,
            target = target,
            targetDefaultBranch = repository.canonical?.defaultBranch
                .orEmpty()
                .ifBlank { repository.defaultBranch },
            contribution = contribution,
            baseBranch = base,
            headBranch = head,
            existing = existing,
            existingChecked = existingOutcome != null,
            existingError = existingOutcome?.errorOrNull(),
            compare = compare,
            forkUrl = forkUrl,
            branchExists = branchExists,
            branchError = branchOutcome.errorOrNull(),
            canCreate = block == ContributionBlock.None,
            block = block,
            stale = stale,
            fetchedAtEpochMillis = fetchedAt,
        )
    }

    /** Fork page from the verified repository URL; the app never sends POST fork. */
    private fun forkPageUrl(providerId: String, htmlUrl: String): String? {
        val base = htmlUrl.trim().trimEnd('/')
        if (!base.startsWith("https://", ignoreCase = true)) return null
        return when (providerId) {
            ForgeProviders.GitHub.id -> "$base/fork"
            ForgeProviders.GitLab.id -> "$base/-/forks/new"
            else -> null
        }
    }

    private fun defaultBase(repository: ForgeRepository): String =
        repository.canonical?.defaultBranch?.takeIf { it.isNotBlank() }
            ?: repository.defaultBranch

    private fun <T> failure(kind: ForgeErrorKind, message: String): ForgeOutcome<T> =
        ForgeOutcome.Failure(ForgeError(kind, message))

    override fun close() {
        api.close()
    }
}
