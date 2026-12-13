package org.baconana.mybeautifulgit_chan.forge

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.baconana.mybeautifulgit_chan.domain.RemoteHostKind
import org.baconana.mybeautifulgit_chan.domain.forge.AdapterMode
import org.baconana.mybeautifulgit_chan.domain.forge.ContributionKind
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeCapability
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeChecksState
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeConnection
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeConnectionState
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeErrorKind
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeMergeability
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeMergeRequestRequest
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeOutcome
import org.baconana.mybeautifulgit_chan.domain.forge.ForgePermissions
import org.baconana.mybeautifulgit_chan.domain.forge.ForgePullRequestState
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeRepository
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeRepositoryLink
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeRepositoryRef
import org.baconana.mybeautifulgit_chan.domain.forge.RepoAdapterBinding
import org.baconana.mybeautifulgit_chan.domain.forge.contributionState
import org.baconana.mybeautifulgit_chan.domain.forge.errorOrNull
import org.baconana.mybeautifulgit_chan.domain.forge.resolveAdapterBinding
import org.baconana.mybeautifulgit_chan.domain.forge.valueOrNull
import org.baconana.mybeautifulgit_chan.domain.parseRemoteUrl

class GitLabAdapterTest {

    @Test
    fun `gitlab remote keeps a nested group namespace`() {
        val identity = parseRemoteUrl("git@gitlab.com:group/sub/repo.git")
        val ref = ForgeRepositoryRef.fromGitLabRemote(identity)

        assertEquals(RemoteHostKind.GitLab, identity.hostKind)
        assertEquals("group/sub", ref?.owner)
        assertEquals("group/sub/repo", ref?.fullName)
        assertNull(ForgeRepositoryRef.fromRemote(identity))
    }

    @Test
    fun `identity uses PRIVATE-TOKEN and parses the username`() = runBlocking {
        val transport = FakeTransport { response(200, IDENTITY) }
        val adapter = adapter(transport)

        val identity = assertNotNull(
            adapter.identity(status(ForgeCapability.Identity)).valueOrNull(),
        )

        assertEquals(42L, identity.id)
        assertEquals("alice", identity.login)
        assertEquals("Alice", identity.name)
        val request = transport.requests.single()
        assertEquals("https://gitlab.com/api/v4/user", request.url)
        assertEquals(TOKEN, request.headers["PRIVATE-TOKEN"])
        assertNull(request.headers["Authorization"])
        assertFalse(request.url.contains(TOKEN))
    }

    @Test
    fun `verify always refreshes the token identity`() = runBlocking {
        var calls = 0
        val transport = FakeTransport {
            calls += 1
            response(200, """{"id":$calls,"username":"alice$calls"}""")
        }
        val adapter = adapter(transport)
        val connection = connection()

        assertEquals("alice1", adapter.verify(connection, TOKEN).valueOrNull()?.login)
        assertEquals("alice2", adapter.verify(connection, TOKEN).valueOrNull()?.login)
        assertEquals(2, transport.requests.size)
    }

    @Test
    fun `nested group metadata encodes the full project path`() = runBlocking {
        val transport = FakeTransport { response(200, NESTED_PROJECT) }
        val adapter = adapter(transport)
        val target = ForgeRepositoryRef("group/sub", "repo")

        val repository = assertNotNull(
            adapter.repository(status(ForgeCapability.RepositoryMetadata), target)
                .valueOrNull(),
        )

        assertEquals("group/sub/repo", repository.ref.fullName)
        assertEquals("group/sub/repo", repository.ref.pathWithNamespace)
        assertEquals("main", repository.defaultBranch)
        assertTrue(repository.private)
        assertFalse(repository.fork)
        assertEquals(ForgeRepositoryRef("group/sub", "repo"), repository.canonical?.ref)
        assertNull(repository.upstream)

        // group_access (40) is higher than project_access (30).
        assertEquals(true, repository.permissions.push)
        assertEquals(true, repository.permissions.maintain)
        assertEquals(false, repository.permissions.admin)
        assertEquals(true, repository.permissions.pull)
        assertNull(repository.permissions.triage)

        val collaborator = contributionState("alice", repository)
        assertEquals(ContributionKind.Collaborator, collaborator.kind)
        assertTrue(collaborator.evidence.any { it.contains("group/sub/repo") })

        assertEquals(
            "https://gitlab.com/api/v4/projects/group%2Fsub%2Frepo",
            transport.requests.single().url,
        )
    }

