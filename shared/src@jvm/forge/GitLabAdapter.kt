package org.baconana.mybeautifulgit_chan.forge

import java.net.URI
import java.net.URLEncoder
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import org.baconana.mybeautifulgit_chan.domain.forge.ContributionState
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeBindingStatus
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeCapability
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeChecksState
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeCompareLink
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeConnection
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeError
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeErrorKind
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeIdentity
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeMergeability
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeMergeRequestPreview
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeMergeRequestRequest
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeOutcome
import org.baconana.mybeautifulgit_chan.domain.forge.ForgePermissions
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeProviders
import org.baconana.mybeautifulgit_chan.domain.forge.ForgePullRequest
import org.baconana.mybeautifulgit_chan.domain.forge.ForgePullRequestEditPreview
import org.baconana.mybeautifulgit_chan.domain.forge.ForgePullRequestState
import org.baconana.mybeautifulgit_chan.domain.forge.ForgePullRequestStatus
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeRepository
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeRepositoryLink
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeRepositoryRef
import org.baconana.mybeautifulgit_chan.domain.forge.contributionState
import org.baconana.mybeautifulgit_chan.domain.forge.validForgeBranchName
import org.baconana.mybeautifulgit_chan.domain.forge.valueOrNull

/**
 * GitLab REST (v4) adapter for one explicitly activated binding.
 *
 * GitLab addresses projects by URL-encoded `path_with_namespace`, so nested
 * groups (`group/subgroup/project`) are handled as one project path rather than
 * an owner/repository pair. Permissions come from `project_access` and
 * `group_access` access levels; an absent `permissions` object stays UNKNOWN.
 *
 * Cross-project merge requests follow GitLab's model: the POST goes to the
 * source (fork) project and names the target project by numeric ID. A draft is
 * a `Draft:` title prefix; there is no draft field on the create endpoint.
 *
 * The adapter never pushes, forks, adds remotes or merges. It reads metadata,
 * finds an existing MR, builds a verified compare URL and creates an MR only
 * after the caller has shown [createPreview] and received confirmation.
 */
