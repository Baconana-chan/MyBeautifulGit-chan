package org.baconana.mybeautifulgit_chan.domain.forge

import org.baconana.mybeautifulgit_chan.domain.RemoteHostKind
import org.baconana.mybeautifulgit_chan.domain.RemoteUrlIdentity

/**
 * A repository on one forge. GitHub uses a single owner segment; GitLab keeps
 * the whole namespace in [owner], so nested groups (`group/sub/project`) stay
 * one repository instead of losing their first segment.
 */
data class ForgeRepositoryRef(
    val owner: String,
    val name: String,
) {
    val fullName: String get() = "$owner/$name"

    /** GitLab's `path_with_namespace`; identical to [fullName]. */
    val pathWithNamespace: String get() = fullName

    companion object {
        private const val MAX_NAMESPACE_CHARS = 255
        private const val MAX_NAMESPACE_SEGMENTS = 20

        /** Resolves only an exact github.com remote, never a guessed host. */
        fun fromRemote(identity: RemoteUrlIdentity): ForgeRepositoryRef? {
            if (identity.hostKind != RemoteHostKind.GitHub || !identity.isComplete) return null
            return takeIfValid(identity.owner.orEmpty(), identity.repository.orEmpty())
        }

        /** Resolves only an exact gitlab.com remote, including nested groups. */
        fun fromGitLabRemote(identity: RemoteUrlIdentity): ForgeRepositoryRef? {
            if (identity.hostKind != RemoteHostKind.GitLab || !identity.isComplete) return null
            return takeIfValidNamespace(identity.owner.orEmpty(), identity.repository.orEmpty())
        }

        fun takeIfValid(owner: String, name: String): ForgeRepositoryRef? {
            val cleanOwner = owner.trim()
            val cleanName = name.trim()
            if (!validSegment(cleanOwner) || !validSegment(cleanName)) return null
            return ForgeRepositoryRef(cleanOwner, cleanName)
        }

        /** Accepts a GitLab namespace with one or more group segments. */
        fun takeIfValidNamespace(namespace: String, name: String): ForgeRepositoryRef? {
            val cleanNamespace = namespace.trim()
            val cleanName = name.trim()
            if (!validNamespace(cleanNamespace) || !validSegment(cleanName)) return null
            return ForgeRepositoryRef(cleanNamespace, cleanName)
        }

        /**
         * Repository names and namespace segments are used as URL path
         * components. Keep them to the unreserved ASCII set instead of
         * relying on later escaping.
         */
        fun validSegment(value: String): Boolean =
            value.length in 1..100 &&
                value != "." &&
                value != ".." &&
                value.all {
                    it in 'a'..'z' ||
                        it in 'A'..'Z' ||
                        it in '0'..'9' ||
                        it == '-' ||
                        it == '_' ||
                        it == '.'
                }

        /** `group/subgroup`; empty or dotted segments are rejected. */
        fun validNamespace(value: String): Boolean {
            if (value.length !in 1..MAX_NAMESPACE_CHARS) return false
            val segments = value.split('/')
            if (segments.size !in 1..MAX_NAMESPACE_SEGMENTS) return false
            return segments.all { validSegment(it) }
        }
    }
}

/**
 * Git ref rules shared by adapters and preflight. Branch names are sent to a
 * provider verbatim, so anything Git itself refuses is rejected here too.
 */
fun validForgeBranchName(value: String): Boolean {
    if (value.length !in 1..255) return false
    if (value != value.trim()) return false
    if (value.any { it.isWhitespace() || it.isISOControl() }) return false
    if (value.startsWith("-") || value.startsWith("/") || value.endsWith("/")) return false
    if (value.endsWith(".") || value.endsWith(".lock")) return false
    if (".." in value || "@{" in value || "//" in value) return false
    return value.none { it in "\\~^:?*[" }
}

data class ForgeIdentity(
    val id: Long?,
    val login: String,
    val name: String? = null,
    val avatarUrl: String? = null,
    val scopes: List<String> = emptyList(),
)