    @Test
    fun `an own namespace is own and missing permissions stay unknown`() = runBlocking {
        val transport = FakeTransport { request ->
            when {
                request.url.endsWith("alice%2Frepo") -> response(200, OWN_PROJECT)
                else -> response(200, NO_PERMISSIONS_PROJECT)
            }
        }
        val adapter = adapter(transport)

        val own = assertNotNull(
            adapter.repository(
                status(ForgeCapability.RepositoryMetadata),
                ForgeRepositoryRef("alice", "repo"),
            ).valueOrNull(),
        )
        assertEquals(ContributionKind.Own, contributionState("alice", own).kind)

        val unknown = assertNotNull(
            adapter.repository(
                status(ForgeCapability.RepositoryMetadata),
                ForgeRepositoryRef("upstream", "repo"),
                refresh = true,
            ).valueOrNull(),
        )
        assertEquals(ContributionKind.Unknown, contributionState("alice", unknown).kind)
        assertNull(unknown.permissions.push)
    }

    @Test
    fun `access levels map to confirmed permissions`() = runBlocking {
        var calls = 0
        val transport = FakeTransport {
            calls += 1
            response(200, if (calls == 1) READ_ONLY_PROJECT else GUEST_PROJECT)
        }
        val adapter = adapter(transport)
        val target = ForgeRepositoryRef("upstream", "repo")

        val readOnly = assertNotNull(
            adapter.repository(
                status(ForgeCapability.RepositoryMetadata),
                target,
                refresh = true,
            ).valueOrNull(),
        )
        assertEquals(false, readOnly.permissions.push)
        assertEquals(ContributionKind.ReadOnly, contributionState("alice", readOnly).kind)

        val guest = assertNotNull(
            adapter.repository(
                status(ForgeCapability.RepositoryMetadata),
                target,
                refresh = true,
            ).valueOrNull(),
        )
        assertEquals(false, guest.permissions.push)
        assertEquals(false, guest.permissions.pull)
        assertEquals(ContributionKind.ReadOnly, contributionState("alice", guest).kind)
    }

    @Test
    fun `fork metadata keeps forked_from as the upstream project`() = runBlocking {
        val transport = FakeTransport { response(200, FORK_PROJECT) }
        val adapter = adapter(transport)

        val repository = assertNotNull(
            adapter.repository(
                status(ForgeCapability.RepositoryMetadata),
                ForgeRepositoryRef("octocat", "repo"),
            ).valueOrNull(),
        )

        assertTrue(repository.fork)
        assertEquals(ForgeRepositoryRef("upstream", "repo"), repository.parent?.ref)
        assertEquals(55L, repository.parent?.id)
        assertEquals(repository.parent?.ref, repository.canonical?.ref)
        assertEquals(repository.parent?.ref, repository.upstream?.ref)
        assertEquals(ContributionKind.Fork, contributionState("octocat", repository).kind)
    }

    @Test
    fun `merge request lookup encodes branches and filters by source project`() = runBlocking {
        val transport = FakeTransport { request ->
            when {
                request.url.endsWith("octocat%2Frepo") -> response(200, FORK_PROJECT)
                request.url.contains("/merge_requests?") ->
                    response(200, "[$OTHER_FORK_MERGE_REQUEST,$FORK_MERGE_REQUEST]")

                else -> response(404, "{}")
            }
        }
        val adapter = adapter(transport)

        val result = adapter.findMergeRequest(
            status = status(ForgeCapability.PullRequestLookup),
            target = ForgeRepositoryRef("upstream", "repo"),
            sourceBranch = "feature/x",
            targetBranch = "main",
            source = ForgeRepositoryRef("octocat", "repo"),
        )
        val mr = assertNotNull(result.valueOrNull())

        assertEquals(8, mr.number)
        assertEquals(ForgePullRequestState.Open, mr.state)
        assertNull(mr.headOwner)
        assertEquals("feature/x", mr.headBranch)
        assertEquals("main", mr.baseBranch)
        assertEquals(
            "https://gitlab.com/api/v4/projects/upstream%2Frepo/merge_requests" +
                "?state=all&source_branch=feature%2Fx&target_branch=main&per_page=100",
            transport.requests.last().url,
        )
    }

