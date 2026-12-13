package org.baconana.mybeautifulgit_chan.forge

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.baconana.mybeautifulgit_chan.domain.forge.AdapterMode
import org.baconana.mybeautifulgit_chan.domain.forge.ContributionConfidence
import org.baconana.mybeautifulgit_chan.domain.forge.ContributionKind
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeCapability
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeChecksState
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeConnection
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeConnectionState
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeErrorKind
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeMergeability
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeOutcome
import org.baconana.mybeautifulgit_chan.domain.forge.ForgePermissions
import org.baconana.mybeautifulgit_chan.domain.forge.ForgePullRequestRequest
import org.baconana.mybeautifulgit_chan.domain.forge.ForgePullRequestState
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeRepository
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeRepositoryLink
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeRepositoryRef
import org.baconana.mybeautifulgit_chan.domain.forge.RepoAdapterBinding
import org.baconana.mybeautifulgit_chan.domain.forge.contributionState
import org.baconana.mybeautifulgit_chan.domain.forge.errorOrNull
import org.baconana.mybeautifulgit_chan.domain.forge.resolveAdapterBinding
import org.baconana.mybeautifulgit_chan.domain.forge.valueOrNull

class GitHubAdapterTest {

    @Test
    fun `identity uses the account token and parses the verified login`() = runBlocking {
        val transport = FakeTransport { response(200, IDENTITY) }
        val adapter = adapter(transport)

        val result = adapter.identity(status(ForgeCapability.Identity))
        val identity = assertNotNull(result.valueOrNull())

        assertEquals(42L, identity.id)
        assertEquals("octocat", identity.login)
        assertEquals("The Octocat", identity.name)
        assertEquals(1, transport.requests.size)
        val request = transport.requests.single()
        assertEquals("https://api.github.com/user", request.url)
        assertEquals("Bearer $TOKEN", request.headers["Authorization"])
        assertFalse(request.url.contains(TOKEN))
    }

    @Test
    fun `verify always refreshes the token identity`() = runBlocking {
        var calls = 0
        val transport = FakeTransport {
            calls += 1
            response(
                200,
                """{"id":$calls,"login":"octocat$calls"}""",
            )
        }
        val adapter = adapter(transport)
        val connection = connection()

        assertEquals("octocat1", adapter.verify(connection, TOKEN).valueOrNull()?.login)
        assertEquals("octocat2", adapter.verify(connection, TOKEN).valueOrNull()?.login)
        assertEquals(2, transport.requests.size)
    }

    @Test
    fun `repository metadata exposes permissions and the canonical repository`() = runBlocking {
        val transport = FakeTransport { response(200, REPOSITORY) }
        val adapter = adapter(transport)
        val target = ForgeRepositoryRef("octocat", "repo")

        val repository = assertNotNull(
            adapter.repository(status(ForgeCapability.RepositoryMetadata), target)
                .valueOrNull(),
        )

        assertEquals("octocat/repo", repository.ref.fullName)
        assertEquals("main", repository.defaultBranch)
        assertFalse(repository.private)
        assertFalse(repository.fork)
        assertEquals(true, repository.permissions.push)
        assertEquals(false, repository.permissions.admin)
        assertEquals(repository.ref, repository.canonical?.ref)
        assertEquals("main", repository.canonical?.defaultBranch)
        assertNull(repository.upstream)

        val own = contributionState("octocat", repository)
        assertEquals(ContributionKind.Own, own.kind)
        assertEquals(ContributionConfidence.Confirmed, own.confidence)

        val collaborator = contributionState("other-user", repository)
        assertEquals(ContributionKind.Collaborator, collaborator.kind)
    }

    @Test
    fun `fork metadata keeps parent and source separate`() = runBlocking {
        val transport = FakeTransport { response(200, FORK_REPOSITORY) }
        val adapter = adapter(transport)
        val target = ForgeRepositoryRef("octocat", "repo")

        val repository = assertNotNull(
            adapter.repository(status(ForgeCapability.RepositoryMetadata), target)
                .valueOrNull(),
        )

        assertTrue(repository.fork)
        assertEquals(ForgeRepositoryRef("upstream", "repo"), repository.parent?.ref)
        assertEquals(ForgeRepositoryRef("upstream", "repo"), repository.source?.ref)
        assertEquals(repository.source?.ref, repository.canonical?.ref)
        assertEquals(repository.parent?.ref, repository.upstream?.ref)

        val state = contributionState("octocat", repository)
        assertEquals(ContributionKind.Fork, state.kind)
        assertTrue(state.evidence.any { it.contains("canonical") })
    }

