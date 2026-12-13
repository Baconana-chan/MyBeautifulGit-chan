package org.baconana.mybeautifulgit_chan.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.baconana.mybeautifulgit_chan.domain.forge.AdapterMode
import org.baconana.mybeautifulgit_chan.domain.forge.ContributionKind
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeAccounts
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeCapability
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeConnection
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeConnectionState
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeErrorKind
import org.baconana.mybeautifulgit_chan.domain.forge.ForgePullRequestState
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeRepositoryRef
import org.baconana.mybeautifulgit_chan.domain.forge.RepoAdapterBinding
import org.baconana.mybeautifulgit_chan.domain.forge.errorOrNull
import org.baconana.mybeautifulgit_chan.domain.forge.valueOrNull
import org.baconana.mybeautifulgit_chan.forge.ForgeApiClient
import org.baconana.mybeautifulgit_chan.forge.ForgeCache
import org.baconana.mybeautifulgit_chan.forge.ForgeHttpRequest
import org.baconana.mybeautifulgit_chan.forge.ForgeHttpResponse
import org.baconana.mybeautifulgit_chan.forge.ForgeRateLimiter
import org.baconana.mybeautifulgit_chan.forge.ForgeTransport

class ForgeContributionServiceTest {

    @Test
    fun `github own repository yields a creatable preflight and exact preview`() = withService(
        responder = { request ->
            when {
                request.url.endsWith("/user") -> response(200, IDENTITY)
                request.url.endsWith("/repos/octocat/repo") -> response(200, OWN_REPOSITORY)
                request.url.contains("/pulls?") -> response(200, "[]")
                request.url.contains("/branches/feature%2Fx") -> response(200, "{}")
                else -> response(404, "{}")
            }
        },
    ) { service, requests ->
        val snapshot = assertNotNull(
            service.load(
                binding = binding("github"),
                accounts = accounts("github"),
                remoteUrl = "https://github.com/octocat/repo.git",
                currentBranch = "feature/x",
            ).valueOrNull(),
        )

        assertEquals("github", snapshot.providerId)
        assertEquals(ForgeRepositoryRef("octocat", "repo"), snapshot.target)
        assertEquals(ContributionKind.Own, snapshot.contribution.kind)
        assertEquals("main", snapshot.baseBranch)
        assertEquals("feature/x", snapshot.headBranch)
        assertEquals(true, snapshot.branchExists)
        assertNull(snapshot.existing)
        assertTrue(snapshot.existingChecked)
        assertTrue(snapshot.canCreate)
        assertEquals(ContributionBlock.None, snapshot.block)
        assertTrue(snapshot.compare.verified)
        assertEquals(
            "https://github.com/octocat/repo/compare/main...feature/x",
            snapshot.compare.url,
        )
        assertEquals(
            "Bearer $TOKEN",
            requests.first { it.url.endsWith("/user") }.headers["Authorization"],
        )

        val preview = assertNotNull(
            service.preview(snapshot, " Add feature ", "Details", draft = true, baseBranch = "main", headBranch = "feature/x"),
        )
        assertEquals("POST", preview.method)
        assertEquals("/repos/octocat/repo/pulls", preview.path)
        assertEquals("Add feature", preview.title)
        assertEquals("octocat/repo", preview.source)
        assertEquals("feature/x", preview.headBranch)
        assertEquals("octocat/repo", preview.target)
        assertEquals("main", preview.baseBranch)
        assertTrue(preview.draft)
        assertEquals("Details".length, preview.bodyChars)
        assertFalse(preview.crossProject)
    }

    @Test
    fun `github creation rechecks the lookup and returns the created pull request`() = withService(
        responder = { request ->
            when {
                request.url.endsWith("/user") -> response(200, IDENTITY)
                request.url.endsWith("/repos/octocat/repo") -> response(200, OWN_REPOSITORY)
                request.url.contains("/pulls?") -> response(200, "[]")
                request.url.endsWith("/pulls") && request.method == "POST" ->
                    response(201, PULL_REQUEST)
                request.url.contains("/branches/feature%2Fx") -> response(200, "{}")
                else -> response(404, "{}")
            }
        },
    ) { service, _ ->
        val binding = binding("github")
        val accounts = accounts("github")
        val snapshot = assertNotNull(
            service.load(
                binding = binding,
                accounts = accounts,
                remoteUrl = "https://github.com/octocat/repo.git",
                currentBranch = "feature/x",
            ).valueOrNull(),
        )

        val created = assertNotNull(
            service.create(
                snapshot = snapshot,
                binding = binding,
                accounts = accounts,
                title = "Add feature",
                body = "",
                draft = false,
                baseBranch = "main",
                headBranch = "feature/x",
            ).valueOrNull(),
        )

        assertEquals(7, created.number)
        assertEquals("https://github.com/octocat/repo/pull/7", created.url)
    }