    @Test
    fun `merge request lookup prefers an open draft and reports merged state`() = runBlocking {
        val transport = FakeTransport { request ->
            when {
                request.url.endsWith("upstream%2Frepo") -> response(200, UPSTREAM_PROJECT)
                else -> response(200, "[$MERGED_MERGE_REQUEST,$DRAFT_MERGE_REQUEST]")
            }
        }
        val adapter = adapter(transport)

        val mr = assertNotNull(
            adapter.findMergeRequest(
                status = status(ForgeCapability.PullRequestLookup),
                target = ForgeRepositoryRef("upstream", "repo"),
                sourceBranch = "feature/x",
                targetBranch = "main",
            ).valueOrNull(),
        )

        assertEquals(7, mr.number)
        assertEquals(ForgePullRequestState.Draft, mr.state)
        assertTrue(mr.isOpen)
        assertTrue(mr.draft)
    }

    @Test
    fun `merge request lookup returns null for a different fork only`() = runBlocking {
        val transport = FakeTransport { request ->
            when {
                request.url.endsWith("octocat%2Frepo") -> response(200, FORK_PROJECT)
                else -> response(200, "[$OTHER_FORK_MERGE_REQUEST]")
            }
        }
        val adapter = adapter(transport)

        val result = adapter.findMergeRequest(
            status = status(ForgeCapability.PullRequestLookup),
            target = ForgeRepositoryRef("upstream", "repo"),
            sourceBranch = "feature/x",
            targetBranch = "main",
            source = ForgeRepositoryRef("octocat", "repo"),
        )

        assertTrue(result is ForgeOutcome.Success)
        assertNull(result.valueOrNull())
    }

    @Test
    fun `compare url uses the verified page and from_project_id for a fork`() {
        val adapter = adapter(FakeTransport { response(200, NESTED_PROJECT) })
        val connection = connection()

        val sameProject = adapter.compareUrl(
            connection,
            repository(),
            base = "main",
            head = "feature/thing",
        )
        assertEquals(
            "https://gitlab.com/group/sub/repo/-/compare/main...feature%2Fthing",
            sameProject.url,
        )
        assertTrue(sameProject.verified)

        val fork = repository(
            owner = "octocat",
            name = "repo",
            id = 101,
            fork = true,
            parent = ForgeRepositoryLink(
                ref = ForgeRepositoryRef("upstream", "repo"),
                htmlUrl = "https://gitlab.com/upstream/repo",
                defaultBranch = "main",
                id = 55,
            ),
        )
        val forkPage = adapter.compareUrl(connection, fork, "main", "feature/thing")
        assertEquals(
            "https://gitlab.com/upstream/repo/-/compare/main...feature%2Fthing" +
                "?from_project_id=101",
            forkPage.url,
        )
        assertTrue(forkPage.verified)

        val upstream = repository(owner = "upstream", name = "repo", id = 55)
        val explicit = adapter.compareUrl(
            connection,
            upstream,
            base = "main",
            head = "feature/thing",
            headProjectId = 101,
        )
        assertEquals(
            "https://gitlab.com/upstream/repo/-/compare/main...feature%2Fthing" +
                "?from_project_id=101",
            explicit.url,
        )

        val forged = adapter.compareUrl(
            connection,
            repository().copy(htmlUrl = "https://evil.example/group/sub/repo"),
            base = "main",
            head = "feature",
        )
        assertNull(forged.url)
        assertFalse(forged.verified)

        val badBranch = adapter.compareUrl(connection, repository(), "main", "bad\nbranch")
        assertNull(badBranch.url)
        assertFalse(badBranch.verified)

        val badProject = adapter.compareUrl(
            connection,
            repository(),
            base = "main",
            head = "feature",
            headProjectId = 0,
        )
        assertNull(badProject.url)
    }

