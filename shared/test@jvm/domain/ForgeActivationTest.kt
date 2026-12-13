package org.baconana.mybeautifulgit_chan.domain.forge

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ForgeActivationTest {

    @Test
    fun `a connected account without a repository binding is never active`() {
        val accounts = ForgeAccounts(
            connections = listOf(connection()),
            activeByProvider = mapOf("github" to "c1"),
        )

        assertEquals("c1", accounts.activeFor("github")?.id)
        assertTrue(resolveActiveBindings(accounts, emptyList()).isEmpty())

        val disabledBinding = binding(active = false)
        val status = accounts.resolveBinding(disabledBinding)
        assertEquals(ForgeBindingState.Inactive, status.state)
        assertEquals(ForgeBindingIssue.BindingDisabled, status.issue)
        assertFalse(status.usesProviderApi)
    }

    @Test
    fun `an explicitly enabled binding becomes active`() {
        val accounts = ForgeAccounts(listOf(connection()))
        val status = accounts.resolveBinding(
            binding(
                active = true,
                mode = AdapterMode.Selected,
                capabilities = setOf(ForgeCapability.Identity),
            ),
        )

        assertEquals(ForgeBindingState.Active, status.state)
        assertEquals(ForgeBindingIssue.None, status.issue)
        assertTrue(status.usesProviderApi)
        assertEquals(
            setOf(ForgeCapability.Identity),
            status.capabilities,
        )
    }

    @Test
    fun `push-only stays push-only even with an active binding and connection`() {
        val accounts = ForgeAccounts(listOf(connection()))
        val status = accounts.resolveBinding(
            binding(active = true, mode = AdapterMode.PushOnly),
        )

        assertEquals(ForgeBindingState.PushOnly, status.state)
        assertEquals(ForgeBindingIssue.PushOnly, status.issue)
        assertTrue(status.capabilities.isEmpty())
        assertFalse(status.usesProviderApi)
    }

    @Test
    fun `selected capabilities include their dependencies`() {
        val accounts = ForgeAccounts(listOf(connection()))
        val status = accounts.resolveBinding(
            binding(
                active = true,
                mode = AdapterMode.Selected,
                capabilities = setOf(ForgeCapability.PullRequestCreate),
            ),
        )

        assertTrue(ForgeCapability.Identity in status.capabilities)
        assertTrue(ForgeCapability.RepositoryMetadata in status.capabilities)
        assertTrue(ForgeCapability.PullRequestLookup in status.capabilities)
        assertTrue(ForgeCapability.PullRequestCreate in status.capabilities)
        assertTrue(status.usesProviderApi)
    }

    @Test
    fun `full mode leaves dangerous capabilities pending until confirmed`() {
        val accounts = ForgeAccounts(listOf(connection()))
        val full = binding(active = true, mode = AdapterMode.Full)
        val status = accounts.resolveBinding(full)

        assertEquals(
            ForgeCapability.entries.toSet() - ForgeCapability.PullRequestCreate,
            status.capabilities,
        )
        assertEquals(setOf(ForgeCapability.PullRequestCreate), status.pendingConfirmation)
        assertTrue(status.usesProviderApi)

        val confirmed = accounts.resolveBinding(
            full.copy(confirmedCapabilities = setOf(ForgeCapability.PullRequestCreate)),
        )
        assertEquals(ForgeCapability.entries.toSet(), confirmed.capabilities)
        assertTrue(confirmed.pendingConfirmation.isEmpty())
    }

    @Test
    fun `selected mode without a usable capability is not active`() {
        val accounts = ForgeAccounts(listOf(connection()))
        val status = accounts.resolveBinding(
            binding(active = true, mode = AdapterMode.Selected, capabilities = emptySet()),
        )

        assertEquals(ForgeBindingState.NoCapabilities, status.state)
        assertEquals(ForgeBindingIssue.NoCapabilities, status.issue)
        assertFalse(status.usesProviderApi)
    }

    @Test
    fun `disabled expired and errored connections block api access`() {
        val accounts = ForgeAccounts(
            listOf(
                connection(id = "disabled", enabled = false),
                connection(id = "expired", state = ForgeConnectionState.Expired),
                connection(id = "error", state = ForgeConnectionState.Error),
            ),
        )

        val disabled = accounts.resolveBinding(binding(connectionId = "disabled", active = true))
        assertEquals(ForgeBindingState.ConnectionDisabled, disabled.state)
        assertEquals(ForgeBindingIssue.ConnectionDisabled, disabled.issue)

        val expired = accounts.resolveBinding(binding(connectionId = "expired", active = true))
        assertEquals(ForgeBindingState.ConnectionExpired, expired.state)
        assertEquals(ForgeBindingIssue.ConnectionExpired, expired.issue)

        val error = accounts.resolveBinding(binding(connectionId = "error", active = true))
        assertEquals(ForgeBindingState.ConnectionError, error.state)
        assertEquals(ForgeBindingIssue.ConnectionError, error.issue)

        assertFalse(disabled.usesProviderApi)
        assertFalse(expired.usesProviderApi)
        assertFalse(error.usesProviderApi)
    }

    @Test
    fun `missing and unknown connections are reported instead of guessed`() {
        val accounts = ForgeAccounts(listOf(connection(id = "known")))
        val missing = accounts.resolveBinding(binding(connectionId = null, active = true))
        assertEquals(ForgeBindingState.ConnectionMissing, missing.state)
        assertEquals(ForgeBindingIssue.MissingConnection, missing.issue)

        val unknown = accounts.resolveBinding(
            RepoAdapterBinding(
                id = "b1",
                connectionId = "deleted",
                remote = "origin",
                active = true,
                mode = AdapterMode.Selected,
                capabilities = setOf(ForgeCapability.Identity),
            ),
        )
        assertEquals(ForgeBindingState.ConnectionMissing, unknown.state)

        val futureProvider = accounts.copy(
            connections = accounts.connections + connection(id = "future", providerId = "bitbucket"),
        )
        val unknownProvider = futureProvider.resolveBinding(
            binding(connectionId = "future", active = true),
        )
        assertEquals(ForgeBindingState.ProviderUnknown, unknownProvider.state)
        assertEquals(ForgeBindingIssue.UnknownProvider, unknownProvider.issue)
    }

    @Test
    fun `only api-capable bindings survive the active filter`() {
        val accounts = ForgeAccounts(listOf(connection()))
        val refresh = binding(
            id = "pull",
            active = true,
            mode = AdapterMode.Selected,
            capabilities = setOf(ForgeCapability.PullRequestLookup),
        )
        val push = binding(
            id = "push",
            active = true,
            mode = AdapterMode.PushOnly,
            capabilities = setOf(ForgeCapability.Identity),
        )
        val off = binding(
            id = "off",
            active = false,
            mode = AdapterMode.Full,
        )

        val active = resolveActiveBindings(accounts, listOf(refresh, push, off))
        assertEquals(listOf("pull"), active.map { it.binding.id })
    }

    @Test
    fun `a changed remote blocks api until the identity is confirmed`() {
        val accounts = ForgeAccounts(listOf(connection()))
        val saved = binding(
            active = true,
            mode = AdapterMode.Selected,
            capabilities = setOf(ForgeCapability.Identity),
            remoteIdentity = "github.com/team/repo",
        )

        assertEquals(ForgeRemoteState.Matches, saved.remoteState("https://github.com/team/repo.git"))
        assertEquals(ForgeRemoteState.Matches, saved.remoteState("git@github.com:team/repo.git"))
        assertEquals(ForgeRemoteState.Missing, saved.remoteState(null))

        val changedUrl = "https://github.com/team/other.git"
        val changed = accounts.resolveBinding(saved, remoteState = saved.remoteState(changedUrl))
        assertEquals(ForgeBindingState.RemoteChanged, changed.state)
        assertEquals(ForgeBindingIssue.RemoteChanged, changed.issue)
        assertFalse(changed.usesProviderApi)

        val confirmedBinding = saved.copy(remoteIdentity = "github.com/team/other")
        val confirmed = accounts.resolveBinding(
            confirmedBinding,
            remoteState = confirmedBinding.remoteState(changedUrl),
        )
        assertEquals(ForgeBindingState.Active, confirmed.state)
        assertTrue(confirmed.usesProviderApi)
    }

    @Test
    fun `a missing remote blocks api and a legacy binding is allowed once`() {
        val accounts = ForgeAccounts(listOf(connection()))
        val saved = binding(
            active = true,
            mode = AdapterMode.Selected,
            capabilities = setOf(ForgeCapability.Identity),
            remoteIdentity = "github.com/team/repo",
        )
        val missing = accounts.resolveBinding(saved, remoteState = saved.remoteState(null))
        assertEquals(ForgeBindingState.RemoteMissing, missing.state)
        assertEquals(ForgeBindingIssue.RemoteMissing, missing.issue)
        assertFalse(missing.usesProviderApi)

        val legacy = saved.copy(remoteIdentity = null)
        val url = "https://github.com/team/repo.git"
        assertEquals(ForgeRemoteState.Unknown, legacy.remoteState(url))
        assertTrue(accounts.resolveBinding(legacy, remoteState = legacy.remoteState(url)).usesProviderApi)
    }

    @Test
    fun `an expired connection is not usable even through the binding helper`() {
        val expired = connection(state = ForgeConnectionState.Expired)
        assertFalse(binding(active = true).usesProviderApi(expired))
        assertFalse(binding(active = true).usesProviderApi(connection(enabled = false)))
        assertFalse(binding(active = true).usesProviderApi(connection(state = ForgeConnectionState.Error)))
        assertTrue(binding(active = true).usesProviderApi(connection()))
    }

    @Test
    fun `active account selection is per provider and never implicit`() {
        val accounts = ForgeAccounts(
            connections = listOf(
                connection(id = "github-1", providerId = "github"),
                connection(id = "github-2", providerId = "github"),
                connection(id = "gitlab-1", providerId = "gitlab", host = "gitlab.com"),
            ),
        )

        assertNull(accounts.activeFor("github"))
        val selected = accounts.copy(activeByProvider = mapOf("github" to "github-2"))
        assertEquals("github-2", selected.activeFor("github")?.id)
        assertNull(selected.activeFor("gitlab"))
        assertNull(selected.activeFor("bitbucket"))
    }

    @Test
    fun `a new binding for a known host starts with the provider default`() {
        val accounts = ForgeAccounts(
            connections = listOf(
                connection(id = "github-1"),
                connection(id = "github-2"),
                connection(id = "gitlab-1", providerId = "gitlab", host = "gitlab.com"),
            ),
            activeByProvider = mapOf("github" to "github-2", "gitlab" to "gitlab-1"),
        )

        assertEquals("github-2", accounts.defaultForRemote("https://github.com/team/repo.git")?.id)
        assertEquals("gitlab-1", accounts.defaultForRemote("git@gitlab.com:team/repo.git")?.id)
        assertNull(accounts.defaultForRemote("https://example.com/team/repo.git"))
        assertNull(accounts.defaultForRemote(null))
    }

    @Test
    fun `a provider default on another host never leaks into a binding`() {
        val accounts = ForgeAccounts(
            connections = listOf(connection(id = "github-1", host = "ghe.example.com")),
            activeByProvider = mapOf("github" to "github-1"),
        )

        assertNull(accounts.defaultForRemote("https://github.com/team/repo.git"))
    }

    @Test
    fun `a provider default fills an existing push-only binding without changing it`() {
        val account = connection(id = "github-1")
        val push = binding(id = "push", connectionId = null, active = true, mode = AdapterMode.PushOnly)
        val selected = binding(id = "selected", connectionId = null, mode = AdapterMode.Selected)
        val chosen = binding(id = "chosen", connectionId = "other", mode = AdapterMode.PushOnly)

        val adopted = push.adoptProviderDefault(account, "https://github.com/team/repo.git")
        assertEquals("github-1", adopted.connectionId)
        assertEquals(AdapterMode.PushOnly, adopted.mode)
        assertTrue(adopted.active)

        assertNull(selected.adoptProviderDefault(account, "https://github.com/team/repo.git").connectionId)
        assertEquals(
            "other",
            chosen.adoptProviderDefault(account, "https://github.com/team/repo.git").connectionId,
        )
        assertNull(push.adoptProviderDefault(account, null).connectionId)
        assertNull(push.adoptProviderDefault(account, "https://example.com/team/repo.git").connectionId)

        val otherHost = connection(id = "ghe", host = "ghe.example.com")
        assertNull(push.adoptProviderDefault(otherHost, "https://github.com/team/repo.git").connectionId)
    }

    private fun connection(
        id: String = "c1",
        providerId: String = "github",
        host: String = "github.com",
        enabled: Boolean = true,
        state: ForgeConnectionState = ForgeConnectionState.Verified,
    ) = ForgeConnection(
        id = id,
        providerId = providerId,
        host = host,
        account = "octocat",
        credentialKey = "$providerId/$host/$id",
        enabled = enabled,
        state = state,
    )

    private fun binding(
        id: String = "b1",
        connectionId: String? = "c1",
        active: Boolean = false,
        mode: AdapterMode = AdapterMode.Full,
        capabilities: Set<ForgeCapability> = emptySet(),
        remoteIdentity: String? = null,
    ): RepoAdapterBinding =
        RepoAdapterBinding(
            id = id,
            connectionId = connectionId,
            remote = "origin",
            remoteIdentity = remoteIdentity,
            active = active,
            mode = mode,
            capabilities = capabilities,
        )
}