    @Test
    fun `read only repository explains the block instead of offering creation`() = withService(
        responder = { request ->
            when {
                request.url.endsWith("/user") -> response(200, IDENTITY)
                request.url.endsWith("/repos/upstream/repo") -> response(200, READ_ONLY_REPOSITORY)
                request.url.contains("/pulls?") -> response(200, "[]")
                request.url.contains("/branches/feature%2Fx") -> response(200, "{}")
                else -> response(404, "{}")
            }
        },
    ) { service, _ ->
        val snapshot = assertNotNull(
            service.load(
                binding = binding("github"),
                accounts = accounts("github"),
                remoteUrl = "https://github.com/upstream/repo.git",
                currentBranch = "feature/x",
            ).valueOrNull(),
        )

        assertEquals(ContributionKind.ReadOnly, snapshot.contribution.kind)
        assertFalse(snapshot.canCreate)
        assertEquals(ContributionBlock.ReadOnly, snapshot.block)
        assertEquals("https://github.com/upstream/repo/fork", snapshot.forkUrl)
    }

    @Test
    fun `github fork targets the canonical project and keeps the fork as the source`() = withService(
        responder = { request ->
            when {
                request.url.endsWith("/user") -> response(200, IDENTITY)
                request.url.endsWith("/repos/octocat/repo") -> response(200, FORK_REPOSITORY)
                request.url.contains("/pulls?") -> response(200, "[]")
                request.url.contains("/branches/feature%2Fx") -> response(200, "{}")
                else -> response(404, "{}")
            }
        },
    ) { service, _ ->
        val snapshot = assertNotNull(
            service.load(
                binding = binding("github"),
                accounts = accounts("github"),
                remoteUrl = "https://github.com/octocat/repo.git",
                currentBranch = "feature/x",
            ).valueOrNull(),
        )

        assertEquals(ContributionKind.Fork, snapshot.contribution.kind)
        assertEquals(ForgeRepositoryRef("upstream", "repo"), snapshot.target)
        assertTrue(snapshot.canCreate)
        assertEquals(
            "https://github.com/upstream/repo/compare/main...octocat:feature/x",
            snapshot.compare.url,
        )

        val preview = assertNotNull(
            service.preview(snapshot, "Add feature", "", draft = false, baseBranch = "main", headBranch = "feature/x"),
        )
        assertEquals("/repos/upstream/repo/pulls", preview.path)
        assertEquals("octocat/repo", preview.source)
        assertEquals("upstream/repo", preview.target)
        assertTrue(preview.crossProject)
    }

    @Test
    fun `gitlab nested group uses the encoded project path and a draft title`() = withService(
        responder = { request ->
            when {
                request.url.endsWith("/user") -> response(200, GITLAB_IDENTITY)
                request.url.endsWith("/projects/group%2Fsub%2Frepo") ->
                    response(200, NESTED_PROJECT)
                request.url.contains("/merge_requests?") -> response(200, "[]")
                request.url.contains("/repository/branches/feature%2Fx") ->
                    response(200, "{}")
                else -> response(404, "{}")
            }
        },
    ) { service, requests ->
        val snapshot = assertNotNull(
            service.load(
                binding = binding("gitlab"),
                accounts = accounts("gitlab"),
                remoteUrl = "https://gitlab.com/group/sub/repo.git",
                currentBranch = "feature/x",
            ).valueOrNull(),
        )

        assertEquals(ContributionKind.Collaborator, snapshot.contribution.kind)
        assertEquals(ForgeRepositoryRef("group/sub", "repo"), snapshot.target)
        assertTrue(snapshot.canCreate)
        assertEquals(
            "https://gitlab.com/group/sub/repo/-/compare/main...feature%2Fx",
            snapshot.compare.url,
        )
        assertEquals(
            TOKEN,
            requests.first { it.url.endsWith("/user") }.headers["PRIVATE-TOKEN"],
        )

        val preview = assertNotNull(
            service.preview(snapshot, "Add feature", "", draft = true, baseBranch = "main", headBranch = "feature/x"),
        )
        assertEquals("POST", preview.method)
        assertEquals("/projects/group%2Fsub%2Frepo/merge_requests", preview.path)
        assertEquals("Draft: Add feature", preview.title)
        assertEquals("group/sub/repo", preview.source)
        assertEquals("group/sub/repo", preview.target)
        assertTrue(preview.draft)
        assertFalse(preview.crossProject)
    }