    @Test
    fun `a foreign or mismatched project url is rejected`() = runBlocking {
        val transport = FakeTransport {
            response(
                200,
                NESTED_PROJECT.replace(
                    "\"web_url\": \"https://gitlab.com/group/sub/repo\"",
                    "\"web_url\": \"https://evil.example/group/sub/repo\"",
                ),
            )
        }
        val adapter = adapter(transport)

        val result = adapter.repository(
            status(ForgeCapability.RepositoryMetadata),
            ForgeRepositoryRef("group/sub", "repo"),
        )

        assertEquals(ForgeErrorKind.Malformed, result.errorOrNull()?.kind)
        assertNull(result.valueOrNull())
    }

    @Test
    fun `creating a merge request previews, rechecks and invalidates the cache`() = runBlocking {
        var listCalls = 0
        val transport = FakeTransport { request ->
            when {
                request.method == "POST" -> response(201, NESTED_MERGE_REQUEST)
                request.url.contains("/merge_requests?") -> {
                    listCalls += 1
                    if (listCalls == 1) {
                        response(200, "[]")
                    } else {
                        response(200, "[$NESTED_MERGE_REQUEST]")
                    }
                }

                else -> response(200, NESTED_PROJECT)
            }
        }
        val adapter = adapter(transport)
        val target = ForgeRepositoryRef("group/sub", "repo")
        val request = ForgeMergeRequestRequest(
            target = target,
            source = target,
            title = " Add feature ",
            body = "Details",
            sourceBranch = "feature/x",
            targetBranch = "main",
            draft = true,
        )

        val preview = adapter.createPreview(request)
        assertEquals("POST", preview.method)
        assertEquals("/projects/group%2Fsub%2Frepo/merge_requests", preview.path)
        assertEquals("Draft: Add feature", preview.title)
        assertEquals("group/sub/repo", preview.sourceProject)
        assertEquals("group/sub/repo", preview.targetProject)
        assertEquals("feature/x", preview.sourceBranch)
        assertEquals("main", preview.targetBranch)
        assertTrue(preview.draft)
        assertFalse(preview.crossProject)

        val created = assertNotNull(
            adapter.createMergeRequest(
                status(ForgeCapability.PullRequestCreate),
                request,
            ).valueOrNull(),
        )
        assertEquals(7, created.number)

        val post = transport.requests[2]
        assertEquals(
            "https://gitlab.com/api/v4/projects/group%2Fsub%2Frepo/merge_requests",
            post.url,
        )
        assertEquals("POST", post.method)
        val payload = Json.parseToJsonElement(post.body.orEmpty()).jsonObject
        assertEquals("Draft: Add feature", payload["title"]?.jsonPrimitive?.content)
        assertEquals("feature/x", payload["source_branch"]?.jsonPrimitive?.content)
        assertEquals("main", payload["target_branch"]?.jsonPrimitive?.content)
        assertEquals("Details", payload["description"]?.jsonPrimitive?.content)
        assertNull(payload["draft"])
        assertNull(payload["target_project_id"])
        assertFalse(post.body.orEmpty().contains(TOKEN))

        val found = assertNotNull(
            adapter.findMergeRequest(
                status = status(ForgeCapability.PullRequestLookup),
                target = target,
                sourceBranch = "feature/x",
                targetBranch = "main",
            ).valueOrNull(),
        )
        assertEquals(7, found.number)
        assertEquals(2, listCalls)
        assertEquals(4, transport.requests.size)
    }

