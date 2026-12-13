package org.baconana.mybeautifulgit_chan.domain.forge

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ForgeCapabilityTest {

    @Test
    fun `push-only enables nothing`() {
        assertEquals(
            emptySet(),
            resolveAdapterCapabilities(
                AdapterMode.PushOnly,
                selected = setOf(ForgeCapability.Permissions),
                supported = ForgeCapability.entries.toSet(),
            ),
        )
    }

    @Test
    fun `full enables every supported capability`() {
        val supported = setOf(
            ForgeCapability.Identity,
            ForgeCapability.RepositoryMetadata,
            ForgeCapability.Permissions,
        )
        assertEquals(
            supported,
            resolveAdapterCapabilities(AdapterMode.Full, emptySet(), supported),
        )
    }

    @Test
    fun `selected expands dependencies and drops unsupported chains`() {
        val supported = ForgeCapability.entries.toSet() - ForgeCapability.Checks
        val resolved = resolveAdapterCapabilities(
            AdapterMode.Selected,
            selected = setOf(ForgeCapability.PullRequestCreate, ForgeCapability.Checks),
            supported = supported,
        )
        assertTrue(ForgeCapability.Identity in resolved)
        assertTrue(ForgeCapability.RepositoryMetadata in resolved)
        assertTrue(ForgeCapability.PullRequestLookup in resolved)
        assertTrue(ForgeCapability.PullRequestCreate in resolved)
        assertFalse(ForgeCapability.Checks in resolved)

        assertEquals(
            setOf(ForgeCapability.Checks),
            unavailableCapabilities(AdapterMode.Selected, setOf(ForgeCapability.Checks), supported),
        )
    }

    @Test
    fun `plan shows unsupported capabilities as disabled rows with a reason`() {
        val supported = ForgeCapability.entries.toSet() - ForgeCapability.Checks
        val plan = planAdapterBinding(
            mode = AdapterMode.Selected,
            selected = setOf(ForgeCapability.Checks),
            supported = supported,
        )

        val checks = plan.entry(ForgeCapability.Checks)
        assertFalse(checks.enabled)
        assertEquals(ForgeCapabilityBlock.Unsupported, checks.blocked)
        assertTrue(plan.capabilities.isEmpty())
        // Every capability stays visible, including the unsupported one.
        assertEquals(ForgeCapability.entries.toSet(), plan.entries.map { it.capability }.toSet())
    }

    @Test
    fun `plan marks a capability with an unsupported dependency separately`() {
        val supported = setOf(ForgeCapability.Checks)
        val plan = planAdapterBinding(
            mode = AdapterMode.Selected,
            selected = setOf(ForgeCapability.Checks),
            supported = supported,
        )

        assertEquals(ForgeCapabilityBlock.Dependency, plan.entry(ForgeCapability.Checks).blocked)
        assertEquals(ForgeCapabilityBlock.Unsupported, plan.entry(ForgeCapability.Identity).blocked)
        assertTrue(plan.entries.none { it.enabled })
    }

    @Test
    fun `full mode keeps dangerous capabilities pending until confirmed`() {
        val supported = ForgeCapability.entries.toSet()
        val pending = planAdapterBinding(AdapterMode.Full, emptySet(), supported)

        assertTrue(ForgeCapability.PullRequestCreate in pending.pendingConfirmation)
        assertFalse(ForgeCapability.PullRequestCreate in pending.capabilities)
        assertEquals(
            ForgeCapabilityBlock.NeedsConfirmation,
            pending.entry(ForgeCapability.PullRequestCreate).blocked,
        )
        assertEquals(ForgeCapabilityBlock.None, pending.entry(ForgeCapability.Identity).blocked)

        val confirmed = planAdapterBinding(
            AdapterMode.Full,
            emptySet(),
            supported,
            confirmed = setOf(ForgeCapability.PullRequestCreate),
        )
        assertTrue(ForgeCapability.PullRequestCreate in confirmed.capabilities)
        assertTrue(confirmed.pendingConfirmation.isEmpty())
    }

    @Test
    fun `selected mode treats an explicit dangerous selection as consent`() {
        val plan = planAdapterBinding(
            AdapterMode.Selected,
            selected = setOf(ForgeCapability.PullRequestCreate),
            supported = ForgeCapability.entries.toSet(),
        )

        assertTrue(ForgeCapability.PullRequestCreate in plan.capabilities)
        assertTrue(plan.pendingConfirmation.isEmpty())
    }

    @Test
    fun `push-only disables every capability row`() {
        val plan = planAdapterBinding(
            AdapterMode.PushOnly,
            selected = setOf(ForgeCapability.Identity),
            supported = ForgeCapability.entries.toSet(),
        )

        assertTrue(plan.capabilities.isEmpty())
        assertTrue(plan.entries.all { !it.enabled })
        assertEquals(
            ForgeCapabilityBlock.PushOnly,
            plan.entry(ForgeCapability.Identity).blocked,
        )
    }

    @Test
    fun `providers are resolved by exact host only`() {
        assertEquals("github", ForgeProviders.byHost("github.com")?.id)
        assertEquals("github", ForgeProviders.byHost("GitHub.com")?.id)
        assertEquals("gitlab", ForgeProviders.byHost("gitlab.com")?.id)
        assertEquals(null, ForgeProviders.byHost("gitlab.example.com"))
        assertEquals(null, ForgeProviders.byHost("github.com.evil.example"))
        assertEquals(null, ForgeProviders.byHost(null))
    }

    @Test
    fun `a binding needs an enabled connection to use the provider api`() {
        val connection = ForgeConnection(
            id = "c1",
            providerId = "github",
            host = "github.com",
            account = "octocat",
            credentialKey = "github/github.com/c1",
        )
        val binding = RepoAdapterBinding(
            id = "b1",
            connectionId = "c1",
            remote = "origin",
            active = true,
            mode = AdapterMode.Selected,
            capabilities = setOf(ForgeCapability.Identity),
        )
        assertTrue(binding.usesProviderApi(connection))
        assertFalse(binding.usesProviderApi(connection.copy(enabled = false)))
        assertFalse(binding.copy(active = false).usesProviderApi(connection))
        assertFalse(binding.copy(mode = AdapterMode.PushOnly).usesProviderApi(connection))
        assertFalse(binding.usesProviderApi(null))
    }
}