    @Test
    fun `a missing remote branch is a preflight block, not a false ready state`() = withService(
        responder = { request ->
            when {
                request.url.endsWith("/user") -> response(200, IDENTITY)
                request.url.endsWith("/repos/octocat/repo") -> response(200, OWN_REPOSITORY)
                request.url.contains("/pulls?") -> response(200, "[]")
                request.url.contains("/branches/feature%2Fx") -> response(404, "{}")
                else -> response(404, "{}")
            }
        },
    ) { service, _ ->
        val snapshot = assertNotNull(
            service.load(
                binding = binding("github"),
                accounts = accounts("github"),
                remoteUrl = "https://github.com/octocat/repo.git",
                currentBranch = "feature/x",
            ).valueOrNull(),
        )

        assertEquals(false, snapshot.branchExists)
        assertFalse(snapshot.canCreate)
        assertEquals(ContributionBlock.BranchMissing, snapshot.block)
    }

    @Test
    fun `an existing open pull request blocks a second creation`() = withService(
        responder = { request ->
            when {
                request.url.endsWith("/user") -> response(200, IDENTITY)
                request.url.endsWith("/repos/octocat/repo") -> response(200, OWN_REPOSITORY)
                request.url.contains("/pulls?") -> response(200, "[$PULL_REQUEST]")
                request.url.contains("/branches/feature%2Fx") -> response(200, "{}")
                else -> response(404, "{}")
            }
        },
    ) { service, _ ->
        val snapshot = assertNotNull(
            service.load(
                binding = binding("github"),
                accounts = accounts("github"),
                remoteUrl = "https://github.com/octocat/repo.git",
                currentBranch = "feature/x",
            ).valueOrNull(),
        )

        assertEquals(7, snapshot.existing?.number)
        assertFalse(snapshot.canCreate)
        assertEquals(ContributionBlock.ExistingOpen, snapshot.block)
    }

    @Test
    fun `an inactive binding never contacts the provider even when the account is connected`() {
        var calls = 0
        withService(
            responder = {
                calls += 1
                response(200, IDENTITY)
            },
        ) { service, _ ->
            val result = service.load(
                binding = binding("github", active = false),
                accounts = accounts("github"),
                remoteUrl = "https://github.com/octocat/repo.git",
                currentBranch = "feature/x",
            )

            assertEquals(ForgeErrorKind.Forbidden, result.errorOrNull()?.kind)
            assertEquals(0, calls)
        }
    }

    @Test
    fun `a missing token is unauthorized before any request`() {
        var calls = 0
        withService(
            token = null,
            responder = {
                calls += 1
                response(200, IDENTITY)
            },
        ) { service, _ ->
            val result = service.load(
                binding = binding("github"),
                accounts = accounts("github"),
                remoteUrl = "https://github.com/octocat/repo.git",
                currentBranch = "feature/x",
            )

            assertEquals(ForgeErrorKind.Unauthorized, result.errorOrNull()?.kind)
            assertEquals(0, calls)
        }
    }