    @Test
    fun `a fork merge request posts to the source project with the target id`() = runBlocking {
        val transport = FakeTransport { request ->
            when {
                request.method == "POST" -> response(201, FORK_MERGE_REQUEST)
                request.url.contains("/merge_requests?") -> response(200, "[]")
                request.url.endsWith("upstream%2Frepo") -> response(200, UPSTREAM_PROJECT)
                request.url.endsWith("octocat%2Frepo") -> response(200, FORK_PROJECT)
                else -> response(404, "{}")
            }
        }
        val adapter = adapter(transport)
        val request = ForgeMergeRequestRequest(
            target = ForgeRepositoryRef("upstream", "repo"),
            source = ForgeRepositoryRef("octocat", "repo"),
            title = "Add feature",
            sourceBranch = "feature/x",
            targetBranch = "main",
        )

        val preview = adapter.createPreview(request)
        assertTrue(preview.crossProject)
        assertEquals("octocat/repo", preview.sourceProject)
        assertEquals("upstream/repo", preview.targetProject)

        val created = assertNotNull(
            adapter.createMergeRequest(
                status(ForgeCapability.PullRequestCreate),
                request,
            ).valueOrNull(),
        )
        assertEquals(8, created.number)
        assertEquals("https://gitlab.com/upstream/repo/-/merge_requests/8", created.url)

        val post = transport.requests.last()
        assertEquals("POST", post.method)
        assertEquals(
            "https://gitlab.com/api/v4/projects/octocat%2Frepo/merge_requests",
            post.url,
        )
        val payload = Json.parseToJsonElement(post.body.orEmpty()).jsonObject
        assertEquals(55, payload["target_project_id"]?.jsonPrimitive?.int)
        assertEquals("feature/x", payload["source_branch"]?.jsonPrimitive?.content)
        assertEquals("main", payload["target_branch"]?.jsonPrimitive?.content)
        assertNull(payload["draft"])
        assertFalse(post.body.orEmpty().contains(TOKEN))
    }

    @Test
    fun `an open merge request blocks creation`() = runBlocking {
        val transport = FakeTransport { request ->
            when {
                request.url.contains("/merge_requests?") ->
                    response(200, "[$NESTED_MERGE_REQUEST]")

                else -> response(200, NESTED_PROJECT)
            }
        }
        val adapter = adapter(transport)
        val target = ForgeRepositoryRef("group/sub", "repo")
        val request = ForgeMergeRequestRequest(
            target = target,
            source = target,
            title = "Add feature",
            sourceBranch = "feature/x",
            targetBranch = "main",
        )

        val result = adapter.createMergeRequest(
            status(ForgeCapability.PullRequestCreate),
            request,
        )

        assertEquals(ForgeErrorKind.Conflict, result.errorOrNull()?.kind)
        assertEquals(
            "https://gitlab.com/group/sub/repo/-/merge_requests/7",
            result.errorOrNull()?.detail,
        )
        assertTrue(transport.requests.none { it.method == "POST" })
    }

    @Test
    fun `a cross-project request from a non-fork is refused before a post`() = runBlocking {
        val transport = FakeTransport { request ->
            when {
                request.url.endsWith("octocat%2Frepo") -> response(200, NON_FORK_PROJECT)
                request.url.endsWith("upstream%2Frepo") -> response(200, UPSTREAM_PROJECT)
                else -> response(404, "{}")
            }
        }
        val adapter = adapter(transport)
        val request = ForgeMergeRequestRequest(
            target = ForgeRepositoryRef("upstream", "repo"),
            source = ForgeRepositoryRef("octocat", "repo"),
            title = "Add feature",
            sourceBranch = "feature/x",
            targetBranch = "main",
        )

        val result = adapter.createMergeRequest(
            status(ForgeCapability.PullRequestCreate),
            request,
        )

        assertEquals(ForgeErrorKind.InvalidRequest, result.errorOrNull()?.kind)
        assertTrue(transport.requests.none { it.method == "POST" })
        assertTrue(transport.requests.none { it.url.contains("/merge_requests?") })
    }