/**
 * Provider permissions. GitHub returns explicit booleans; GitLab access levels
 * are mapped onto the same flags. Every flag is nullable: an absent field is
 * UNKNOWN, not false, and must never be turned into READ_ONLY.
 */
data class ForgePermissions(
    val admin: Boolean? = null,
    val maintain: Boolean? = null,
    val push: Boolean? = null,
    val triage: Boolean? = null,
    val pull: Boolean? = null,
) {
    val known: Boolean
        get() = admin != null || maintain != null || push != null ||
            triage != null || pull != null
}

/** A repository referenced from `parent` or `source` of a fork. */
data class ForgeRepositoryLink(
    val ref: ForgeRepositoryRef,
    val htmlUrl: String? = null,
    val defaultBranch: String = "",
    val permissions: ForgePermissions = ForgePermissions(),
    val id: Long? = null,
)

data class ForgeRepository(
    val id: Long?,
    val ref: ForgeRepositoryRef,
    val htmlUrl: String,
    val defaultBranch: String,
    val private: Boolean,
    val fork: Boolean,
    val parent: ForgeRepositoryLink? = null,
    val source: ForgeRepositoryLink? = null,
    val permissions: ForgePermissions = ForgePermissions(),
) {
    private val selfLink: ForgeRepositoryLink
        get() = ForgeRepositoryLink(ref, htmlUrl, defaultBranch, permissions)

    /**
     * Root of the fork network. For a fork this is `source` or, when GitHub
     * only returns the immediate parent, that parent. A fork with neither is
     * not given a guessed canonical repository.
     */
    val canonical: ForgeRepositoryLink?
        get() = when {
            !fork -> selfLink
            source != null -> source
            parent != null -> parent
            else -> null
        }

    /** The repository that normally receives pull requests from this one. */
    val upstream: ForgeRepositoryLink?
        get() = parent ?: source
}

/**
 * Derives the contribution state only from confirmed API metadata.
 *
 * Order: OWN -> COLLABORATOR -> FORK -> READ_ONLY -> UNKNOWN. Push permission
 * on a fork itself does not prove push access to its canonical repository, so
 * a fork is never reported as COLLABORATOR without canonical evidence.
 */
fun contributionState(
    login: String?,
    repository: ForgeRepository,
): ContributionState {
    val cleanLogin = login?.trim().orEmpty()
    val canonical = repository.canonical
    val evidence = buildList {
        canonical?.let { add("canonical repository: ${it.ref.fullName}") }
        if (repository.fork) add("repository is a fork")
        canonical?.permissions?.push?.let { add("canonical permissions.push: $it") }
    }

    if (cleanLogin.isEmpty()) {
        return ContributionState(
            kind = ContributionKind.Unknown,
            reason = "No verified account",
            evidence = evidence,
            confidence = ContributionConfidence.Unknown,
        )
    }
    if (canonical == null) {
        return ContributionState(
            kind = ContributionKind.Unknown,
            reason = "Fork parent is unknown",
            evidence = evidence,
            confidence = ContributionConfidence.Unknown,
        )
    }
    if (canonical.ref.owner.equals(cleanLogin, ignoreCase = true)) {
        return ContributionState(
            kind = ContributionKind.Own,
            reason = "Canonical repository belongs to @$cleanLogin",
            evidence = evidence,
            confidence = ContributionConfidence.Confirmed,
        )
    }
    when (canonical.permissions.push) {
        true -> return ContributionState(
            kind = ContributionKind.Collaborator,
            reason = "Confirmed push access to ${canonical.ref.fullName}",
            evidence = evidence,
            confidence = ContributionConfidence.Confirmed,
        )

        false -> Unit
        null -> {
            if (!repository.fork) {
                return ContributionState(
                    kind = ContributionKind.Unknown,
                    reason = "Push permission was not returned",
                    evidence = evidence,
                    confidence = ContributionConfidence.Unknown,
                )
            }
        }
    }
    if (repository.fork) {
        return ContributionState(
            kind = ContributionKind.Fork,
            reason = "Fork of ${canonical.ref.fullName}",
            evidence = evidence,
            confidence = ContributionConfidence.Confirmed,
        )
    }
    return ContributionState(
        kind = ContributionKind.ReadOnly,
        reason = "No push permission and no fork",
        evidence = evidence,
        confidence = ContributionConfidence.Confirmed,
    )
}