    @Test
    fun `contribution matrix never guesses permissions`() {
        val upstream = ForgeRepositoryRef("upstream", "repo")
        val ownRepo = repository("octocat", "repo", push = true)
        val collaborator = repository(
            owner = "upstream",
            name = "repo",
            push = true,
        )
        val readOnly = repository("upstream", "repo", push = false)
        val unknown = repository("upstream", "repo", push = null)
        val fork = repository(
            owner = "octocat",
            name = "repo",
            push = true,
            fork = true,
            source = ForgeRepositoryLink(
                ref = upstream,
                htmlUrl = "https://github.com/upstream/repo",
                permissions = ForgePermissions(push = false),
            ),
        )
        val incompleteFork = repository(
            owner = "octocat",
            name = "repo",
            push = true,
            fork = true,
        )

        assertEquals(ContributionKind.Own, contributionState("octocat", ownRepo).kind)
        assertEquals(
            ContributionKind.Collaborator,
            contributionState("octocat", collaborator).kind,
        )
        assertEquals(ContributionKind.ReadOnly, contributionState("octocat", readOnly).kind)
        assertEquals(
            ContributionKind.Unknown,
            contributionState("octocat", unknown).kind,
        )
        assertEquals(ContributionKind.Fork, contributionState("octocat", fork).kind)
        assertEquals(
            ContributionKind.Unknown,
            contributionState("octocat", incompleteFork).kind,
        )
        assertEquals(
            ContributionKind.Unknown,
            contributionState("", ownRepo).kind,
        )
    }

    @Test
    fun `pull request lookup encodes the head and base filters`() = runBlocking {
        val transport = FakeTransport { response(200, "[$PULL_REQUEST]") }
        val adapter = adapter(transport)

        val result = adapter.findPullRequest(
            status = status(ForgeCapability.PullRequestLookup),
            target = ForgeRepositoryRef("upstream", "repo"),
            headOwner = "octocat",
            headBranch = "feature/x",
            base = "main",
        )
        val pr = assertNotNull(result.valueOrNull())

        assertEquals(7, pr.number)
        assertEquals(ForgePullRequestState.Open, pr.state)
        assertEquals("octocat", pr.headOwner)
        assertEquals("feature/x", pr.headBranch)
        assertEquals("main", pr.baseBranch)
        assertTrue(pr.isOpen)
        assertEquals(
            "https://api.github.com/repos/upstream/repo/pulls" +
                "?state=all&head=octocat%3Afeature%2Fx&base=main&per_page=100",
            transport.requests.single().url,
        )
    }

    @Test
    fun `pull request lookup prefers an open draft and reports merged state`() = runBlocking {
        val merged = """{
            "number": 5, "title": "Old", "html_url": "https://github.com/upstream/repo/pull/5",
            "state": "closed", "draft": false, "merged_at": "2024-01-01T00:00:00Z",
            "head": {"ref": "feature/x", "label": "octocat:feature/x",
                     "user": {"login": "octocat"}},
            "base": {"ref": "main"}
        }"""
        val draft = PULL_REQUEST.replace("\"draft\": false", "\"draft\": true")
        val transport = FakeTransport { response(200, "[$merged,$draft]") }
        val adapter = adapter(transport)

        val pr = assertNotNull(
            adapter.findPullRequest(
                status = status(ForgeCapability.PullRequestLookup),
                target = ForgeRepositoryRef("upstream", "repo"),
                headOwner = "octocat",
                headBranch = "feature/x",
                base = "main",
            ).valueOrNull(),
        )

        assertEquals(ForgePullRequestState.Draft, pr.state)
        assertEquals(7, pr.number)
    }