    @Test
    fun `create is refused until the dangerous capability is confirmed`() = runBlocking {
        val transport = FakeTransport { response(200, NESTED_PROJECT) }
        val adapter = adapter(transport)
        val target = ForgeRepositoryRef("group/sub", "repo")

        val denied = adapter.createMergeRequest(
            status = status(mode = AdapterMode.Full),
            request = ForgeMergeRequestRequest(
                target = target,
                source = target,
                title = "Add feature",
                sourceBranch = "feature/x",
                targetBranch = "main",
            ),
        )

        assertEquals(ForgeErrorKind.Forbidden, denied.errorOrNull()?.kind)
        assertTrue(transport.requests.isEmpty())
    }

    @Test
    fun `an inactive binding and a missing token fail before any request`() = runBlocking {
        val transport = FakeTransport { response(200, NESTED_PROJECT) }
        val adapter = adapter(transport)
        val target = ForgeRepositoryRef("group/sub", "repo")

        val inactive = adapter.repository(
            status(ForgeCapability.RepositoryMetadata, active = false),
            target,
        )
        assertEquals(ForgeErrorKind.Forbidden, inactive.errorOrNull()?.kind)

        val noToken = GitLabAdapter(
            api = api(transport),
            tokenFor = { null },
        ).repository(status(ForgeCapability.RepositoryMetadata), target)
        assertEquals(ForgeErrorKind.Unauthorized, noToken.errorOrNull()?.kind)
        assertTrue(transport.requests.isEmpty())
    }

    @Test
    fun `invalid input is rejected before a request`() = runBlocking {
        val transport = FakeTransport { response(200, NESTED_PROJECT) }
        val adapter = adapter(transport)
        val target = ForgeRepositoryRef("group/sub", "repo")

        val emptyTitle = adapter.createMergeRequest(
            status = status(ForgeCapability.PullRequestCreate),
            request = ForgeMergeRequestRequest(
                target = target,
                source = target,
                title = " ",
                sourceBranch = "feature/x",
                targetBranch = "main",
            ),
        )
        assertEquals(ForgeErrorKind.InvalidRequest, emptyTitle.errorOrNull()?.kind)

        val badBranch = adapter.createMergeRequest(
            status = status(ForgeCapability.PullRequestCreate),
            request = ForgeMergeRequestRequest(
                target = target,
                source = target,
                title = "Add feature",
                sourceBranch = "bad branch",
                targetBranch = "main",
            ),
        )
        assertEquals(ForgeErrorKind.InvalidRequest, badBranch.errorOrNull()?.kind)
        assertTrue(transport.requests.isEmpty())
    }

    @Test
    fun `edit updates an mr through the source project and keeps a draft prefix`() = runBlocking {
        val transport = FakeTransport { request ->
            when {
                request.method == "PUT" &&
                    request.url.endsWith("/projects/octocat%2Frepo/merge_requests/8") ->
                    response(200, UPDATED_FORK_MERGE_REQUEST)

                else -> response(404, "{}")
            }
        }
        val source = ForgeRepositoryRef("octocat", "repo")
        val target = ForgeRepositoryRef("upstream", "repo")

        val preview = adapter(transport).updatePreview(
            source = source,
            iid = 8,
            title = "New title",
            body = "New body",
            draft = true,
        )
        assertEquals("PUT", preview.method)
        assertEquals("/projects/octocat%2Frepo/merge_requests/8", preview.path)
        assertEquals("Draft: New title", preview.title)
        assertTrue(preview.draft)

        val updated = assertNotNull(
            adapter(transport).updateMergeRequest(
                status = status(ForgeCapability.PullRequestCreate),
                source = source,
                target = target,
                iid = 8,
                title = "New title",
                body = "New body",
                draft = true,
            ).valueOrNull(),
        )

        assertEquals("Draft: New title", updated.title)
        assertEquals("New body", updated.body)
        assertTrue(updated.draft)
        val payload = Json.parseToJsonElement(
            transport.requests.single().body.orEmpty(),
        ).jsonObject
        assertEquals("Draft: New title", payload["title"]?.jsonPrimitive?.content)
        assertEquals("New body", payload["description"]?.jsonPrimitive?.content)
    }

