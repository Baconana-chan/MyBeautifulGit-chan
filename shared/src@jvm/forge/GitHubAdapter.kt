package org.baconana.mybeautifulgit_chan.forge

import java.net.URI
import java.net.URLEncoder
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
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
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeOutcome
import org.baconana.mybeautifulgit_chan.domain.forge.ForgePermissions
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeProviders
import org.baconana.mybeautifulgit_chan.domain.forge.ForgePullRequest
import org.baconana.mybeautifulgit_chan.domain.forge.ForgePullRequestEditPreview
import org.baconana.mybeautifulgit_chan.domain.forge.ForgePullRequestPreview
import org.baconana.mybeautifulgit_chan.domain.forge.ForgePullRequestRequest
import org.baconana.mybeautifulgit_chan.domain.forge.ForgePullRequestState
import org.baconana.mybeautifulgit_chan.domain.forge.ForgePullRequestStatus
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeRepository
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeRepositoryLink
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeRepositoryRef
import org.baconana.mybeautifulgit_chan.domain.forge.contributionState
import org.baconana.mybeautifulgit_chan.domain.forge.validForgeBranchName
import org.baconana.mybeautifulgit_chan.domain.forge.valueOrNull

/**
 * GitHub REST adapter for one explicitly activated binding.
 *
 * Every repository operation takes [ForgeBindingStatus] and checks both the
 * binding capability and the connection before any request. A connection on
 * its own is never enough: [verify] is the only entry point that works before a
 * binding exists, and it is used to validate a newly entered token.
 *
 * The adapter never pushes, forks, adds remotes or merges. It reads metadata,
 * finds an existing PR, builds a verified compare URL and creates a PR only
 * after the caller has shown [createPreview] and received confirmation.
 */