    @Test
    fun `pull request lookup returns null when no exact head and base match exists`() = runBlocking {
        val otherBase = PULL_REQUEST.replace("\"base\": {\"ref\": \"main\"}", "\"base\": {\"ref\": \"dev\"}")
        val transport = FakeTransport { response(200, "[$otherBase]") }
        val adapter = adapter(transport)

        val result = adapter.findPullRequest(
            status = status(ForgeCapability.PullRequestLookup),
            target = ForgeRepositoryRef("upstream", "repo"),
            headOwner = "octocat",
            headBranch = "feature/x",
            base = "main",
        )
        val success = result as ForgeOutcome.Success
        assertNull(success.value)
    }

    @Test
    fun `compare url is built only from a verified repository page`() = runBlocking {
        val adapter = adapter(FakeTransport { response(200, REPOSITORY) })
        val repository = repository("octocat", "repo", push = true)
        val connection = connection()

        val sameRepo = adapter.compareUrl(
            connection,
            repository,
            base = "main",
            head = "feature/thing",
        )
        assertEquals(
            "https://github.com/octocat/repo/compare/main...feature/thing",
            sameRepo.url,
        )
        assertTrue(sameRepo.verified)

        val fork = adapter.compareUrl(
            connection,
            repository,
            base = "main",
            head = "octocat:feature/thing",
        )
        assertEquals(
            "https://github.com/octocat/repo/compare/main...octocat:feature/thing",
            fork.url,
        )
        assertTrue(fork.verified)

        val forkRepository = repository(
            owner = "octocat",
            name = "repo",
            push = true,
            fork = true,
            source = ForgeRepositoryLink(
                ref = ForgeRepositoryRef("upstream", "repo"),
                htmlUrl = "https://github.com/upstream/repo",
            ),
        )
        val forkPage = adapter.compareUrl(
            connection,
            forkRepository,
            base = "main",
            head = "octocat:feature/thing",
        )
        assertEquals(
            "https://github.com/upstream/repo/compare/main...octocat:feature/thing",
            forkPage.url,
        )
        assertTrue(forkPage.verified)

        val forged = adapter.compareUrl(
            connection,
            repository.copy(htmlUrl = "https://evil.example/octocat/repo"),
            base = "main",
            head = "feature",
        )
        assertNull(forged.url)
        assertFalse(forged.verified)

        val badBranch = adapter.compareUrl(connection, repository, "main", "bad\nbranch")
        assertNull(badBranch.url)
        assertFalse(badBranch.verified)
    }

    @Test
    fun `a foreign or mismatched repository url is rejected`() = runBlocking {
        val transport = FakeTransport {
            response(
                200,
                REPOSITORY.replace(
                    "\"html_url\": \"https://github.com/octocat/repo\"",
                    "\"html_url\": \"https://evil.example/octocat/repo\"",
                ),
            )
        }
        val adapter = adapter(transport)

        val result = adapter.repository(
            status(ForgeCapability.RepositoryMetadata),
            ForgeRepositoryRef("octocat", "repo"),
        )

        assertEquals(ForgeErrorKind.Malformed, result.errorOrNull()?.kind)
        assertNull(result.valueOrNull())
    }

    @Test
    fun `creating a pull request previews, rechecks and invalidates the lookup cache`() = runBlocking {
        var gets = 0
        val transport = FakeTransport { request ->
            when (request.method) {
                "GET" -> {
                    gets += 1
                    if (gets == 1) response(200, "[]") else response(200, "[$PULL_REQUEST]")
                }
                else -> response(201, PULL_REQUEST)
            }
        }
        val adapter = adapter(transport)
        val request = ForgePullRequestRequest(
            target = ForgeRepositoryRef("upstream", "repo"),
            title = " Add feature ",
            body = "Details",
            base = "main",
            headOwner = "octocat",
            headBranch = "feature/x",
            draft = true,
        )

        val preview = adapter.createPreview(request)
        assertEquals("POST", preview.method)
        assertEquals("/repos/upstream/repo/pulls", preview.path)
        assertEquals("Add feature", preview.title)
        assertEquals("octocat:feature/x", preview.head)
        assertTrue(preview.draft)

        val created = assertNotNull(
            adapter.createPullRequest(status(ForgeCapability.PullRequestCreate), request)
                .valueOrNull(),
        )
        assertEquals(7, created.number)

        val get = transport.requests[0]
        val post = transport.requests[1]
        assertTrue(get.url.contains("/pulls?state=all"))
        assertEquals("https://api.github.com/repos/upstream/repo/pulls", post.url)
        assertEquals("POST", post.method)
        val payload = Json.parseToJsonElement(post.body.orEmpty()).jsonObject
        assertEquals("Add feature", payload["title"]?.jsonPrimitive?.content)
        assertEquals("Details", payload["body"]?.jsonPrimitive?.content)
        assertEquals("octocat:feature/x", payload["head"]?.jsonPrimitive?.content)
        assertEquals("main", payload["base"]?.jsonPrimitive?.content)
        assertTrue(payload["draft"]?.jsonPrimitive?.boolean == true)
        assertFalse(post.body.orEmpty().contains(TOKEN))

        val cached = assertNotNull(
            adapter.findPullRequest(
                status = status(ForgeCapability.PullRequestLookup),
                target = ForgeRepositoryRef("upstream", "repo"),
                headOwner = "octocat",
                headBranch = "feature/x",
                base = "main",
            ).valueOrNull(),
        )
        assertEquals(7, cached.number)
        assertEquals(3, transport.requests.size)
    }