    @Test
    fun `merge request status parses mergeability and pipeline`() = runBlocking {
        val transport = FakeTransport { response(200, MERGE_REQUEST_STATUS) }
        val source = ForgeRepositoryRef("group/sub", "repo")

        val mrStatus = assertNotNull(
            adapter(transport).mergeRequestStatus(
                status = status(ForgeCapability.PullRequestLookup),
                source = source,
                iid = 7,
            ).valueOrNull(),
        )

        assertEquals(ForgePullRequestState.Open, mrStatus.state)
        assertEquals(ForgeMergeability.Blocked, mrStatus.mergeability)
        assertEquals(ForgeChecksState.Pending, mrStatus.checks)
        assertEquals(1, transport.requests.size)
        assertTrue(
            transport.requests.single().url
                .endsWith("/projects/group%2Fsub%2Frepo/merge_requests/7"),
        )
    }

    private fun adapter(transport: ForgeTransport): GitLabAdapter =
        GitLabAdapter(api = api(transport), tokenFor = { TOKEN })

    private fun api(transport: ForgeTransport): ForgeApiClient =
        ForgeApiClient(
            transport = transport,
            cache = ForgeCache(ttlMs = 60_000, now = { NOW }),
            rateLimiter = ForgeRateLimiter(now = { NOW }),
            now = { NOW },
        )

