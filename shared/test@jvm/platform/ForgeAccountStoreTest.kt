package org.baconana.mybeautifulgit_chan.platform

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.baconana.mybeautifulgit_chan.domain.forge.AdapterMode
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeAccounts
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeBindingState
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeCapability
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeConnection
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeConnectionState
import org.baconana.mybeautifulgit_chan.domain.forge.RepoAdapterBinding
import org.baconana.mybeautifulgit_chan.domain.forge.resolveAdapterBinding

class ForgeAccountStoreTest {

    @Test
    fun `connect keeps the token encrypted and out of account metadata`() {
        withStores { store, _, manager, credentialsFile ->
            val connection = manager.connect(
                providerId = "github",
                host = "github.com",
                account = "octocat",
                token = TOKEN,
                displayName = "Octo Cat",
                scopes = listOf("repo", "read:user"),
            )

            assertEquals("c1", connection.id)
            assertEquals("github/github.com/c1", connection.credentialKey)
            assertEquals(ForgeConnectionState.Configured, connection.state)
            assertEquals(TOKEN, manager.tokenFor("c1"))
            assertTrue(manager.hasToken("c1"))

            val metadata = Files.readString(store.file)
            assertFalse(metadata.contains(TOKEN))
            assertFalse(metadata.contains("ghp_"))
            assertTrue(metadata.contains("credentialKey=github/github.com/c1"))

            val encrypted = Files.readString(credentialsFile)
            assertFalse(encrypted.contains(TOKEN))
            assertFalse(encrypted.contains("ghp_"))
        }
    }

    @Test
    fun `removing an account deletes its token and leaves other accounts alone`() {
        withStores { store, _, manager, credentialsFile ->
            manager.connect("github", "github.com", "octocat", TOKEN)
            manager.connect("github", "github.com", "hubot", "token-two")

            assertTrue(manager.remove("c1"))
            assertNull(manager.tokenFor("c1"))
            assertEquals("token-two", manager.tokenFor("c2"))
            assertEquals(listOf("c2"), manager.accounts().connections.map { it.id })
            assertEquals(listOf("c2"), store.load().connections.map { it.id })

            assertTrue(manager.remove("c2"))
            assertFalse(Files.exists(credentialsFile))
            assertTrue(manager.accounts().connections.isEmpty())
        }
    }

    @Test
    fun `the active account is explicit and per provider`() {
        withStores { _, _, manager, _ ->
            manager.connect("github", "github.com", "octocat", TOKEN)
            manager.connect("github", "github.com", "hubot", "token-two")
            manager.connect("gitlab", "gitlab.com", "octocat", "token-three")

            assertNull(manager.accounts().activeFor("github"))
            assertNull(manager.accounts().activeFor("gitlab"))

            manager.setActive("github", "c2")
            assertEquals("c2", manager.accounts().activeFor("github")?.id)
            assertNull(manager.accounts().activeFor("gitlab"))

            manager.setActive("gitlab", "c3")
            assertEquals("c2", manager.accounts().activeFor("github")?.id)
            assertEquals("c3", manager.accounts().activeFor("gitlab")?.id)

            manager.setActive("github", null)
            assertNull(manager.accounts().activeFor("github"))

            assertFailsWith<IllegalArgumentException> {
                manager.setActive("gitlab", "c2")
            }
        }
    }

    @Test
    fun `a globally active account does not activate a repository binding`() {
        withStores { _, _, manager, _ ->
            manager.connect("github", "github.com", "octocat", TOKEN)
            manager.setActive("github", "c1")

            val binding = RepoAdapterBinding(
                id = "b1",
                connectionId = "c1",
                remote = "origin",
                active = false,
                mode = AdapterMode.Selected,
                capabilities = setOf(ForgeCapability.Identity),
            )
            val status = resolveAdapterBinding(
                binding = binding,
                connection = manager.accounts().activeFor("github"),
            )

            assertEquals(ForgeBindingState.Inactive, status.state)
            assertFalse(status.usesProviderApi)
        }
    }

    @Test
    fun `removing a connection keeps repository bindings waiting for re-auth`() {
        withStores { store, _, manager, _ ->
            val connection = manager.connect("github", "github.com", "octocat", TOKEN)
            val adapters = AdapterStore(store.file.parent.resolve("git-chan/adapters.properties"))
            adapters.save(
                AdapterSettings(
                    bindings = listOf(
                        RepoAdapterBinding(
                            id = "b1",
                            connectionId = connection.id,
                            remote = "origin",
                            active = true,
                            mode = AdapterMode.Selected,
                            capabilities = setOf(ForgeCapability.Identity),
                        ),
                    ),
                ),
            )

            manager.remove(connection.id)

            val binding = adapters.load().bindings.single()
            assertEquals("b1", binding.id)
            assertEquals("c1", binding.connectionId)
            assertEquals(
                ForgeBindingState.ConnectionMissing,
                resolveAdapterBinding(binding, manager.accounts().byId("c1")).state,
            )
        }
    }

    @Test
    fun `disabled accounts keep their token until re-enabled`() {
        withStores { _, _, manager, _ ->
            manager.connect("github", "github.com", "octocat", TOKEN)

            val disabled = manager.setEnabled("c1", false)
            assertFalse(disabled!!.enabled)
            assertFalse(manager.accounts().byId("c1")!!.enabled)
            assertEquals(TOKEN, manager.tokenFor("c1"))

            manager.setEnabled("c1", true)
            assertTrue(manager.accounts().byId("c1")!!.enabled)
        }
    }