    @Test
    fun `an open existing pull request blocks creation`() = runBlocking {
        val transport = FakeTransport { response(200, "[$PULL_REQUEST]") }
        val adapter = adapter(transport)
        val request = ForgePullRequestRequest(
            target = ForgeRepositoryRef("upstream", "repo"),
            title = "Add feature",
            base = "main",
            headOwner = "octocat",
            headBranch = "feature/x",
        )

        val result = adapter.createPullRequest(
            status(ForgeCapability.PullRequestCreate),
            request,
        )

        assertEquals(ForgeErrorKind.Conflict, result.errorOrNull()?.kind)
        assertEquals("https://github.com/upstream/repo/pull/7", result.errorOrNull()?.detail)
        assertEquals(1, transport.requests.size)
        assertEquals("GET", transport.requests.single().method)
    }

    @Test
    fun `create is refused until the dangerous capability is confirmed`() = runBlocking {
        val transport = FakeTransport { response(200, "[]") }
        val adapter = adapter(transport)
        val request = ForgePullRequestRequest(
            target = ForgeRepositoryRef("upstream", "repo"),
            title = "Add feature",
            base = "main",
            headOwner = "octocat",
            headBranch = "feature/x",
        )

        val denied = adapter.createPullRequest(
            status(mode = AdapterMode.Full),
            request,
        )
        assertEquals(ForgeErrorKind.Forbidden, denied.errorOrNull()?.kind)
        assertTrue(transport.requests.isEmpty())
    }

    @Test
    fun `an inactive binding and a missing token fail before any request`() = runBlocking {
        val transport = FakeTransport { response(200, REPOSITORY) }
        val adapter = adapter(transport)
        val target = ForgeRepositoryRef("octocat", "repo")

        val inactive = adapter.repository(
            status(ForgeCapability.RepositoryMetadata, active = false),
            target,
        )
        assertEquals(ForgeErrorKind.Forbidden, inactive.errorOrNull()?.kind)

        val noToken = GitHubAdapter(
            api = api(transport),
            tokenFor = { null },
        ).repository(status(ForgeCapability.RepositoryMetadata), target)
        assertEquals(ForgeErrorKind.Unauthorized, noToken.errorOrNull()?.kind)
        assertTrue(transport.requests.isEmpty())
    }

    @Test
    fun `same-repository pull requests use a branch-only head`() = runBlocking {
        val transport = FakeTransport { request ->
            if (request.method == "GET") {
                response(200, "[]")
            } else {
                response(
                    201,
                    PULL_REQUEST.replace(
                        "\"https://github.com/upstream/repo/pull/7\"",
                        "\"https://github.com/octocat/repo/pull/7\"",
                    ),
                )
            }
        }
        val adapter = adapter(transport)
        val request = ForgePullRequestRequest(
            target = ForgeRepositoryRef("octocat", "repo"),
            title = "Add feature",
            base = "main",
            headOwner = "octocat",
            headBranch = "feature/x",
        )

        assertNotNull(
            adapter.createPullRequest(status(ForgeCapability.PullRequestCreate), request)
                .valueOrNull(),
        )
        val payload = Json.parseToJsonElement(transport.requests[1].body.orEmpty()).jsonObject
        assertEquals("feature/x", payload["head"]?.jsonPrimitive?.content)
    }

