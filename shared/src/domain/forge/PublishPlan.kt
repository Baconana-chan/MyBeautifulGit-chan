package org.baconana.mybeautifulgit_chan.domain.forge

import org.baconana.mybeautifulgit_chan.domain.PushForce

data class PublishRequest(
    val sourceBranch: String,
    val targets: List<PublishTarget>,
    val setUpstream: Boolean = false,
    val timeoutSeconds: Long = DEFAULT_TIMEOUT_SECONDS,
) {
    companion object {
        const val DEFAULT_TIMEOUT_SECONDS: Long = 300
        const val MIN_TIMEOUT_SECONDS: Long = 30
        const val MAX_TIMEOUT_SECONDS: Long = 3_600
    }
}

enum class PublishIssueCode {
    NoTargets,
    MissingPrimary,
    InvalidSourceBranch,
    InvalidTargetId,
    DuplicateTargetId,
    InvalidRemote,
    InvalidBinding,
    InvalidDestination,
    DuplicateDestination,
    MultiplePrimary,
    ForceNotAllowed,
}

data class PublishIssue(
    val code: PublishIssueCode,
    val targetId: String? = null,
    val detail: String? = null,
)

/** One sequential `git push`, already reduced to its argv. */
data class PublishStep(
    val target: PublishTarget,
    /** The exact `src:dst` refspec this step pushes. */
    val refspec: String,
    val args: List<String>,
)

/**
 * Pure, side-effect-free description of a multi-target push.
 *
 * Every target gets its own `git push`; multiple push URLs on one remote are
 * never used because they hide per-target status. `--set-upstream` is only
 * added for the primary target and only when the caller opted in.
 */
data class PublishPlan(
    val sourceBranch: String,
    val steps: List<PublishStep> = emptyList(),
    val issues: List<PublishIssue> = emptyList(),
) {
    val canRun: Boolean get() = issues.isEmpty() && steps.isNotEmpty()

    val primary: PublishTarget? get() = steps.firstOrNull { it.target.primary }?.target

    /**
     * Issues worth showing in the dialog preview. A detached source branch and
     * an empty target list already have their own hints, so repeating them as
     * issues would bury the errors the user actually has to fix.
     */
    val previewIssues: List<PublishIssue>
        get() = issues.filter {
            it.code != PublishIssueCode.NoTargets && it.code != PublishIssueCode.InvalidSourceBranch
        }

    /** A plan for retrying only the targets that failed in an earlier run. */
    fun retryFailed(failedTargetIds: Collection<String>): PublishPlan =
        copy(
            steps = steps.filter { it.target.id in failedTargetIds },
            issues = emptyList(),
        )
}

enum class PublishTargetStatus {
    Succeeded,
    Failed,
    NotRun,
}

data class PublishTargetResult(
    val target: PublishTarget,
    val status: PublishTargetStatus,
    /** The actual `src:dst` refspec that was sent, copied from the plan step. */
    val refspec: String = "",
    val exitCode: Int = 0,
    val message: String = "",
    val durationMs: Long = 0,
)

data class PublishTargetCheck(
    val target: PublishTarget,
    /** The remote answered, so credentials and transport work. */
    val reachable: Boolean,
    /** The destination branch already exists on the remote. */
    val destinationExists: Boolean = false,
    /** The target was invalid, so `git ls-remote` was not run for it. */
    val invalid: Boolean = false,
    val message: String = "",
    val durationMs: Long = 0,
)

data class PublishOutcome(val results: List<PublishTargetResult>) {
    val succeeded: List<PublishTargetResult>
        get() = results.filter { it.status == PublishTargetStatus.Succeeded }

    val failed: List<PublishTargetResult>
        get() = results.filter { it.status == PublishTargetStatus.Failed }

    val requiredFailed: List<PublishTargetResult>
        get() = failed.filter { it.target.required }

    /** Optional failures are reported but do not fail the run. */
    val ok: Boolean get() = requiredFailed.isEmpty()

    fun mergeRetry(retry: PublishOutcome): PublishOutcome {
        val replaced = retry.results.associateBy { it.target.id }
        return PublishOutcome(
            results.map { result -> replaced[result.target.id] ?: result },
        )
    }
}