    @Test
    fun `refresh status reads a github fork pr from the canonical target`() = withService(
        responder = { request ->
            when {
                request.url.endsWith("/user") -> response(200, IDENTITY)
                request.url.endsWith("/repos/octocat/repo") -> response(200, FORK_REPOSITORY)
                request.url.contains("/pulls?") -> response(200, "[]")
                request.url.contains("/branches/feature%2Fx") -> response(200, "{}")
                request.url.endsWith("/repos/upstream/repo/pulls/7") ->
                    response(200, PULL_REQUEST_STATUS)

                else -> response(404, "{}")
            }
        },
    ) { service, requests ->
        val snapshot = assertNotNull(
            service.load(
                binding = binding("github"),
                accounts = accounts("github"),
                remoteUrl = "https://github.com/octocat/repo.git",
                currentBranch = "feature/x",
            ).valueOrNull(),
        )

        val status = assertNotNull(
            service.refreshStatus(
                snapshot = snapshot,
                binding = binding("github"),
                accounts = accounts("github"),
                number = 7,
            ).valueOrNull(),
        )

        assertEquals(ForgePullRequestState.Open, status.state)
        assertTrue(requests.any { it.url.endsWith("/repos/upstream/repo/pulls/7") })
        assertFalse(requests.any { it.url.endsWith("/repos/octocat/repo/pulls/7") })
    }

    @Test
    fun `refresh status reads a gitlab fork mr from the source project`() = withService(
        responder = { request ->
            when {
                request.url.endsWith("/user") -> response(200, GITLAB_IDENTITY)
                request.url.endsWith("/projects/alice%2Frepo") ->
                    response(200, GITLAB_FORK_PROJECT)
                request.url.contains("/projects/upstream%2Frepo/merge_requests?") ->
                    response(200, "[]")
                request.url.contains(
                    "/projects/alice%2Frepo/repository/branches/feature%2Fx",
                ) -> response(200, "{}")
                request.url.endsWith("/projects/alice%2Frepo/merge_requests/7") ->
                    response(200, GITLAB_MR_STATUS)

                else -> response(404, "{}")
            }
        },
    ) { service, requests ->
        val snapshot = assertNotNull(
            service.load(
                binding = binding("gitlab"),
                accounts = accounts("gitlab"),
                remoteUrl = "https://gitlab.com/alice/repo.git",
                currentBranch = "feature/x",
            ).valueOrNull(),
        )

        val status = assertNotNull(
            service.refreshStatus(
                snapshot = snapshot,
                binding = binding("gitlab"),
                accounts = accounts("gitlab"),
                number = 7,
            ).valueOrNull(),
        )

        assertEquals(ForgePullRequestState.Open, status.state)
        assertTrue(requests.any { it.url.endsWith("/projects/alice%2Frepo/merge_requests/7") })
        assertFalse(requests.any { it.url.endsWith("/projects/upstream%2Frepo/merge_requests/7") })
    }

    @Test
    fun `refresh status does not call the provider for an inactive binding`() = withService(
        responder = { request ->
            when {
                request.url.endsWith("/user") -> response(200, IDENTITY)
                request.url.endsWith("/repos/octocat/repo") -> response(200, OWN_REPOSITORY)
                request.url.contains("/pulls?") -> response(200, "[]")
                request.url.contains("/branches/feature%2Fx") -> response(200, "{}")
                else -> response(404, "{}")
            }
        },
    ) { service, requests ->
        val snapshot = assertNotNull(
            service.load(
                binding = binding("github"),
                accounts = accounts("github"),
                remoteUrl = "https://github.com/octocat/repo.git",
                currentBranch = "feature/x",
            ).valueOrNull(),
        )
        val before = requests.size

        val result = service.refreshStatus(
            snapshot = snapshot,
            binding = binding("github", active = false),
            accounts = accounts("github"),
            number = 7,
        )

        assertEquals(ForgeErrorKind.Forbidden, result.errorOrNull()?.kind)
        assertEquals(before, requests.size)
    }

    private fun withService(
        token: String? = TOKEN,
        responder: (ForgeHttpRequest) -> ForgeHttpResponse,
        block: suspend (ForgeContributionService, MutableList<ForgeHttpRequest>) -> Unit,
    ) = runBlocking {
        val requests = mutableListOf<ForgeHttpRequest>()
        val transport = object : ForgeTransport {
            override suspend fun send(request: ForgeHttpRequest): ForgeHttpResponse {
                requests += request
                return responder(request)
            }
        }
        val api = ForgeApiClient(
            transport = transport,
            cache = ForgeCache(ttlMs = 60_000, now = { NOW }),
            rateLimiter = ForgeRateLimiter(now = { NOW }),
            now = { NOW },
        )
        val service = ForgeContributionService(api, tokenFor = { token })
        try {
            block(service, requests)
        } finally {
            service.close()
        }
    }