    @Test
    fun `invalid input is rejected before a request`() = runBlocking {
        val transport = FakeTransport { response(200, "[]") }
        val adapter = adapter(transport)
        val request = ForgePullRequestRequest(
            target = ForgeRepositoryRef("upstream", "repo"),
            title = " ",
            base = "main",
            headOwner = "octocat",
            headBranch = "feature/x",
        )

        val result = adapter.createPullRequest(
            status(ForgeCapability.PullRequestCreate),
            request,
        )

        assertEquals(ForgeErrorKind.InvalidRequest, result.errorOrNull()?.kind)
        assertTrue(transport.requests.isEmpty())
    }

    @Test
    fun `edit updates title and body with an exact patch`() = runBlocking {
        val transport = FakeTransport { request ->
            when {
                request.method == "PATCH" && request.url.endsWith("/pulls/7") ->
                    response(200, UPDATED_PULL_REQUEST)

                else -> response(404, "{}")
            }
        }
        val target = ForgeRepositoryRef("octocat", "repo")

        val preview = adapter(transport).updatePreview(
            target = target,
            number = 7,
            title = " New title ",
            body = "New body",
        )
        assertEquals("PATCH", preview.method)
        assertEquals("/repos/octocat/repo/pulls/7", preview.path)
        assertEquals("New title", preview.title)

        val updated = assertNotNull(
            adapter(transport).updatePullRequest(
                status = status(ForgeCapability.PullRequestCreate),
                target = target,
                number = 7,
                title = "New title",
                body = "New body",
            ).valueOrNull(),
        )

        assertEquals("New title", updated.title)
        assertEquals("New body", updated.body)
        val payload = Json.parseToJsonElement(
            transport.requests.single().body.orEmpty(),
        ).jsonObject
        assertEquals("New title", payload["title"]?.jsonPrimitive?.content)
        assertEquals("New body", payload["body"]?.jsonPrimitive?.content)
    }

    @Test
    fun `pull request status parses mergeability and check runs`() = runBlocking {
        val transport = FakeTransport { request ->
            when {
                request.url.endsWith("/pulls/7") -> response(200, PULL_REQUEST_STATUS)
                request.url.contains("/commits/abc123/check-runs") -> response(200, CHECK_RUNS)
                else -> response(404, "{}")
            }
        }

        val prStatus = assertNotNull(
            adapter(transport).pullRequestStatus(
                status = status(ForgeCapability.PullRequestLookup, ForgeCapability.Checks),
                target = ForgeRepositoryRef("octocat", "repo"),
                number = 7,
            ).valueOrNull(),
        )

        assertEquals(ForgePullRequestState.Open, prStatus.state)
        assertEquals(ForgeMergeability.Conflicting, prStatus.mergeability)
        assertEquals(ForgeChecksState.Failing, prStatus.checks)
        assertEquals(1, prStatus.checksPassed)
        assertEquals(1, prStatus.checksPending)
        assertEquals(1, prStatus.checksFailed)
    }

    @Test
    fun `pull request status skips check runs without the checks capability`() = runBlocking {
        val transport = FakeTransport { response(200, PULL_REQUEST_STATUS) }

        val prStatus = assertNotNull(
            adapter(transport).pullRequestStatus(
                status = status(ForgeCapability.PullRequestLookup),
                target = ForgeRepositoryRef("octocat", "repo"),
                number = 7,
            ).valueOrNull(),
        )

        assertEquals(ForgeChecksState.Unknown, prStatus.checks)
        assertEquals(1, transport.requests.size)
    }

    private fun adapter(transport: ForgeTransport): GitHubAdapter =
        GitHubAdapter(api = api(transport), tokenFor = { TOKEN })

    private fun api(transport: ForgeTransport): ForgeApiClient =
        ForgeApiClient(
            transport = transport,
            cache = ForgeCache(ttlMs = 60_000, now = { NOW }),
            rateLimiter = ForgeRateLimiter(now = { NOW }),
            now = { NOW },
        )

    private fun connection() = ForgeConnection(
        id = "c1",
        providerId = "github",
        host = "github.com",
        account = "octocat",
        credentialKey = "github/github.com/c1",
        enabled = true,
        state = ForgeConnectionState.Verified,
    )