fun buildPublishPlan(
    request: PublishRequest,
    remotes: Collection<String>,
    bindings: Collection<RepoAdapterBinding> = emptyList(),
): PublishPlan {
    val source = request.sourceBranch.trim()
    val issues = mutableListOf<PublishIssue>()
    if (!validPublishBranchName(source)) {
        issues += PublishIssue(
            code = PublishIssueCode.InvalidSourceBranch,
            detail = source,
        )
    }
    if (request.targets.isEmpty()) {
        issues += PublishIssue(code = PublishIssueCode.NoTargets)
    }

    val knownRemotes = remotes.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
    val seenIds = mutableSetOf<String>()
    val seenDestinations = mutableSetOf<Pair<String, String>>()
    var primaryCount = 0
    val validTargets = mutableListOf<PublishTarget>()

    request.targets.forEach { target ->
        val id = target.id.trim()
        val remote = target.remote.trim()
        val destination = target.destinationBranch.trim()
        var valid = true
        if (id.isEmpty()) {
            issues += PublishIssue(PublishIssueCode.InvalidTargetId)
            valid = false
        } else if (!seenIds.add(id)) {
            issues += PublishIssue(PublishIssueCode.DuplicateTargetId, targetId = id)
            valid = false
        }
        if (remote.isEmpty() || remote !in knownRemotes) {
            issues += PublishIssue(
                code = PublishIssueCode.InvalidRemote,
                targetId = id.ifEmpty { null },
                detail = remote,
            )
            valid = false
        }
        val bindingId = target.bindingId?.trim()?.takeIf { it.isNotEmpty() }
        if (bindingId != null) {
            val binding = bindings.firstOrNull { it.id == bindingId }
            if (binding == null || binding.remote != remote) {
                issues += PublishIssue(
                    code = PublishIssueCode.InvalidBinding,
                    targetId = id.ifEmpty { null },
                    detail = bindingId,
                )
                valid = false
            }
        }
        if (!validPublishBranchName(destination)) {
            issues += PublishIssue(
                code = PublishIssueCode.InvalidDestination,
                targetId = id.ifEmpty { null },
                detail = destination,
            )
            valid = false
        } else if (!seenDestinations.add(remote to destination)) {
            issues += PublishIssue(
                code = PublishIssueCode.DuplicateDestination,
                targetId = id.ifEmpty { null },
                detail = "$remote:$destination",
            )
            valid = false
        }
        if (target.primary) primaryCount++
        if (valid) {
            validTargets += target.copy(remote = remote, destinationBranch = destination)
        }
    }

    if (primaryCount > 1) {
        issues += PublishIssue(PublishIssueCode.MultiplePrimary)
    }
    if (request.targets.isNotEmpty() && primaryCount == 0) {
        issues += PublishIssue(PublishIssueCode.MissingPrimary)
    }
    if (request.targets.size > 1 && request.targets.any { it.force == PushForce.Force }) {
        request.targets.filter { it.force == PushForce.Force }.forEach { target ->
            issues += PublishIssue(
                code = PublishIssueCode.ForceNotAllowed,
                targetId = target.id.ifBlank { null },
            )
        }
    }

    val steps = if (!validPublishBranchName(source)) {
        emptyList()
    } else {
        validTargets.map { target ->
            PublishStep(
                target = target,
                refspec = publishRefspec(source, target),
                args = publishArgs(request, source, target),
            )
        }
    }
    return PublishPlan(
        sourceBranch = source,
        steps = steps,
        issues = issues.distinct(),
    )
}

fun publishArgs(
    request: PublishRequest,
    sourceBranch: String,
    target: PublishTarget,
): List<String> = buildList {
    add("push")
    add("--porcelain")
    when (target.force) {
        PushForce.None -> Unit
        PushForce.Lease -> add("--force-with-lease")
        PushForce.Force -> add("--force")
    }
    if (target.primary && request.setUpstream) add("--set-upstream")
    if (target.pushTags) add("--tags")
    add(target.remote.trim())
    add(publishRefspec(sourceBranch, target))
}

/** The single refspec every target pushes, in the `src:dst` form git expects. */
fun publishRefspec(sourceBranch: String, target: PublishTarget): String =
    "${sourceBranch.trim()}:${target.destinationBranch.trim()}"

/**
 * Conservative subset of `git check-ref-format --branch`. The command itself
 * remains the source of truth; this check exists to reject obvious mistakes
 * before any remote is contacted.
 */
fun validPublishBranchName(name: String): Boolean {
    val clean = name.trim()
    if (clean.isEmpty() || clean.startsWith("-") || clean == "@" || clean == "HEAD") return false
    if (clean.any { it.isWhitespace() || it.isISOControl() }) return false
    if (clean.contains("..") || clean.contains("@{") || clean.contains("//")) return false
    if (clean.startsWith("/") || clean.endsWith("/") || clean.endsWith(".")) return false
    if (clean.endsWith(".lock")) return false
    if (clean.split('/').any { it.startsWith(".") || it.endsWith(".lock") }) return false
    return clean.none { it in "~^:?*[\\" }
}