    private fun accounts(providerId: String) = ForgeAccounts(
        connections = listOf(connection(providerId)),
        activeByProvider = mapOf(providerId to CONNECTION_ID),
    )

    private fun connection(providerId: String): ForgeConnection {
        val gitlab = providerId == "gitlab"
        return ForgeConnection(
            id = CONNECTION_ID,
            providerId = providerId,
            host = if (gitlab) "gitlab.com" else "github.com",
            account = if (gitlab) "alice" else "octocat",
            credentialKey = "$providerId/host/$CONNECTION_ID",
            enabled = true,
            state = ForgeConnectionState.Verified,
        )
    }

    private fun binding(providerId: String, active: Boolean = true) = RepoAdapterBinding(
        id = "binding",
        connectionId = CONNECTION_ID,
        remote = "origin",
        active = active,
        mode = AdapterMode.Selected,
        capabilities = setOf(
            ForgeCapability.Identity,
            ForgeCapability.RepositoryMetadata,
            ForgeCapability.Permissions,
            ForgeCapability.ContributionState,
            ForgeCapability.PullRequestLookup,
            ForgeCapability.PullRequestCreate,
        ),
    )

    private fun response(status: Int, body: String) =
        ForgeHttpResponse(status = status, body = body)

    private companion object {
        const val NOW = 1_000_000L
        const val CONNECTION_ID = "c1"
        const val TOKEN = "ghp_123456789012345678901234567890123456"

        val IDENTITY = """{"id":42,"login":"octocat"}"""

        val GITLAB_IDENTITY = """{"id":42,"username":"alice"}"""

        val OWN_REPOSITORY = """
            {
              "id": 10,
              "name": "repo",
              "owner": {"login": "octocat"},
              "html_url": "https://github.com/octocat/repo",
              "default_branch": "main",
              "private": false,
              "fork": false,
              "permissions": {"push": true}
            }
        """.trimIndent()

        val READ_ONLY_REPOSITORY = """
            {
              "id": 11,
              "name": "repo",
              "owner": {"login": "upstream"},
              "html_url": "https://github.com/upstream/repo",
              "default_branch": "main",
              "private": false,
              "fork": false,
              "permissions": {"push": false}
            }
        """.trimIndent()

        val FORK_REPOSITORY = """
            {
              "id": 12,
              "name": "repo",
              "owner": {"login": "octocat"},
              "html_url": "https://github.com/octocat/repo",
              "default_branch": "main",
              "private": false,
              "fork": true,
              "permissions": {"push": true},
              "source": {
                "name": "repo",
                "owner": {"login": "upstream"},
                "html_url": "https://github.com/upstream/repo",
                "default_branch": "main",
                "permissions": {"push": false}
              }
            }
        """.trimIndent()

                val PULL_REQUEST = """{
            "number": 7,
            "title": "Add feature",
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
        }""".trimIndent()

        val PULL_REQUEST_STATUS = """{
            "number": 7,
            "state": "open",
            "draft": false,
            "merged_at": null,
            "mergeable": true,
            "mergeable_state": "clean",
            "head": {"sha": "abc123"},
            "base": {"ref": "main"}
        }""".trimIndent()

        val GITLAB_FORK_PROJECT = """{
            "id": 201,
            "path_with_namespace": "alice/repo",
            "web_url": "https://gitlab.com/alice/repo",
            "default_branch": "main",
            "visibility": "public",
            "permissions": {"project_access": {"access_level": 30}},
            "forked_from_project": {
                "id": 55,
                "path_with_namespace": "upstream/repo",
                "web_url": "https://gitlab.com/upstream/repo",
                "default_branch": "main"
            }
        }""".trimIndent()

        val GITLAB_MR_STATUS = """{
            "iid": 7,
            "state": "opened",
            "draft": false,
            "detailed_merge_status": "mergeable",
            "has_conflicts": false,
            "merge_status": "can_be_merged",
            "head_pipeline": {"status": "success"}
        }""".trimIndent()

        val NESTED_PROJECT = """
            {
              "id": 101,
              "path_with_namespace": "group/sub/repo",
              "web_url": "https://gitlab.com/group/sub/repo",
              "default_branch": "main",
              "visibility": "private",
              "permissions": {"project_access": {"access_level": 30}},
              "forked_from_project": null
            }
        """.trimIndent()
    }
}
