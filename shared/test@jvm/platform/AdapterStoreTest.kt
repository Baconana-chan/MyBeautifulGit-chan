package org.baconana.mybeautifulgit_chan.platform

import org.baconana.mybeautifulgit_chan.domain.PushForce
import org.baconana.mybeautifulgit_chan.domain.forge.AdapterMode
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeCapability
import org.baconana.mybeautifulgit_chan.domain.forge.PublishTarget
import org.baconana.mybeautifulgit_chan.domain.forge.RepoAdapterBinding
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AdapterStoreTest {

    @Test
    fun `bindings and publish targets survive a round trip`() {
        withStore { store ->
            val settings = AdapterSettings(
                bindings = listOf(
                    RepoAdapterBinding(
                        id = "b1",
                        connectionId = "c1",
                        remote = "origin",
                        remoteIdentity = "github.com/team/repo",
                        active = true,
                        mode = AdapterMode.Selected,
                        capabilities = setOf(
                            ForgeCapability.Identity,
                            ForgeCapability.RepositoryMetadata,
                            ForgeCapability.PullRequestCreate,
                        ),
                        confirmedCapabilities = setOf(ForgeCapability.PullRequestCreate),
                    ),
                ),
                publishTargets = listOf(
                    PublishTarget("t1", "origin", "main", primary = true),
                    PublishTarget("t2", "mirror", "release", force = PushForce.Lease, required = false),
                ),
                setUpstream = true,
                publishTimeoutSeconds = 120,
                cacheTtlSeconds = 90,
                prBaseBranch = "develop",
                prDraft = true,
                prTitleTemplate = "Title template",
                prBodyTemplate = "Body template",
            )
            store.save(settings)
            val loaded = store.load()

            assertEquals(settings.bindings, loaded.bindings)
            assertEquals(settings.publishTargets, loaded.publishTargets)
            assertTrue(loaded.bindings.single().active)
            assertTrue(loaded.setUpstream)
            assertEquals(120, loaded.publishTimeoutSeconds)
            assertEquals(90, loaded.cacheTtlSeconds)
            assertEquals("develop", loaded.prBaseBranch)
            assertTrue(loaded.prDraft)
            assertEquals("Title template", loaded.prTitleTemplate)
            assertEquals("Body template", loaded.prBodyTemplate)
        }
    }

    @Test
    fun `several bindings may share one remote and keep a target binding`() {
        withStore { store ->
            store.save(
                AdapterSettings(
                    bindings = listOf(
                        RepoAdapterBinding(id = "b1", connectionId = "c1", remote = "origin"),
                        RepoAdapterBinding(id = "b2", connectionId = "c2", remote = "origin"),
                    ),
                    publishTargets = listOf(
                        PublishTarget(
                            id = "t1",
                            remote = "origin",
                            destinationBranch = "main",
                            primary = true,
                            bindingId = "b2",
                        ),
                    ),
                ),
            )

            val loaded = store.load()
            assertEquals(listOf("b1", "b2"), loaded.bindings.map { it.id })
            assertEquals("origin", loaded.bindings.single { it.id == "b2" }.remote)
            assertEquals("b2", loaded.publishTargets.single().bindingId)
        }
    }

    @Test
    fun `only the first primary target is kept`() {
        withStore { store ->
            store.save(
                AdapterSettings(
                    publishTargets = listOf(
                        PublishTarget("t1", "origin", "main", primary = true),
                        PublishTarget("t2", "mirror", "main", primary = true),
                    ),
                ),
            )
            val loaded = store.load()
            assertEquals(listOf(true, false), loaded.publishTargets.map { it.primary })
        }
    }

    @Test
    fun `credentials are never persisted`() {
        withStore { store ->
            store.save(
                AdapterSettings(
                    bindings = listOf(
                        RepoAdapterBinding(
                            id = "b1",
                            remote = "origin",
                            remoteIdentity = "https://user:secret@example.com/team/repo",
                        ),
                    ),
                ),
            )
            val text = Files.readString(store.file)
            assertFalse(text.contains("secret"))
            assertFalse(text.contains("https://"))
            assertNull(store.load().bindings.single().remoteIdentity)
        }
    }

    @Test
    fun `an unreadable or future file does not crash the repository`() {
        withStore { store ->
            Files.createDirectories(store.file.parent)
            Files.writeString(store.file, "schema.version=99\ntarget.count=1\ntarget.0.id=t\ntarget.0.remote=origin\n")
            assertTrue(store.load().publishTargets.isEmpty())

            Files.writeString(store.file, "schema.version=\\uZZZZ")
            assertTrue(store.load().publishTargets.isEmpty())
        }
    }

    @Test
    fun `publish and api values are clamped to safe ranges`() {
        withStore { store ->
            store.save(
                AdapterSettings(
                    publishTimeoutSeconds = 1,
                    cacheTtlSeconds = 99_999,
                    prBaseBranch = "bad branch",
                ),
            )
            val loaded = store.load()
            assertEquals(30, loaded.publishTimeoutSeconds)
            assertEquals(3_600, loaded.cacheTtlSeconds)
            assertEquals("", loaded.prBaseBranch)
        }
    }

    @Test
    fun `missing file returns empty settings`() {
        withStore { store ->
            val loaded = store.load()
            assertTrue(loaded.bindings.isEmpty())
            assertTrue(loaded.publishTargets.isEmpty())
            assertFalse(loaded.setUpstream)
        }
    }

    private fun withStore(block: (AdapterStore) -> Unit) {
        val dir = Files.createTempDirectory("git-chan-adapters")
        try {
            block(AdapterStore(dir.resolve("git-chan/adapters.properties")))
        } finally {
            dir.toFile().deleteRecursively()
        }
    }
}