    @Test
    fun `verification expiry and reauthentication update metadata only`() {
        withStores { _, _, manager, _ ->
            manager.connect("github", "github.com", "octocat", TOKEN)

            val verified = manager.markVerified(
                connectionId = "c1",
                account = "octocat-renamed",
                scopes = listOf("repo", "read:user"),
            )!!
            assertEquals(ForgeConnectionState.Verified, verified.state)
            assertEquals("octocat-renamed", verified.account)
            assertEquals(listOf("repo", "read:user"), verified.scopes)
            assertEquals(1_000L, verified.lastValidatedAt)
            assertEquals(TOKEN, manager.tokenFor("c1"))

            assertEquals(ForgeConnectionState.Expired, manager.markExpired("c1")!!.state)
            assertEquals(ForgeConnectionState.Error, manager.markError("c1")!!.state)

            val renewed = manager.reauthenticate("c1", "new-token")!!
            assertEquals(ForgeConnectionState.Configured, renewed.state)
            assertNull(renewed.lastValidatedAt)
            assertEquals("new-token", manager.tokenFor("c1"))
        }
    }

    @Test
    fun `duplicate unknown and mismatched accounts are rejected`() {
        withStores { _, _, manager, _ ->
            manager.connect("github", "github.com", "octocat", TOKEN)

            assertFailsWith<IllegalArgumentException> {
                manager.connect("github", "github.com", "OctoCat", "other-token")
            }
            assertFailsWith<IllegalArgumentException> {
                manager.connect("unknown", "example.com", "account", TOKEN)
            }
            assertFailsWith<IllegalArgumentException> {
                manager.connect("github", "gitlab.com", "account", TOKEN)
            }
            assertFailsWith<IllegalArgumentException> {
                manager.connect("github", "github.com", "account", " ")
            }
        }
    }

    @Test
    fun `metadata round trips states scopes and the active selection`() {
        withStores { store, _, _, _ ->
            val account = ForgeConnection(
                id = "c1",
                providerId = "github",
                host = "GitHub.com",
                account = "octocat",
                displayName = "Octo Cat",
                credentialKey = "github/github.com/c1",
                enabled = false,
                state = ForgeConnectionState.Verified,
                scopes = listOf("repo", "read:user"),
                lastValidatedAt = 123,
            )
            store.save(
                ForgeAccounts(
                    connections = listOf(account),
                    activeByProvider = mapOf("github" to "c1"),
                ),
            )

            val loaded = store.load()
            assertEquals("github.com", loaded.connections.single().host)
            assertEquals(ForgeConnectionState.Verified, loaded.connections.single().state)
            assertEquals(listOf("repo", "read:user"), loaded.connections.single().scopes)
            assertEquals(123L, loaded.connections.single().lastValidatedAt)
            assertEquals("c1", loaded.activeFor("github")?.id)
        }
    }

    @Test
    fun `future or corrupt metadata does not crash the app`() {
        withStores { store, _, _, _ ->
            Files.createDirectories(store.file.parent)
            Files.writeString(
                store.file,
                "schema.version=99\nconnection.count=1\nconnection.0.id=c1\n" +
                    "connection.0.provider=github\nconnection.0.host=github.com\n" +
                    "connection.0.account=octocat\nconnection.0.credentialKey=github/github.com/c1\n",
            )
            assertTrue(store.load().connections.isEmpty())

            Files.writeString(store.file, "schema.version=\\uZZZZ")
            assertTrue(store.load().connections.isEmpty())
        }
    }

    @Test
    fun `corrupt credential payload reads as signed out`() {
        val dir = Files.createTempDirectory("git-chan-forge-credentials")
        try {
            val file = dir.resolve("forge-credentials.bin")
            val key = dir.resolve("forge-credentials.key")
            val store = ForgeCredentialStore(file, key)
            store.put("github/github.com/c1", TOKEN)
            assertEquals(TOKEN, store.token("github/github.com/c1"))

            Files.writeString(file, "not-base64")
            assertNull(store.token("github/github.com/c1"))
            assertTrue(store.keys().isEmpty())
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `credential entries are isolated by lookup key`() {
        val dir = Files.createTempDirectory("git-chan-forge-credentials")
        try {
            val store = ForgeCredentialStore(
                dir.resolve("forge-credentials.bin"),
                dir.resolve("forge-credentials.key"),
            )
            store.put("github/github.com/c1", "one")
            store.put("gitlab/gitlab.com/c2", "two")

            assertEquals("one", store.token("github/github.com/c1"))
            assertEquals("two", store.token("gitlab/gitlab.com/c2"))
            assertTrue(store.remove("github/github.com/c1"))
            assertNull(store.token("github/github.com/c1"))
            assertEquals("two", store.token("gitlab/gitlab.com/c2"))
            assertFalse(store.remove("missing"))
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    private fun withStores(
        block: (ForgeAccountStore, ForgeCredentialStore, ForgeAccountManager, Path) -> Unit,
    ) {
        val dir = Files.createTempDirectory("git-chan-forge-accounts")
        try {
            val metadata = dir.resolve("forge-connections.properties")
            val credentialsFile = dir.resolve("forge-credentials.bin")
            val keyFile = dir.resolve("forge-credentials.key")
            val store = ForgeAccountStore(metadata)
            val credentials = ForgeCredentialStore(credentialsFile, keyFile)
            var sequence = 0
            val manager = ForgeAccountManager(
                store = store,
                credentials = credentials,
                now = { 1_000L },
                newId = { "c${++sequence}" },
            )
            block(store, credentials, manager, credentialsFile)
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    private companion object {
        const val TOKEN = "ghp_123456789012345678901234567890123456"
    }
}