enum class ForgePullRequestState {
    Open,
    Draft,
    Merged,
    Closed,
}

/** Merge readiness from provider metadata; never guessed from local state. */
enum class ForgeMergeability {
    Mergeable,
    Conflicting,
    Blocked,
    Unknown,
}

/** Aggregate check state. Counts are zero when the provider omits them. */
enum class ForgeChecksState {
    Passing,
    Pending,
    Failing,
    Unknown,
}

/** Fresh status for one PR/MR, read on an explicit refresh. */
data class ForgePullRequestStatus(
    val state: ForgePullRequestState,
    val mergeability: ForgeMergeability = ForgeMergeability.Unknown,
    val checks: ForgeChecksState = ForgeChecksState.Unknown,
    val checksPassed: Int = 0,
    val checksPending: Int = 0,
    val checksFailed: Int = 0,
)

data class ForgePullRequest(
    val number: Int,
    val title: String,
    val url: String,
    val state: ForgePullRequestState,
    val headOwner: String?,
    val headBranch: String,
    val baseBranch: String,
    val draft: Boolean = false,
    val body: String = "",
) {
    val isOpen: Boolean
        get() = state == ForgePullRequestState.Open || state == ForgePullRequestState.Draft

    val head: String
        get() = headOwner?.let { "$it:$headBranch" } ?: headBranch
}

/**
 * Input for [GitHubAdapter.createPullRequest]. [target] is the repository that
 * receives the PR; [headOwner] is the owner of the branch (the fork owner for
 * cross-repository PRs).
 */
data class ForgePullRequestRequest(
    val target: ForgeRepositoryRef,
    val title: String,
    val body: String = "",
    val base: String,
    val headOwner: String,
    val headBranch: String,
    val draft: Boolean = false,
) {
    val head: String get() = "$headOwner:$headBranch"
}

/**
 * A compare link is only [verified] when it was built from the repository's
 * API-provided `html_url` on the expected host. Otherwise [url] is null and the
 * caller must fall back to a manual URL.
 */
data class ForgeCompareLink(
    val url: String?,
    val base: String,
    val head: String,
    val verified: Boolean,
    val reason: String = "",
)

/** What the user confirms before an edit request updates title/body. */
data class ForgePullRequestEditPreview(
    val method: String,
    val path: String,
    val title: String,
    val bodyChars: Int,
    val draft: Boolean,
)

/** What the user confirms before the adapter sends a POST request. */
data class ForgePullRequestPreview(
    val method: String,
    val path: String,
    val title: String,
    val head: String,
    val base: String,
    val draft: Boolean,
    val bodyChars: Int,
)

/**
 * Input for [GitLabAdapter.createMergeRequest]. GitLab creates a cross-project
 * MR through the source project, so [source] is explicit: a fork's path cannot
 * be derived from the target owner. A draft is a `Draft:` title prefix, not an
 * API field.
 */
data class ForgeMergeRequestRequest(
    val target: ForgeRepositoryRef,
    val source: ForgeRepositoryRef,
    val title: String,
    val body: String = "",
    val sourceBranch: String,
    val targetBranch: String,
    val draft: Boolean = false,
) {
    val crossProject: Boolean
        get() = !source.owner.equals(target.owner, ignoreCase = true) ||
            !source.name.equals(target.name, ignoreCase = true)
}

/** What the user confirms before GitLab receives a POST request. */
data class ForgeMergeRequestPreview(
    val method: String,
    val path: String,
    val title: String,
    val sourceProject: String,
    val sourceBranch: String,
    val targetProject: String,
    val targetBranch: String,
    val draft: Boolean,
    val bodyChars: Int,
    val crossProject: Boolean,
)