    private fun connection() = ForgeConnection(
        id = "gl1",
        providerId = "gitlab",
        host = "gitlab.com",
        account = "alice",
        credentialKey = "gitlab/gitlab.com/gl1",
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
        owner: String = "group/sub",
        name: String = "repo",
        id: Long = 101,
        fork: Boolean = false,
        parent: ForgeRepositoryLink? = null,
    ) = ForgeRepository(
        id = id,
        ref = ForgeRepositoryRef(owner, name),
        htmlUrl = "https://gitlab.com/$owner/$name",
        defaultBranch = "main",
        private = false,
        fork = fork,
        parent = parent,
        permissions = ForgePermissions(push = true),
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
        const val TOKEN = "glpat-12345678901234567890"

        val IDENTITY = """{
            "id": 42,
            "username": "alice",
            "name": "Alice",
            "avatar_url": "https://gitlab.com/uploads/-/system/user/avatar/42/avatar.png"
        }"""

        val NESTED_PROJECT = """{
            "id": 101,
            "path_with_namespace": "group/sub/repo",
            "web_url": "https://gitlab.com/group/sub/repo",
            "default_branch": "main",
            "visibility": "private",
            "permissions": {
                "project_access": {"access_level": 30},
                "group_access": {"access_level": 40}
            },
            "forked_from_project": null
        }"""

        val OWN_PROJECT = """{
            "id": 102,
            "path_with_namespace": "alice/repo",
            "web_url": "https://gitlab.com/alice/repo",
            "default_branch": "main",
            "visibility": "private",
            "permissions": {"project_access": {"access_level": 30}},
            "forked_from_project": null
        }"""

        val NO_PERMISSIONS_PROJECT = """{
            "id": 55,
            "path_with_namespace": "upstream/repo",
            "web_url": "https://gitlab.com/upstream/repo",
            "default_branch": "main",
            "visibility": "public",
            "forked_from_project": null
        }"""

        val READ_ONLY_PROJECT = """{
            "id": 55,
            "path_with_namespace": "upstream/repo",
            "web_url": "https://gitlab.com/upstream/repo",
            "default_branch": "main",
            "visibility": "public",
            "permissions": {
                "project_access": {"access_level": 20},
                "group_access": null
            },
            "forked_from_project": null
        }"""

        val MERGE_REQUEST_STATUS = """{
            "iid": 7,
            "state": "opened",
            "draft": false,
            "detailed_merge_status": "ci_must_pass",
            "has_conflicts": false,
            "merge_status": "can_be_merged",
            "head_pipeline": {"status": "running"}
        }"""

        val GUEST_PROJECT = """{
            "id": 55,
            "path_with_namespace": "upstream/repo",
            "web_url": "https://gitlab.com/upstream/repo",
            "default_branch": "main",
            "visibility": "public",
            "permissions": {
                "project_access": {"access_level": 10},
                "group_access": null
            },
            "forked_from_project": null
        }"""

        val FORK_PROJECT = """{
            "id": 101,
            "path_with_namespace": "octocat/repo",
            "web_url": "https://gitlab.com/octocat/repo",
            "default_branch": "main",
            "visibility": "public",
            "permissions": {"project_access": {"access_level": 30}},
            "forked_from_project": {
                "id": 55,
                "path_with_namespace": "upstream/repo",
                "web_url": "https://gitlab.com/upstream/repo",
                "default_branch": "main"
            }
        }"""

        val NON_FORK_PROJECT = """{
            "id": 101,
            "path_with_namespace": "octocat/repo",
            "web_url": "https://gitlab.com/octocat/repo",
            "default_branch": "main",
            "visibility": "public",
            "forked_from_project": null
        }"""

        val UPSTREAM_PROJECT = """{
            "id": 55,
            "path_with_namespace": "upstream/repo",
            "web_url": "https://gitlab.com/upstream/repo",
            "default_branch": "main",
            "visibility": "public",
            "forked_from_project": null
        }"""

        val NESTED_MERGE_REQUEST = """{
            "id": 901,
            "iid": 7,
            "project_id": 101,
            "title": "Draft: Add feature",
            "description": "",
            "state": "opened",
            "web_url": "https://gitlab.com/group/sub/repo/-/merge_requests/7",
            "source_branch": "feature/x",
            "target_branch": "main",
            "source_project_id": 101,
            "target_project_id": 101,
            "draft": true
        }"""

        val FORK_MERGE_REQUEST = """{
            "id": 902,
            "iid": 8,
            "project_id": 55,
            "title": "Add feature",
            "description": "",
            "state": "opened",
            "web_url": "https://gitlab.com/upstream/repo/-/merge_requests/8",
            "source_branch": "feature/x",
            "target_branch": "main",
            "source_project_id": 101,
            "target_project_id": 55,
            "draft": false
        }"""

        val OTHER_FORK_MERGE_REQUEST = """{
            "id": 903,
            "iid": 9,
            "project_id": 55,
            "title": "Other fork",
            "description": "",
            "state": "opened",
            "web_url": "https://gitlab.com/upstream/repo/-/merge_requests/9",
            "source_branch": "feature/x",
            "target_branch": "main",
            "source_project_id": 202,
            "target_project_id": 55,
            "draft": false
        }"""

        val MERGED_MERGE_REQUEST = """{
            "id": 904,
            "iid": 5,
            "project_id": 55,
            "title": "Old",
            "description": "",
            "state": "merged",
            "web_url": "https://gitlab.com/upstream/repo/-/merge_requests/5",
            "source_branch": "feature/x",
            "target_branch": "main",
            "source_project_id": 55,
            "target_project_id": 55,
            "draft": false
        }"""

        val UPDATED_FORK_MERGE_REQUEST = """{
            "id": 902,
            "iid": 8,
            "project_id": 55,
            "title": "Draft: New title",
            "description": "New body",
            "state": "opened",
            "web_url": "https://gitlab.com/upstream/repo/-/merge_requests/8",
            "source_branch": "feature/x",
            "target_branch": "main",
            "source_project_id": 101,
            "target_project_id": 55,
            "draft": true
        }"""

        val DRAFT_MERGE_REQUEST = """{
            "id": 905,
            "iid": 7,
            "project_id": 55,
            "title": "Draft: Add feature",
            "description": "",
            "state": "opened",
            "web_url": "https://gitlab.com/upstream/repo/-/merge_requests/7",
            "source_branch": "feature/x",
            "target_branch": "main",
            "source_project_id": 55,
            "target_project_id": 55,
            "draft": true
        }"""
    }
}