class GitHubAdapter(
    private val api: ForgeApiClient,
    private val tokenFor: (ForgeConnection) -> String?,
) {
    /** Validates a token before it is stored in an account or binding. */
    suspend fun verify(
        connection: ForgeConnection,
        token: String,
    ): ForgeOutcome<ForgeIdentity> {
        if (!isGitHub(connection)) {
            return failure(ForgeErrorKind.InvalidRequest, "Not a GitHub connection")
        }
        val cleanToken = token.trim()
        if (cleanToken.isEmpty()) {
            return failure(ForgeErrorKind.Unauthorized, "Sign-in required")
        }
        return fetchIdentity(GitHubSession(connection, cleanToken), refresh = true)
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
     * Finds the newest matching PR, preferring open/draft over closed/merged.
     * A null value is a confirmed "no PR", not an error.
     */
    suspend fun findPullRequest(
        status: ForgeBindingStatus,
        target: ForgeRepositoryRef,
        headOwner: String,
        headBranch: String,
        base: String,
        refresh: Boolean = false,
    ): ForgeOutcome<ForgePullRequest?> =
        withSession(status, ForgeCapability.PullRequestLookup) { session ->
            validateLookup(target, headOwner, headBranch, base)?.let {
                return@withSession ForgeOutcome.Failure(it)
            }
            findPullRequests(
                session = session,
                target = target,
                headOwner = headOwner.trim(),
                headBranch = headBranch,
                base = base,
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
            val path = "${repoPath(ref)}/branches/${encodePathSegment(branch)}"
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
     * Creates a PR after re-checking for an open duplicate. The caller must
     * show [createPreview] and obtain explicit confirmation before calling this.
     */
    suspend fun createPullRequest(
        status: ForgeBindingStatus,
        request: ForgePullRequestRequest,
    ): ForgeOutcome<ForgePullRequest> =
        withSession(status, ForgeCapability.PullRequestCreate) { session ->
            validateCreate(request)?.let {
                return@withSession ForgeOutcome.Failure(it)
            }
            val headOwner = request.headOwner.trim()
            val existing = findPullRequests(
                session = session,
                target = request.target,
                headOwner = headOwner,
                headBranch = request.headBranch,
                base = request.base,
                refresh = true,
            )
            val current = when (existing) {
                is ForgeOutcome.Success -> existing.value
                is ForgeOutcome.Failure ->
                    return@withSession ForgeOutcome.Failure(existing.error)
            }
            current.firstOrNull { it.isOpen }?.let { pr ->
                return@withSession ForgeOutcome.Failure(
                    ForgeError(
                        kind = ForgeErrorKind.Conflict,
                        message = "An open pull request already exists",
                        statusCode = 409,
                        detail = pr.url,
                    ),
                )
            }

            val path = "${repoPath(request.target)}/pulls"
            val payload = buildJsonObject {
                put("title", request.title.trim())
                put("body", request.body)
                put("head", createHead(request.target, headOwner, request.headBranch))
                put("base", request.base)
                put("draft", request.draft)
            }.toString()
            val posted = api.postJson(session.connection, session.token, path, payload)
            if (posted is ForgeOutcome.Success) {
                // The preflight lookup cached an empty list; creation makes it wrong.
                api.invalidate(
                    connection = session.connection,
                    path = pullLookupPath(
                        target = request.target,
                        headOwner = headOwner,
                        headBranch = request.headBranch,
                        base = request.base,
                    ),
                )
            }
            posted.parsePayload { response ->
                val objectPayload = when (val parsed = ForgeJson.parseObject(response.body)) {
                    is ForgeOutcome.Success -> parsed.value
                    is ForgeOutcome.Failure ->
                        return@parsePayload ForgeOutcome.Failure(parsed.error)
                }
                parsePullRequest(session.connection, request.target, objectPayload)
            }
        }

    /**
     * Reads the current state, mergeability and check summary of one PR.
     * This is an explicit refresh, never a background poll. A failed check-run
     * request leaves the PR status intact and reports checks as unknown.
     */
    suspend fun pullRequestStatus(
        status: ForgeBindingStatus,
        target: ForgeRepositoryRef,
        number: Int,
        refresh: Boolean = true,
    ): ForgeOutcome<ForgePullRequestStatus> =
        withSession(status, ForgeCapability.PullRequestLookup) { session ->
            validateRepositoryRef(target)?.let { return@withSession ForgeOutcome.Failure(it) }
            if (number <= 0) {
                return@withSession failure(ForgeErrorKind.InvalidRequest, "Invalid pull request number")
            }
            val path = "${repoPath(target)}/pulls/$number"
            val payload = when (
                val fetched = api.get(session.connection, session.token, path, refresh = refresh)
            ) {
                is ForgeOutcome.Success -> fetched.value
                is ForgeOutcome.Failure -> return@withSession ForgeOutcome.Failure(fetched.error)
            }
            val obj = when (val parsed = ForgeJson.parseObject(payload.body)) {
                is ForgeOutcome.Success -> parsed.value
                is ForgeOutcome.Failure -> return@withSession ForgeOutcome.Failure(parsed.error)
            }
            if (obj.int("number") != number) {
                return@withSession malformed("GitHub returned a different pull request")
            }
            val stateText = obj.string("state")
                ?: return@withSession malformed("GitHub pull request has no state")
            val draft = obj.boolean("draft") ?: false
            val merged = obj.string("merged_at") != null
            val state = parseState(stateText, draft, merged)
                ?: return@withSession malformed("GitHub pull request has an unknown state")
            val sha = obj.obj("head")?.string("sha")
            val checks = if (
                (state == ForgePullRequestState.Open || state == ForgePullRequestState.Draft) &&
                !sha.isNullOrBlank() &&
                ForgeCapability.Checks in status.capabilities
            ) {
                fetchCheckRuns(session, target, sha)
            } else {
                null
            }
            ForgeOutcome.Success(
                ForgePullRequestStatus(
                    state = state,
                    mergeability = mergeability(state, obj),
                    checks = checks?.state ?: ForgeChecksState.Unknown,
                    checksPassed = checks?.passed ?: 0,
                    checksPending = checks?.pending ?: 0,
                    checksFailed = checks?.failed ?: 0,
                ),
            )
        }

    /**
     * The exact action that will be sent, without a token. Show this to the
     * user before [createPullRequest].
     */
    fun createPreview(request: ForgePullRequestRequest): ForgePullRequestPreview =
        ForgePullRequestPreview(
            method = "POST",
            path = "${repoPath(request.target)}/pulls",
            title = request.title.trim(),
            head = createHead(request.target, request.headOwner.trim(), request.headBranch),
            base = request.base,
            draft = request.draft,
            bodyChars = request.body.length,
        )

    /** The exact PATCH request shown before an edit is confirmed. */
    fun updatePreview(
        target: ForgeRepositoryRef,
        number: Int,
        title: String,
        body: String,
    ): ForgePullRequestEditPreview = ForgePullRequestEditPreview(
        method = "PATCH",
        path = "${repoPath(target)}/pulls/$number",
        title = title.trim(),
        bodyChars = body.length,
        draft = false,
    )

    /**
     * Updates title and body of an existing PR. Draft state is not changed:
     * GitHub needs GraphQL for that, which 1.1 does not use.
     */
    suspend fun updatePullRequest(
        status: ForgeBindingStatus,
        target: ForgeRepositoryRef,
        number: Int,
        title: String,
        body: String,
    ): ForgeOutcome<ForgePullRequest> =
        withSession(status, ForgeCapability.PullRequestCreate) { session ->
            validateRepositoryRef(target)?.let { return@withSession ForgeOutcome.Failure(it) }
            if (number <= 0) {
                return@withSession failure(ForgeErrorKind.InvalidRequest, "Invalid pull request number")
            }
            val cleanTitle = title.trim()
            if (cleanTitle.isEmpty()) {
                return@withSession failure(ForgeErrorKind.InvalidRequest, "Pull request title is required")
            }
            if (cleanTitle.length > MAX_TITLE_CHARS) {
                return@withSession failure(ForgeErrorKind.InvalidRequest, "Pull request title is too long")
            }
            if (body.length > MAX_BODY_CHARS) {
                return@withSession failure(ForgeErrorKind.InvalidRequest, "Pull request body is too long")
            }
            val path = "${repoPath(target)}/pulls/$number"
            val payload = buildJsonObject {
                put("title", cleanTitle)
                put("body", body)
            }.toString()
            val response = when (
                val sent = api.patchJson(session.connection, session.token, path, payload)
            ) {
                is ForgeOutcome.Success -> sent.value
                is ForgeOutcome.Failure -> return@withSession ForgeOutcome.Failure(sent.error)
            }
            val obj = when (val parsed = ForgeJson.parseObject(response.body)) {
                is ForgeOutcome.Success -> parsed.value
                is ForgeOutcome.Failure -> return@withSession ForgeOutcome.Failure(parsed.error)
            }
            val updated = when (val parsed = parsePullRequest(session.connection, target, obj)) {
                is ForgeOutcome.Success -> parsed.value
                is ForgeOutcome.Failure -> return@withSession ForgeOutcome.Failure(parsed.error)
            }
            api.invalidate(session.connection, path)
            api.invalidate(
                session.connection,
                pullLookupPath(
                    target = target,
                    headOwner = updated.headOwner ?: target.owner,
                    headBranch = updated.headBranch,
                    base = updated.baseBranch,
                ),
            )
            ForgeOutcome.Success(updated)
        }

    /**
     * Builds a compare URL only from the API-provided repository `html_url`.
     * A constructed repository with a foreign or insecure URL gets no link.
     *
     * [head] may be a branch or `owner:branch` for a fork PR.
     */
    fun compareUrl(
        connection: ForgeConnection,
        repository: ForgeRepository,
        base: String,
        head: String,
    ): ForgeCompareLink {
        val invalid = { reason: String ->
            ForgeCompareLink(
                url = null,
                base = base,
                head = head,
                verified = false,
                reason = reason,
            )
        }
        if (!isGitHub(connection)) return invalid("Not a GitHub connection")
        if (!validForgeBranchName(base)) return invalid("Invalid base branch")
        val parsedHead = parseHead(head) ?: return invalid("Invalid head branch")
        // A fork compare belongs on the parent/canonical page: the branch is
        // pushed to the fork, while base lives in the upstream repository.
        val page = (if (repository.fork) repository.upstream else repository.canonical)
            ?: return invalid("Fork upstream is unknown")
        val pageUrl = page.htmlUrl ?: return invalid("Repository URL is not verified")
        if (!isVerifiedRepositoryUrl(connection, pageUrl, page.ref)) {
            return invalid("Repository URL is not verified")
        }
        val encodedBase = encodeRef(base)
        val encodedHead = parsedHead.owner?.let { owner ->
            "${encodeRef(owner)}:${encodeRef(parsedHead.branch)}"
        } ?: encodeRef(parsedHead.branch)
        return ForgeCompareLink(
            url = "${pageUrl.trimEnd('/')}/compare/$encodedBase...$encodedHead",
            base = base,
            head = head,
            verified = true,
        )
    }

    private suspend fun fetchIdentity(
        session: GitHubSession,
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
            val login = obj.string("login")
                ?: return@parsePayload malformed("GitHub user has no login")
            ForgeOutcome.Success(
                ForgeIdentity(
                    id = obj.long("id"),
                    login = login,
                    name = obj.string("name"),
                    avatarUrl = obj.string("avatar_url")?.takeIf { it.startsWith("https://") },
                    scopes = payload.header("X-OAuth-Scopes").orEmpty()
                        .split(',')
                        .map { it.trim() }
                        .filter { it.isNotEmpty() }
                        .distinct(),
                ),
            )
        }

    private suspend fun fetchRepository(
        session: GitHubSession,
        ref: ForgeRepositoryRef,
        refresh: Boolean,
    ): ForgeOutcome<ForgeRepository> {
        validateRepositoryRef(ref)?.let { return ForgeOutcome.Failure(it) }
        return api.get(
            connection = session.connection,
            token = session.token,
            path = repoPath(ref),
            refresh = refresh,
        ).parsePayload { payload ->
            val obj = when (val parsed = ForgeJson.parseObject(payload.body)) {
                is ForgeOutcome.Success -> parsed.value
                is ForgeOutcome.Failure -> return@parsePayload ForgeOutcome.Failure(parsed.error)
            }
            parseRepository(session.connection, ref, obj)
        }
    }

    private suspend fun findPullRequests(
        session: GitHubSession,
        target: ForgeRepositoryRef,
        headOwner: String,
        headBranch: String,
        base: String,
        refresh: Boolean,
    ): ForgeOutcome<List<ForgePullRequest>> =
        api.get(
            connection = session.connection,
            token = session.token,
            path = pullLookupPath(target, headOwner, headBranch, base),
            refresh = refresh,
        ).parsePayload { payload ->
            val root = when (val parsed = ForgeJson.parse(payload.body)) {
                is ForgeOutcome.Success -> parsed.value
                is ForgeOutcome.Failure -> return@parsePayload ForgeOutcome.Failure(parsed.error)
            }
            val array = root as? JsonArray
                ?: return@parsePayload malformed("GitHub pull request list is not an array")
            val result = mutableListOf<ForgePullRequest>()
            array.forEach { element ->
                val obj = element as? JsonObject
                    ?: return@parsePayload malformed("GitHub pull request entry is not an object")
                when (val pr = parsePullRequest(session.connection, target, obj)) {
                    is ForgeOutcome.Success -> {
                        if (matches(pr.value, headOwner, headBranch, base)) result += pr.value
                    }

                    is ForgeOutcome.Failure ->
                        return@parsePayload ForgeOutcome.Failure(pr.error)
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
        val owner = obj.obj("owner")?.string("login")
        val name = obj.string("name")
        val ref = ForgeRepositoryRef.takeIfValid(owner.orEmpty(), name.orEmpty())
            ?: return malformed("GitHub repository has no valid owner/name")
        if (!ref.owner.equals(expected.owner, ignoreCase = true) ||
            !ref.name.equals(expected.name, ignoreCase = true)
        ) {
            return malformed("GitHub returned a different repository")
        }
        val htmlUrl = obj.string("html_url")
            ?: return malformed("GitHub repository has no html_url")
        if (!isVerifiedRepositoryUrl(connection, htmlUrl, ref)) {
            return malformed("GitHub repository URL is not verified")
        }
        val defaultBranch = obj.string("default_branch")
            ?: return malformed("GitHub repository has no default branch")
        val private = obj.boolean("private")
            ?: return malformed("GitHub repository has no private flag")
        val fork = obj.boolean("fork")
            ?: return malformed("GitHub repository has no fork flag")
        return ForgeOutcome.Success(
            ForgeRepository(
                id = obj.long("id"),
                ref = ref,
                htmlUrl = htmlUrl,
                defaultBranch = defaultBranch,
                private = private,
                fork = fork,
                parent = parseRepositoryLink(connection, obj["parent"]),
                source = parseRepositoryLink(connection, obj["source"]),
                permissions = parsePermissions(obj["permissions"]),
            ),
        )
    }

    private fun parseRepositoryLink(
        connection: ForgeConnection,
        element: JsonElement?,
    ): ForgeRepositoryLink? {
        val obj = element as? JsonObject ?: return null
        val owner = obj.obj("owner")?.string("login")
        val name = obj.string("name")
        val ref = ForgeRepositoryRef.takeIfValid(owner.orEmpty(), name.orEmpty()) ?: return null
        val htmlUrl = obj.string("html_url")
            ?.takeIf { isVerifiedRepositoryUrl(connection, it, ref) }
        return ForgeRepositoryLink(
            ref = ref,
            htmlUrl = htmlUrl,
            defaultBranch = obj.string("default_branch").orEmpty(),
            permissions = parsePermissions(obj["permissions"]),
        )
    }

    private fun parsePullRequest(
        connection: ForgeConnection,
        target: ForgeRepositoryRef,
        obj: JsonObject,
    ): ForgeOutcome<ForgePullRequest> {
        val number = obj.int("number")?.takeIf { it > 0 }
            ?: return malformed("GitHub pull request has no number")
        val title = obj.string("title")
            ?: return malformed("GitHub pull request has no title")
        val url = obj.string("html_url")
            ?: return malformed("GitHub pull request has no html_url")
        if (!isVerifiedPullRequestUrl(connection, url, target, number)) {
            return malformed("GitHub pull request URL is not verified")
        }
        val stateText = obj.string("state")
            ?: return malformed("GitHub pull request has no state")
        val draft = obj.boolean("draft") ?: false
        val merged = obj.string("merged_at") != null
        val state = parseState(stateText, draft, merged)
            ?: return malformed("GitHub pull request has an unknown state")
        val head = obj.obj("head")
            ?: return malformed("GitHub pull request has no head")
        val headBranch = head.string("ref")
            ?: return malformed("GitHub pull request has no head branch")
        val baseBranch = obj.obj("base")?.string("ref")
            ?: return malformed("GitHub pull request has no base branch")
        val labelOwner = head.string("label")
            ?.takeIf { it.contains(':') }
            ?.substringBefore(':')
            ?.takeIf { it.isNotBlank() }
        val headOwner = head.obj("user")?.string("login")
            ?: head.obj("repo")?.obj("owner")?.string("login")
            ?: labelOwner
        return ForgeOutcome.Success(
            ForgePullRequest(
                number = number,
                title = title,
                url = url,
                state = state,
                headOwner = headOwner,
                headBranch = headBranch,
                baseBranch = baseBranch,
                draft = draft,
                body = obj.string("body").orEmpty(),
            ),
        )
    }

    private fun matches(
        pr: ForgePullRequest,
        headOwner: String,
        headBranch: String,
        base: String,
    ): Boolean =
        pr.headBranch == headBranch &&
            pr.baseBranch == base &&
            (pr.headOwner == null || pr.headOwner.equals(headOwner, ignoreCase = true))

    private fun parsePermissions(element: JsonElement?): ForgePermissions {
        val obj = element as? JsonObject ?: return ForgePermissions()
        return ForgePermissions(
            admin = obj.boolean("admin"),
            maintain = obj.boolean("maintain"),
            push = obj.boolean("push"),
            triage = obj.boolean("triage"),
            pull = obj.boolean("pull"),
        )
    }

    private fun validateCreate(request: ForgePullRequestRequest): ForgeError? {
        validateRepositoryRef(request.target)?.let { return it }
        val title = request.title.trim()
        if (title.isEmpty()) {
            return ForgeError(ForgeErrorKind.InvalidRequest, "Pull request title is required")
        }
        if (title.length > MAX_TITLE_CHARS) {
            return ForgeError(ForgeErrorKind.InvalidRequest, "Pull request title is too long")
        }
        if (request.body.length > MAX_BODY_CHARS) {
            return ForgeError(ForgeErrorKind.InvalidRequest, "Pull request body is too long")
        }
        validateLookup(
            target = request.target,
            headOwner = request.headOwner,
            headBranch = request.headBranch,
            base = request.base,
        )?.let { return it }
        return null
    }

    private fun validateLookup(
        target: ForgeRepositoryRef,
        headOwner: String,
        headBranch: String,
        base: String,
    ): ForgeError? {
        validateRepositoryRef(target)?.let { return it }
        if (!ForgeRepositoryRef.validSegment(headOwner.trim())) {
            return ForgeError(ForgeErrorKind.InvalidRequest, "Invalid head owner")
        }
        if (!validForgeBranchName(headBranch)) {
            return ForgeError(ForgeErrorKind.InvalidRequest, "Invalid head branch")
        }
        if (!validForgeBranchName(base)) {
            return ForgeError(ForgeErrorKind.InvalidRequest, "Invalid base branch")
        }
        return null
    }

    private fun validateRepositoryRef(ref: ForgeRepositoryRef): ForgeError? =
        if (!ForgeRepositoryRef.validSegment(ref.owner) ||
            !ForgeRepositoryRef.validSegment(ref.name)
        ) {
            ForgeError(ForgeErrorKind.InvalidRequest, "Invalid repository name")
        } else {
            null
        }

    private fun parseHead(value: String): HeadRef? {
        val clean = value.trim()
        if (clean.isEmpty()) return null
        val colon = clean.indexOf(':')
        if (colon < 0) {
            return if (validForgeBranchName(clean)) HeadRef(owner = null, branch = clean) else null
        }
        if (colon == 0 || colon == clean.lastIndex) return null
        if (clean.indexOf(':', colon + 1) >= 0) return null
        val owner = clean.substring(0, colon)
        val branch = clean.substring(colon + 1)
        if (!ForgeRepositoryRef.validSegment(owner) || !validForgeBranchName(branch)) return null
        return HeadRef(owner, branch)
    }

    private fun createHead(
        target: ForgeRepositoryRef,
        headOwner: String,
        headBranch: String,
    ): String =
        if (headOwner.equals(target.owner, ignoreCase = true)) {
            headBranch
        } else {
            "$headOwner:$headBranch"
        }

    private fun pullLookupPath(
        target: ForgeRepositoryRef,
        headOwner: String,
        headBranch: String,
        base: String,
    ): String {
        val query = listOf(
            "state=all",
            "head=${encodeQuery("$headOwner:$headBranch")}",
            "base=${encodeQuery(base)}",
            "per_page=100",
        ).joinToString("&")
        return "${repoPath(target)}/pulls?$query"
    }

    private fun repoPath(ref: ForgeRepositoryRef): String =
        "/repos/${ref.owner}/${ref.name}"

    private fun parseState(
        stateText: String,
        draft: Boolean,
        merged: Boolean,
    ): ForgePullRequestState? = when {
        merged -> ForgePullRequestState.Merged
        stateText.equals("closed", ignoreCase = true) -> ForgePullRequestState.Closed
        stateText.equals("open", ignoreCase = true) ->
            if (draft) ForgePullRequestState.Draft else ForgePullRequestState.Open

        else -> null
    }

    private fun mergeability(
        state: ForgePullRequestState,
        obj: JsonObject,
    ): ForgeMergeability {
        if (state != ForgePullRequestState.Open && state != ForgePullRequestState.Draft) {
            return ForgeMergeability.Unknown
        }
        val mergeable = obj.boolean("mergeable")
        return when (obj.string("mergeable_state")?.lowercase()) {
            "dirty" -> ForgeMergeability.Conflicting
            "blocked", "behind", "unstable", "draft" -> ForgeMergeability.Blocked
            "clean", "has_hooks" -> ForgeMergeability.Mergeable
            else -> when (mergeable) {
                true -> ForgeMergeability.Mergeable
                false -> ForgeMergeability.Conflicting
                null -> ForgeMergeability.Unknown
            }
        }
    }

    private suspend fun fetchCheckRuns(
        session: GitHubSession,
        target: ForgeRepositoryRef,
        sha: String,
    ): ChecksCounts? {
        val path = "${repoPath(target)}/commits/${encodePathSegment(sha)}/check-runs?per_page=100"
        val payload = when (
            val result = api.get(session.connection, session.token, path, refresh = true)
        ) {
            is ForgeOutcome.Success -> result.value
            is ForgeOutcome.Failure -> return null
        }
        val obj = ForgeJson.parseObject(payload.body).valueOrNull() ?: return null
        val runs = obj["check_runs"] as? JsonArray ?: return null
        val total = obj.int("total_count") ?: runs.size
        if (total > runs.size) return null
        var passed = 0
        var pending = 0
        var failed = 0
        runs.forEach { element ->
            val run = element as? JsonObject ?: return@forEach
            val runStatus = run.string("status")?.lowercase().orEmpty()
            val conclusion = run.string("conclusion")?.lowercase()
            when {
                runStatus != "completed" -> pending += 1
                conclusion in PASSING_CHECKS -> passed += 1
                conclusion != null -> failed += 1
                else -> pending += 1
            }
        }
        val state = when {
            failed > 0 -> ForgeChecksState.Failing
            pending > 0 -> ForgeChecksState.Pending
            passed > 0 -> ForgeChecksState.Passing
            else -> ForgeChecksState.Unknown
        }
        return ChecksCounts(state, passed, pending, failed)
    }

    private fun isVerifiedRepositoryUrl(
        connection: ForgeConnection,
        raw: String,
        ref: ForgeRepositoryRef,
    ): Boolean {
        val uri = webUri(connection, raw) ?: return false
        if (uri.rawQuery != null || uri.rawFragment != null) return false
        val expected = "/${ref.owner}/${ref.name}"
        return uri.path.orEmpty().trimEnd('/').equals(expected, ignoreCase = true)
    }

    private fun isVerifiedPullRequestUrl(
        connection: ForgeConnection,
        raw: String,
        target: ForgeRepositoryRef,
        number: Int,
    ): Boolean {
        val uri = webUri(connection, raw) ?: return false
        if (uri.rawQuery != null || uri.rawFragment != null) return false
        val expected = "/${target.owner}/${target.name}/pull/$number"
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

    private fun isGitHub(connection: ForgeConnection): Boolean =
        connection.providerId.equals(ForgeProviders.GitHub.id, ignoreCase = true) &&
            connection.host.equals("github.com", ignoreCase = true)

    private suspend fun <T> withSession(
        status: ForgeBindingStatus,
        capability: ForgeCapability,
        block: suspend (GitHubSession) -> ForgeOutcome<T>,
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
        if (!isGitHub(connection) ||
            !status.provider?.id.equals(ForgeProviders.GitHub.id, ignoreCase = true)
        ) {
            return AuthResult.Denied(
                ForgeError(ForgeErrorKind.InvalidRequest, "Not a GitHub connection"),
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
        return AuthResult.Granted(GitHubSession(connection, token))
    }

    private fun encodeQuery(value: String): String =
        URLEncoder.encode(value, Charsets.UTF_8)

    private fun encodeRef(value: String): String =
        URLEncoder.encode(value, Charsets.UTF_8)
            .replace("+", "%20")
            .replace("%2F", "/")

    /** A path segment, so a branch slash must stay encoded. */
    private fun encodePathSegment(value: String): String =
        URLEncoder.encode(value, Charsets.UTF_8).replace("+", "%20")

    private fun <T> malformed(detail: String): ForgeOutcome<T> =
        ForgeOutcome.Failure(
            ForgeError(
                kind = ForgeErrorKind.Malformed,
                message = "GitHub response is invalid",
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

    private data class GitHubSession(
        val connection: ForgeConnection,
        val token: String,
    )

    private sealed interface AuthResult {
        data class Granted(val session: GitHubSession) : AuthResult
        data class Denied(val error: ForgeError) : AuthResult
    }

    private data class HeadRef(
        val owner: String?,
        val branch: String,
    )

    private data class ChecksCounts(
        val state: ForgeChecksState,
        val passed: Int,
        val pending: Int,
        val failed: Int,
    )

    private companion object {
        const val MAX_TITLE_CHARS = 256
        const val MAX_BODY_CHARS = 65_536
        val PASSING_CHECKS = setOf("success", "neutral", "skipped")
    }
}