    private fun status(
        vararg capabilities: ForgeCapability,
        connection: ForgeConnection = connection(),
        active: Boolean = true,
        mode: AdapterMode = AdapterMode.Selected,
    ) = resolveAdapterBinding(
        RepoAdapterBinding(
            id = "binding",
            connectionId = connection.id,
            remote = "origin",
            active = active,
            mode = mode,
            capabilities = capabilities.toSet(),
        ),
        connection,
    )

    private fun repository(
        owner: String,
        name: String,
        push: Boolean?,
        fork: Boolean = false,
        source: ForgeRepositoryLink? = null,
    ) = ForgeRepository(
        id = 1,
        ref = ForgeRepositoryRef(owner, name),
        htmlUrl = "https://github.com/$owner/$name",
        defaultBranch = "main",
        private = false,
        fork = fork,
        source = source,
        permissions = ForgePermissions(push = push),
    )

    private fun response(status: Int, body: String) =
        ForgeHttpResponse(status = status, body = body)

    private class FakeTransport(
        private val responder: (ForgeHttpRequest) -> ForgeHttpResponse,
    ) : ForgeTransport {
        val requests = mutableListOf<ForgeHttpRequest>()

        override suspend fun send(request: ForgeHttpRequest): ForgeHttpResponse {
            requests += request
            return responder(request)
        }
    }

    private companion object {
        const val NOW = 1_000_000L
        const val TOKEN = "ghp_123456789012345678901234567890123456"

        val IDENTITY = """{
            "id": 42,
            "login": "octocat",
            "name": "The Octocat",
            "avatar_url": "https://avatars.githubusercontent.com/u/42?v=4"
        }"""

        val REPOSITORY = """{
            "id": 10,
            "name": "repo",
            "owner": {"login": "octocat"},
            "html_url": "https://github.com/octocat/repo",
            "default_branch": "main",
            "private": false,
            "fork": false,
            "permissions": {
                "admin": false, "maintain": false, "push": true,
                "triage": true, "pull": true
            }
        }"""

        val FORK_REPOSITORY = """{
            "id": 11,
            "name": "repo",
            "owner": {"login": "octocat"},
            "html_url": "https://github.com/octocat/repo",
            "default_branch": "main",
            "private": false,
            "fork": true,
            "permissions": {"push": true},
            "parent": {
                "name": "repo",
                "owner": {"login": "upstream"},
                "html_url": "https://github.com/upstream/repo",
                "default_branch": "main",
                "permissions": {"push": false}
            },
            "source": {
                "name": "repo",
                "owner": {"login": "upstream"},
                "html_url": "https://github.com/upstream/repo",
                "default_branch": "main",
                "permissions": {"push": false}
            }
        }"""

        val PULL_REQUEST = """{
            "number": 7,
            "title": "Add feature",
            "html_url": "https://github.com/upstream/repo/pull/7",
            "state": "open",
            "draft": false,
            "merged_at": null,
            "head": {
                "ref": "feature/x",
                "label": "octocat:feature/x",
                "user": {"login": "octocat"}
            },
            "base": {"ref": "main"}
        }"""

        val UPDATED_PULL_REQUEST = """{
            "number": 7,
            "title": "New title",
            "body": "New body",
            "html_url": "https://github.com/octocat/repo/pull/7",
            "state": "open",
            "draft": false,
            "merged_at": null,
            "head": {
                "ref": "feature/x",
                "label": "octocat:feature/x",
                "user": {"login": "octocat"}
            },
            "base": {"ref": "main"}
        }"""

        val PULL_REQUEST_STATUS = """{
            "number": 7,
            "state": "open",
            "draft": false,
            "merged_at": null,
            "mergeable": false,
            "mergeable_state": "dirty",
            "head": {"ref": "feature/x", "sha": "abc123"},
            "base": {"ref": "main"}
        }"""

        val CHECK_RUNS = """{
            "total_count": 3,
            "check_runs": [
                {"status": "completed", "conclusion": "success"},
                {"status": "completed", "conclusion": "failure"},
                {"status": "in_progress", "conclusion": null}
            ]
        }"""
    }
}