class GitLabAdapter(
    private val api: ForgeApiClient,
    private val tokenFor: (ForgeConnection) -> String?,
) {
    /** Validates a token before it is stored in an account or binding. */
    suspend fun verify(
        connection: ForgeConnection,
        token: String,
    ): ForgeOutcome<ForgeIdentity> {
        if (!isGitLab(connection)) {
            return failure(ForgeErrorKind.InvalidRequest, "Not a GitLab connection")
        }
        val cleanToken = token.trim()
        if (cleanToken.isEmpty()) {
            return failure(ForgeErrorKind.Unauthorized, "Sign-in required")
        }
        return fetchIdentity(GitLabSession(connection, cleanToken), refresh = true)
    }

    suspend fun identity(
        status: ForgeBindingStatus,
        refresh: Boolean = false,
    ): ForgeOutcome<ForgeIdentity> = withSession(status, ForgeCapability.Identity) { session ->
        fetchIdentity(session, refresh)
    }

    suspend fun repository(
        status: ForgeBindingStatus,
        ref: ForgeRepositoryRef,
        refresh: Boolean = false,
    ): ForgeOutcome<ForgeRepository> =
        withSession(status, ForgeCapability.RepositoryMetadata) { session ->
            fetchRepository(session, ref, refresh)
        }

    suspend fun contribution(
        status: ForgeBindingStatus,
        ref: ForgeRepositoryRef,
        refresh: Boolean = false,
    ): ForgeOutcome<ContributionState> =
        withSession(status, ForgeCapability.ContributionState) { session ->
            val identity = fetchIdentity(session, refresh)
            val login = when (identity) {
                is ForgeOutcome.Success -> identity.value.login
                is ForgeOutcome.Failure -> return@withSession ForgeOutcome.Failure(identity.error)
            }
            val repository = fetchRepository(session, ref, refresh)
            when (repository) {
                is ForgeOutcome.Success -> ForgeOutcome.Success(
                    value = contributionState(login, repository.value),
                    fromCache = repository.fromCache,
                    stale = repository.stale,
                    fetchedAtEpochMillis = repository.fetchedAtEpochMillis,
                    rateLimit = repository.rateLimit,
                )

                is ForgeOutcome.Failure ->
                    ForgeOutcome.Failure(repository.error)
            }
        }

    /**
     * Finds the newest matching MR from [source], preferring open/draft over
     * closed/merged. A null value is a confirmed "no MR", not an error.
     *
     * [target] is the project that receives the MR; [source] defaults to the
     * same project. A fork MR must pass its fork explicitly, because GitLab
     * lists it under the target project.
     */
    suspend fun findMergeRequest(
        status: ForgeBindingStatus,
        target: ForgeRepositoryRef,
        sourceBranch: String,
        targetBranch: String,
        source: ForgeRepositoryRef = target,
        refresh: Boolean = false,
    ): ForgeOutcome<ForgePullRequest?> =
        withSession(status, ForgeCapability.PullRequestLookup) { session ->
            validateLookup(target, source, sourceBranch, targetBranch)?.let {
                return@withSession ForgeOutcome.Failure(it)
            }
            val sourceProject = fetchRepository(session, source, refresh)
            val sourceId = when (sourceProject) {
                is ForgeOutcome.Success -> sourceProject.value.id
                    ?: return@withSession malformed("GitLab project has no id")

                is ForgeOutcome.Failure ->
                    return@withSession ForgeOutcome.Failure(sourceProject.error)
            }
            fetchMergeRequests(
                session = session,
                target = target,
                sourceProjectId = sourceId,
                sourceBranch = sourceBranch,
                targetBranch = targetBranch,
                refresh = refresh,
            ).mapValue { it.firstOrNull() }
        }

    /**
     * True when [branch] exists in [ref]. A 404 is a confirmed absence, not an
     * error; every other failure stays a typed error.
     */
    suspend fun branchExists(
        status: ForgeBindingStatus,
        ref: ForgeRepositoryRef,
        branch: String,
        refresh: Boolean = false,
    ): ForgeOutcome<Boolean> =
        withSession(status, ForgeCapability.RepositoryMetadata) { session ->
            validateRepositoryRef(ref)?.let { return@withSession ForgeOutcome.Failure(it) }
            if (!validForgeBranchName(branch)) {
                return@withSession failure(ForgeErrorKind.InvalidRequest, "Invalid branch")
            }
            val path = "${projectPath(ref)}/repository/branches/${encodeRef(branch)}"
            when (val result = api.get(session.connection, session.token, path, refresh = refresh)) {
                is ForgeOutcome.Success -> ForgeOutcome.Success(
                    value = true,
                    fromCache = result.fromCache,
                    stale = result.stale,
                    fetchedAtEpochMillis = result.fetchedAtEpochMillis,
                    rateLimit = result.rateLimit,
                )

                is ForgeOutcome.Failure ->
                    if (result.error.statusCode == 404) {
                        ForgeOutcome.Success(false)
                    } else {
                        ForgeOutcome.Failure(result.error)
                    }
            }
        }

    /**
     * Creates an MR after re-checking for an open duplicate. The caller must
     * show [createPreview] and obtain explicit confirmation before calling this.
     */
    suspend fun createMergeRequest(
        status: ForgeBindingStatus,
        request: ForgeMergeRequestRequest,
    ): ForgeOutcome<ForgePullRequest> =
        withSession(status, ForgeCapability.PullRequestCreate) { session ->
            validateCreate(request)?.let {
                return@withSession ForgeOutcome.Failure(it)
            }

            val sourceProject = when (
                val fetched = fetchRepository(session, request.source, refresh = false)
            ) {
                is ForgeOutcome.Success -> fetched.value
                is ForgeOutcome.Failure ->
                    return@withSession ForgeOutcome.Failure(fetched.error)
            }
            val targetProject = if (request.crossProject) {
                when (val fetched = fetchRepository(session, request.target, refresh = false)) {
                    is ForgeOutcome.Success -> fetched.value
                    is ForgeOutcome.Failure ->
                        return@withSession ForgeOutcome.Failure(fetched.error)
                }
            } else {
                sourceProject
            }
            val sourceId = sourceProject.id
                ?: return@withSession malformed("GitLab source project has no id")
            val targetId = targetProject.id
                ?: return@withSession malformed("GitLab target project has no id")
            if (request.crossProject) {
                validateFork(sourceProject, request.target)?.let {
                    return@withSession ForgeOutcome.Failure(it)
                }
            }

            val existing = fetchMergeRequests(
                session = session,
                target = request.target,
                sourceProjectId = sourceId,
                sourceBranch = request.sourceBranch,
                targetBranch = request.targetBranch,
                refresh = true,
            )
            val current = when (existing) {
                is ForgeOutcome.Success -> existing.value
                is ForgeOutcome.Failure ->
                    return@withSession ForgeOutcome.Failure(existing.error)
            }
            current.firstOrNull { it.isOpen }?.let { mr ->
                return@withSession ForgeOutcome.Failure(
                    ForgeError(
                        kind = ForgeErrorKind.Conflict,
                        message = "An open merge request already exists",
                        statusCode = 409,
                        detail = mr.url,
                    ),
                )
            }

            val path = "${projectPath(request.source)}/merge_requests"
            val payload = buildJsonObject {
                put("source_branch", request.sourceBranch)
                put("target_branch", request.targetBranch)
                put("title", mergeRequestTitle(request.title, request.draft))
                put("description", request.body)
                // GitLab creates a fork MR through the source project.
                if (request.crossProject) put("target_project_id", targetId)
            }.toString()
            val posted = api.postJson(session.connection, session.token, path, payload)
            if (posted is ForgeOutcome.Success) {
                // The preflight lookup cached an empty list; creation makes it wrong.
                api.invalidate(
                    connection = session.connection,
                    path = mergeRequestListPath(
                        target = request.target,
                        sourceBranch = request.sourceBranch,
                        targetBranch = request.targetBranch,
                    ),
                )
            }
            posted.parsePayload { response ->
                val objectPayload = when (val parsed = ForgeJson.parseObject(response.body)) {
                    is ForgeOutcome.Success -> parsed.value
                    is ForgeOutcome.Failure ->
                        return@parsePayload ForgeOutcome.Failure(parsed.error)
                }
                parseMergeRequest(
                    connection = session.connection,
                    target = request.target,
                    obj = objectPayload,
                    expectedSourceId = sourceId,
                    expectedTargetId = targetId,
                ).mapValue { it.pullRequest }
            }
        }

    /**
     * Reads the current state, mergeability and pipeline summary of one MR.
     * The MR lives in the source project, including a fork MR, so [source] is
     * the project path that is queried. This is an explicit refresh only.
     */
    suspend fun mergeRequestStatus(
        status: ForgeBindingStatus,
        source: ForgeRepositoryRef,
        iid: Int,
        refresh: Boolean = true,
    ): ForgeOutcome<ForgePullRequestStatus> =
        withSession(status, ForgeCapability.PullRequestLookup) { session ->
            validateRepositoryRef(source)?.let { return@withSession ForgeOutcome.Failure(it) }
            if (iid <= 0) {
                return@withSession failure(ForgeErrorKind.InvalidRequest, "Invalid merge request number")
            }
            val path = "${projectPath(source)}/merge_requests/$iid"
            api.get(session.connection, session.token, path, refresh = refresh).parsePayload { payload ->
                val obj = when (val parsed = ForgeJson.parseObject(payload.body)) {
                    is ForgeOutcome.Success -> parsed.value
                    is ForgeOutcome.Failure ->
                        return@parsePayload ForgeOutcome.Failure(parsed.error)
                }
                if (obj.int("iid") != iid) {
                    return@parsePayload malformed("GitLab returned a different merge request")
                }
                val stateText = obj.string("state")
                    ?: return@parsePayload malformed("GitLab merge request has no state")
                val draft = obj.boolean("draft")
                    ?: obj.boolean("work_in_progress")
                    ?: false
                val state = mergeRequestState(stateText, draft)
                    ?: return@parsePayload malformed("GitLab merge request has an unknown state")
                ForgeOutcome.Success(
                    ForgePullRequestStatus(
                        state = state,
                        mergeability = mergeRequestMergeability(state, obj),
                        checks = pipelineChecks(obj.obj("head_pipeline")?.string("status")),
                    ),
                )
            }
        }

    /** The exact PUT request shown before an edit is confirmed. */
    fun updatePreview(
        source: ForgeRepositoryRef,
        iid: Int,
        title: String,
        body: String,
        draft: Boolean,
    ): ForgePullRequestEditPreview {
        val finalTitle = mergeRequestTitle(title, draft)
        return ForgePullRequestEditPreview(
            method = "PUT",
            path = "${projectPath(source)}/merge_requests/$iid",
            title = finalTitle,
            bodyChars = body.length,
            draft = hasDraftTitle(finalTitle),
        )
    }

    /**
     * Updates title and description of an existing MR. The MR is addressed by
     * its source project. A draft keeps the `Draft:` title prefix.
     */
    suspend fun updateMergeRequest(
        status: ForgeBindingStatus,
        source: ForgeRepositoryRef,
        target: ForgeRepositoryRef,
        iid: Int,
        title: String,
        body: String,
        draft: Boolean,
    ): ForgeOutcome<ForgePullRequest> =
        withSession(status, ForgeCapability.PullRequestCreate) { session ->
            validateRepositoryRef(source)?.let { return@withSession ForgeOutcome.Failure(it) }
            validateRepositoryRef(target)?.let { return@withSession ForgeOutcome.Failure(it) }
            if (iid <= 0) {
                return@withSession failure(ForgeErrorKind.InvalidRequest, "Invalid merge request number")
            }
            val finalTitle = mergeRequestTitle(title, draft)
            if (finalTitle.isEmpty()) {
                return@withSession failure(ForgeErrorKind.InvalidRequest, "Merge request title is required")
            }
            if (finalTitle.length > MAX_TITLE_CHARS) {
                return@withSession failure(ForgeErrorKind.InvalidRequest, "Merge request title is too long")
            }
            if (body.length > MAX_BODY_CHARS) {
                return@withSession failure(ForgeErrorKind.InvalidRequest, "Merge request body is too long")
            }
            val path = "${projectPath(source)}/merge_requests/$iid"
            val payload = buildJsonObject {
                put("title", finalTitle)
                put("description", body)
            }.toString()
            val response = when (
                val sent = api.putJson(session.connection, session.token, path, payload)
            ) {
                is ForgeOutcome.Success -> sent.value
                is ForgeOutcome.Failure -> return@withSession ForgeOutcome.Failure(sent.error)
            }
            val obj = when (val parsed = ForgeJson.parseObject(response.body)) {
                is ForgeOutcome.Success -> parsed.value
                is ForgeOutcome.Failure -> return@withSession ForgeOutcome.Failure(parsed.error)
            }
            val updated = when (
                val parsed = parseMergeRequest(session.connection, target, obj)
            ) {
                is ForgeOutcome.Success -> parsed.value.pullRequest
                is ForgeOutcome.Failure -> return@withSession ForgeOutcome.Failure(parsed.error)
            }
            api.invalidate(session.connection, path)
            api.invalidate(
                session.connection,
                mergeRequestListPath(target, updated.headBranch, updated.baseBranch),
            )
            ForgeOutcome.Success(updated)
        }

    /**
     * The exact action that will be sent, without a token. Show this to the
     * user before [createMergeRequest]. The final title includes `Draft:`.
     */
    fun createPreview(request: ForgeMergeRequestRequest): ForgeMergeRequestPreview {
        val title = mergeRequestTitle(request.title, request.draft)
        return ForgeMergeRequestPreview(
            method = "POST",
            path = "${projectPath(request.source)}/merge_requests",
            title = title,
            sourceProject = request.source.fullName,
            sourceBranch = request.sourceBranch,
            targetProject = request.target.fullName,
            targetBranch = request.targetBranch,
            // GitLab derives draft from the title, so that is the truth shown.
            draft = hasDraftTitle(title),
            bodyChars = request.body.length,
            crossProject = request.crossProject,
        )
    }

    /**
     * Builds a compare URL only from the API-provided repository `web_url`.
     *
     * For a fork, the page is the upstream project and the fork's numeric ID
     * is passed as `from_project_id`. [headProjectId] allows comparing an
     * upstream repository against a fork without guessing its namespace.
     */
    fun compareUrl(
        connection: ForgeConnection,
        repository: ForgeRepository,
        base: String,
        head: String,
        headProjectId: Long? = null,
    ): ForgeCompareLink {
        fun invalid(reason: String) = ForgeCompareLink(
            url = null,
            base = base,
            head = head,
            verified = false,
            reason = reason,
        )
        if (!isGitLab(connection)) return invalid("Not a GitLab connection")
        if (!validForgeBranchName(base) || !validForgeBranchName(head)) return invalid("Invalid branch")
        if (headProjectId != null && headProjectId <= 0) {
            return invalid("Invalid head project")
        }
        val page = repository.canonical ?: return invalid("Fork upstream is unknown")
        val pageUrl = page.htmlUrl ?: return invalid("Repository URL is not verified")
        if (!isVerifiedRepositoryUrl(connection, pageUrl, page.ref)) {
            return invalid("Repository URL is not verified")
        }
        val fromProjectId = headProjectId ?: if (repository.fork) repository.id else null
        if (repository.fork && fromProjectId == null) {
            return invalid("Fork project id is unknown")
        }
        val fromQuery = fromProjectId?.let { "?from_project_id=$it" }.orEmpty()
        return ForgeCompareLink(
            url = "${pageUrl.trimEnd('/')}/-/compare/${encodeRef(base)}...${encodeRef(head)}$fromQuery",
            base = base,
            head = head,
            verified = true,
        )
    }

    private suspend fun fetchIdentity(
        session: GitLabSession,
        refresh: Boolean,
    ): ForgeOutcome<ForgeIdentity> =
        api.get(
            connection = session.connection,
            token = session.token,
            path = "/user",
            refresh = refresh,
        ).parsePayload { payload ->
            val obj = when (val parsed = ForgeJson.parseObject(payload.body)) {
                is ForgeOutcome.Success -> parsed.value
                is ForgeOutcome.Failure -> return@parsePayload ForgeOutcome.Failure(parsed.error)
            }
            val username = obj.string("username")
                ?: return@parsePayload malformed("GitLab user has no username")
            ForgeOutcome.Success(
                ForgeIdentity(
                    id = obj.long("id"),
                    login = username,
                    name = obj.string("name"),
                    avatarUrl = obj.string("avatar_url")?.takeIf { it.startsWith("https://") },
                ),
            )
        }

    private suspend fun fetchRepository(
        session: GitLabSession,
        ref: ForgeRepositoryRef,
        refresh: Boolean,
    ): ForgeOutcome<ForgeRepository> {
        validateRepositoryRef(ref)?.let { return ForgeOutcome.Failure(it) }
        return api.get(
            connection = session.connection,
            token = session.token,
            path = projectPath(ref),
            refresh = refresh,
        ).parsePayload { payload ->
            val obj = when (val parsed = ForgeJson.parseObject(payload.body)) {
                is ForgeOutcome.Success -> parsed.value
                is ForgeOutcome.Failure -> return@parsePayload ForgeOutcome.Failure(parsed.error)
            }
            parseRepository(session.connection, ref, obj)
        }
    }

    private suspend fun fetchMergeRequests(
        session: GitLabSession,
        target: ForgeRepositoryRef,
        sourceProjectId: Long,
        sourceBranch: String,
        targetBranch: String,
        refresh: Boolean,
    ): ForgeOutcome<List<ForgePullRequest>> =
        api.get(
            connection = session.connection,
            token = session.token,
            path = mergeRequestListPath(target, sourceBranch, targetBranch),
            refresh = refresh,
        ).parsePayload { payload ->
            val root = when (val parsed = ForgeJson.parse(payload.body)) {
                is ForgeOutcome.Success -> parsed.value
                is ForgeOutcome.Failure -> return@parsePayload ForgeOutcome.Failure(parsed.error)
            }
            val array = root as? JsonArray
                ?: return@parsePayload malformed("GitLab merge request list is not an array")
            val result = mutableListOf<ForgePullRequest>()
            array.forEach { element ->
                val obj = element as? JsonObject
                    ?: return@parsePayload malformed("GitLab merge request entry is not an object")
                val parsed = when (
                    val mr = parseMergeRequest(
                        connection = session.connection,
                        target = target,
                        obj = obj,
                    )
                ) {
                    is ForgeOutcome.Success -> mr.value
                    is ForgeOutcome.Failure ->
                        return@parsePayload ForgeOutcome.Failure(mr.error)
                }
                // The list filter cannot identify a fork, so compare the source
                // project ID as well: two forks can share a branch name.
                if (parsed.sourceProjectId == sourceProjectId &&
                    parsed.pullRequest.headBranch == sourceBranch &&
                    parsed.pullRequest.baseBranch == targetBranch
                ) {
                    result += parsed.pullRequest
                }
            }
            ForgeOutcome.Success(
                result.sortedWith(
                    compareByDescending<ForgePullRequest> { it.isOpen }
                        .thenByDescending { it.number },
                ),
            )
        }

    private fun parseRepository(
        connection: ForgeConnection,
        expected: ForgeRepositoryRef,
        obj: JsonObject,
    ): ForgeOutcome<ForgeRepository> {
        val path = obj.string("path_with_namespace")
            ?: return malformed("GitLab project has no path_with_namespace")
        val ref = parseProjectPath(path)
            ?: return malformed("GitLab project has an invalid path")
        if (!ref.owner.equals(expected.owner, ignoreCase = true) ||
            !ref.name.equals(expected.name, ignoreCase = true)
        ) {
            return malformed("GitLab returned a different project")
        }
        val webUrl = obj.string("web_url")
            ?: return malformed("GitLab project has no web_url")
        if (!isVerifiedRepositoryUrl(connection, webUrl, ref)) {
            return malformed("GitLab project URL is not verified")
        }
        val visibility = obj.string("visibility")
            ?: return malformed("GitLab project has no visibility")
        val forkedFrom = obj.obj("forked_from_project")
        return ForgeOutcome.Success(
            ForgeRepository(
                id = obj.long("id"),
                ref = ref,
                htmlUrl = webUrl,
                defaultBranch = obj.string("default_branch").orEmpty(),
                // GitLab "internal" is visible to signed-in users, not public.
                private = !visibility.equals("public", ignoreCase = true),
                fork = forkedFrom != null,
                parent = parseRepositoryLink(connection, forkedFrom),
                source = null,
                permissions = parsePermissions(obj.obj("permissions")),
            ),
        )
    }

    private fun parseRepositoryLink(
        connection: ForgeConnection,
        element: JsonObject?,
    ): ForgeRepositoryLink? {
        if (element == null) return null
        val path = element.string("path_with_namespace") ?: return null
        val ref = parseProjectPath(path) ?: return null
        val webUrl = element.string("web_url")
            ?.takeIf { isVerifiedRepositoryUrl(connection, it, ref) }
        return ForgeRepositoryLink(
            ref = ref,
            htmlUrl = webUrl,
            defaultBranch = element.string("default_branch").orEmpty(),
            permissions = parsePermissions(element.obj("permissions")),
            id = element.long("id"),
        )
    }

    /**
     * GitLab returns `project_access` for the project and `group_access` for
     * the group. The effective level is the higher of the two; absent access
     * objects mean UNKNOWN, not "no permission".
     */
    private fun parsePermissions(element: JsonObject?): ForgePermissions {
        val obj = element ?: return ForgePermissions()
        val level = listOfNotNull(
            obj.obj("project_access")?.int("access_level"),
            obj.obj("group_access")?.int("access_level"),
        ).maxOrNull() ?: return ForgePermissions()
        return permissionsForLevel(level)
    }

    private fun permissionsForLevel(level: Int): ForgePermissions = ForgePermissions(
        admin = level >= ACCESS_OWNER,
        maintain = level >= ACCESS_MAINTAINER,
        push = level >= ACCESS_DEVELOPER,
        triage = null,
        pull = level >= ACCESS_REPORTER,
    )

    private fun parseMergeRequest(
        connection: ForgeConnection,
        target: ForgeRepositoryRef,
        obj: JsonObject,
        expectedSourceId: Long? = null,
        expectedTargetId: Long? = null,
    ): ForgeOutcome<ParsedMergeRequest> {
        val iid = obj.int("iid")?.takeIf { it > 0 }
            ?: return malformed("GitLab merge request has no iid")
        val title = obj.string("title")
            ?: return malformed("GitLab merge request has no title")
        val url = obj.string("web_url")
            ?: return malformed("GitLab merge request has no web_url")
        if (!isVerifiedMergeRequestUrl(connection, url, target, iid)) {
            return malformed("GitLab merge request URL is not verified")
        }
        val stateText = obj.string("state")
            ?: return malformed("GitLab merge request has no state")
        val draft = obj.boolean("draft")
            ?: obj.boolean("work_in_progress")
            ?: hasDraftTitle(title)
        val state = mergeRequestState(stateText, draft)
            ?: return malformed("GitLab merge request has an unknown state")
        val sourceBranch = obj.string("source_branch")
            ?: return malformed("GitLab merge request has no source branch")
        val targetBranch = obj.string("target_branch")
            ?: return malformed("GitLab merge request has no target branch")
        val sourceProjectId = obj.long("source_project_id")
        val targetProjectId = obj.long("target_project_id")
        if (expectedSourceId != null && sourceProjectId != expectedSourceId) {
            return malformed("GitLab merge request belongs to another source project")
        }
        if (expectedTargetId != null && targetProjectId != expectedTargetId) {
            return malformed("GitLab merge request belongs to another target project")
        }
        return ForgeOutcome.Success(
            ParsedMergeRequest(
                pullRequest = ForgePullRequest(
                    number = iid,
                    title = title,
                    url = url,
                    state = state,
                    // A GitLab list response carries the source project ID, not
                    // its namespace, so the owner stays unknown.
                    headOwner = null,
                    headBranch = sourceBranch,
                    baseBranch = targetBranch,
                    draft = draft,
                    body = obj.string("description").orEmpty(),
                ),
                sourceProjectId = sourceProjectId,
                targetProjectId = targetProjectId,
            ),
        )
    }

    private fun validateFork(
        source: ForgeRepository,
        target: ForgeRepositoryRef,
    ): ForgeError? {
        if (!source.fork) {
            return ForgeError(
                ForgeErrorKind.InvalidRequest,
                "Source project is not a fork of the target",
            )
        }
        val parent = source.canonical?.ref
            ?: return ForgeError(
                ForgeErrorKind.InvalidRequest,
                "Source project parent is unknown",
            )
        if (!parent.fullName.equals(target.fullName, ignoreCase = true)) {
            return ForgeError(
                ForgeErrorKind.InvalidRequest,
                "Source project is not a fork of the target project",
            )
        }
        return null
    }

    private fun validateCreate(request: ForgeMergeRequestRequest): ForgeError? {
        validateLookup(
            target = request.target,
            source = request.source,
            sourceBranch = request.sourceBranch,
            targetBranch = request.targetBranch,
        )?.let { return it }
        val title = mergeRequestTitle(request.title, request.draft)
        if (title.isEmpty()) {
            return ForgeError(ForgeErrorKind.InvalidRequest, "Merge request title is required")
        }
        if (title.length > MAX_TITLE_CHARS) {
            return ForgeError(ForgeErrorKind.InvalidRequest, "Merge request title is too long")
        }
        if (request.body.length > MAX_BODY_CHARS) {
            return ForgeError(ForgeErrorKind.InvalidRequest, "Merge request body is too long")
        }
        return null
    }

    private fun validateLookup(
        target: ForgeRepositoryRef,
        source: ForgeRepositoryRef,
        sourceBranch: String,
        targetBranch: String,
    ): ForgeError? {
        validateRepositoryRef(target)?.let { return it }
        validateRepositoryRef(source)?.let { return it }
        if (!validForgeBranchName(sourceBranch)) {
            return ForgeError(ForgeErrorKind.InvalidRequest, "Invalid source branch")
        }
        if (!validForgeBranchName(targetBranch)) {
            return ForgeError(ForgeErrorKind.InvalidRequest, "Invalid target branch")
        }
        return null
    }

    private fun mergeRequestState(
        stateText: String,
        draft: Boolean,
    ): ForgePullRequestState? = when {
        stateText.equals("merged", ignoreCase = true) -> ForgePullRequestState.Merged
        stateText.equals("closed", ignoreCase = true) -> ForgePullRequestState.Closed
        stateText.equals("opened", ignoreCase = true) ||
            stateText.equals("locked", ignoreCase = true) ->
            if (draft) ForgePullRequestState.Draft else ForgePullRequestState.Open

        else -> null
    }

    private fun mergeRequestMergeability(
        state: ForgePullRequestState,
        obj: JsonObject,
    ): ForgeMergeability {
        if (state != ForgePullRequestState.Open && state != ForgePullRequestState.Draft) {
            return ForgeMergeability.Unknown
        }
        when (obj.string("detailed_merge_status")?.lowercase()) {
            "mergeable" -> return ForgeMergeability.Mergeable
            "conflict" -> return ForgeMergeability.Conflicting
            "checking", "unchecked", "preparing" -> return ForgeMergeability.Unknown
            null -> Unit
            else -> return ForgeMergeability.Blocked
        }
        return when {
            obj.boolean("has_conflicts") == true -> ForgeMergeability.Conflicting
            obj.string("merge_status")?.equals("can_be_merged", ignoreCase = true) == true ->
                ForgeMergeability.Mergeable

            obj.string("merge_status")?.equals("cannot_be_merged", ignoreCase = true) == true ->
                ForgeMergeability.Conflicting

            else -> ForgeMergeability.Unknown
        }
    }

    private fun pipelineChecks(status: String?): ForgeChecksState = when (status?.lowercase()) {
        "success" -> ForgeChecksState.Passing
        "failed", "canceled" -> ForgeChecksState.Failing
        "running", "pending", "created", "preparing", "waiting_for_resource",
        "manual", "scheduled" -> ForgeChecksState.Pending

        else -> ForgeChecksState.Unknown
    }

    private fun validateRepositoryRef(ref: ForgeRepositoryRef): ForgeError? =
        if (!ForgeRepositoryRef.validNamespace(ref.owner) ||
            !ForgeRepositoryRef.validSegment(ref.name)
        ) {
            ForgeError(ForgeErrorKind.InvalidRequest, "Invalid project path")
        } else {
            null
        }

    private fun mergeRequestTitle(title: String, draft: Boolean): String {
        val clean = title.trim()
        if (clean.isEmpty()) return ""
        if (!draft || hasDraftTitle(clean)) return clean
        return "Draft: $clean"
    }

    private fun hasDraftTitle(title: String): Boolean = DRAFT_PREFIX.containsMatchIn(title)

    private fun parseProjectPath(path: String): ForgeRepositoryRef? {
        val slash = path.lastIndexOf('/')
        if (slash <= 0 || slash == path.lastIndex) return null
        return ForgeRepositoryRef.takeIfValidNamespace(
            namespace = path.substring(0, slash),
            name = path.substring(slash + 1),
        )
    }

    private fun mergeRequestListPath(
        target: ForgeRepositoryRef,
        sourceBranch: String,
        targetBranch: String,
    ): String {
        val query = listOf(
            "state=all",
            "source_branch=${encodeQuery(sourceBranch)}",
            "target_branch=${encodeQuery(targetBranch)}",
            "per_page=100",
        ).joinToString("&")
        return "${projectPath(target)}/merge_requests?$query"
    }

    /** GitLab addresses a project by its URL-encoded full namespace path. */
    private fun projectPath(ref: ForgeRepositoryRef): String =
        "/projects/${encodeQuery(ref.fullName)}"

    private fun isVerifiedRepositoryUrl(
        connection: ForgeConnection,
        raw: String,
        ref: ForgeRepositoryRef,
    ): Boolean {
        val uri = webUri(connection, raw) ?: return false
        if (uri.rawQuery != null || uri.rawFragment != null) return false
        val expected = "/${ref.fullName}"
        return uri.path.orEmpty().trimEnd('/').equals(expected, ignoreCase = true)
    }

    private fun isVerifiedMergeRequestUrl(
        connection: ForgeConnection,
        raw: String,
        target: ForgeRepositoryRef,
        iid: Int,
    ): Boolean {
        val uri = webUri(connection, raw) ?: return false
        if (uri.rawQuery != null || uri.rawFragment != null) return false
        val expected = "/${target.fullName}/-/merge_requests/$iid"
        return uri.path.orEmpty().trimEnd('/').equals(expected, ignoreCase = true)
    }

    private fun webUri(connection: ForgeConnection, raw: String): URI? {
        val uri = runCatching { URI(raw.trim()) }.getOrNull() ?: return null
        if (!uri.scheme.equals("https", ignoreCase = true)) return null
        if (!uri.host.equals(connection.host, ignoreCase = true)) return null
        if (uri.port != -1 && uri.port != 443) return null
        if (uri.rawUserInfo != null) return null
        return uri
    }

    private fun isGitLab(connection: ForgeConnection): Boolean =
        connection.providerId.equals(ForgeProviders.GitLab.id, ignoreCase = true) &&
            connection.host.equals("gitlab.com", ignoreCase = true)

    private suspend fun <T> withSession(
        status: ForgeBindingStatus,
        capability: ForgeCapability,
        block: suspend (GitLabSession) -> ForgeOutcome<T>,
    ): ForgeOutcome<T> = when (val auth = authorize(status, capability)) {
        is AuthResult.Granted -> block(auth.session)
        is AuthResult.Denied -> ForgeOutcome.Failure(auth.error)
    }

    private fun authorize(
        status: ForgeBindingStatus,
        capability: ForgeCapability,
    ): AuthResult {
        val connection = status.connection
            ?: return AuthResult.Denied(
                ForgeError(ForgeErrorKind.Unauthorized, "Sign-in required"),
            )
        if (!isGitLab(connection) ||
            !status.provider?.id.equals(ForgeProviders.GitLab.id, ignoreCase = true)
        ) {
            return AuthResult.Denied(
                ForgeError(ForgeErrorKind.InvalidRequest, "Not a GitLab connection"),
            )
        }
        if (!status.usesProviderApi) {
            return AuthResult.Denied(
                ForgeError(ForgeErrorKind.Forbidden, "Provider API is not active for this binding"),
            )
        }
        if (capability !in status.capabilities) {
            return AuthResult.Denied(
                ForgeError(
                    kind = ForgeErrorKind.Forbidden,
                    message = "Capability is not enabled for this repository",
                    detail = capability.label,
                ),
            )
        }
        val token = tokenFor(connection)?.trim().orEmpty()
        if (token.isEmpty()) {
            return AuthResult.Denied(
                ForgeError(ForgeErrorKind.Unauthorized, "Sign-in required"),
            )
        }
        return AuthResult.Granted(GitLabSession(connection, token))
    }

    private fun encodeQuery(value: String): String =
        URLEncoder.encode(value, Charsets.UTF_8)

    /** GitLab decodes fully encoded refs, including `%2F` inside a branch. */
    private fun encodeRef(value: String): String =
        URLEncoder.encode(value, Charsets.UTF_8).replace("+", "%20")

    private fun <T> malformed(detail: String): ForgeOutcome<T> =
        ForgeOutcome.Failure(
            ForgeError(
                kind = ForgeErrorKind.Malformed,
                message = "GitLab response is invalid",
                detail = detail.take(200),
            ),
        )

    private fun <T> failure(kind: ForgeErrorKind, message: String): ForgeOutcome<T> =
        ForgeOutcome.Failure(ForgeError(kind, message))

    private fun <T> ForgeOutcome<ForgeApiPayload>.parsePayload(
        transform: (ForgeApiPayload) -> ForgeOutcome<T>,
    ): ForgeOutcome<T> = when (this) {
        is ForgeOutcome.Success -> when (val parsed = transform(value)) {
            is ForgeOutcome.Success -> parsed.copy(
                fromCache = fromCache,
                stale = stale,
                fetchedAtEpochMillis = fetchedAtEpochMillis,
                rateLimit = rateLimit,
            )

            is ForgeOutcome.Failure -> parsed
        }

        is ForgeOutcome.Failure -> ForgeOutcome.Failure(
            error = error,
            staleValue = staleValue?.let { transform(it).valueOrNull() },
        )
    }

    private fun <T, R> ForgeOutcome<T>.mapValue(transform: (T) -> R): ForgeOutcome<R> =
        when (this) {
            is ForgeOutcome.Success -> ForgeOutcome.Success(
                value = transform(value),
                fromCache = fromCache,
                stale = stale,
                fetchedAtEpochMillis = fetchedAtEpochMillis,
                rateLimit = rateLimit,
            )

            is ForgeOutcome.Failure -> ForgeOutcome.Failure(error, staleValue?.let(transform))
        }

    private fun JsonObject.string(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }

    private fun JsonObject.boolean(key: String): Boolean? =
        (this[key] as? JsonPrimitive)?.booleanOrNull

    private fun JsonObject.long(key: String): Long? =
        (this[key] as? JsonPrimitive)?.longOrNull

    private fun JsonObject.int(key: String): Int? =
        (this[key] as? JsonPrimitive)?.intOrNull

    private fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject

    private data class GitLabSession(
        val connection: ForgeConnection,
        val token: String,
    )

    private data class ParsedMergeRequest(
        val pullRequest: ForgePullRequest,
        val sourceProjectId: Long?,
        val targetProjectId: Long?,
    )

    private sealed interface AuthResult {
        data class Granted(val session: GitLabSession) : AuthResult
        data class Denied(val error: ForgeError) : AuthResult
    }

    private companion object {
        const val MAX_TITLE_CHARS = 256
        const val MAX_BODY_CHARS = 65_536

        /** GitLab access levels; Developer is the first level that can push. */
        const val ACCESS_REPORTER = 20
        const val ACCESS_DEVELOPER = 30
        const val ACCESS_MAINTAINER = 40
        const val ACCESS_OWNER = 50

        val DRAFT_PREFIX = Regex("(?i)^(draft|wip)\\s*:")
    }
}
