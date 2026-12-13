package org.baconana.mybeautifulgit_chan.platform

import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.baconana.mybeautifulgit_chan.domain.forge.RepoAdapterBinding

class AccountUsageTest {
    @Test
    fun `groups repositories by connection and skips the current one`() {
        val base = Files.createTempDirectory("git-chan-account-usage").toFile()
        try {
            val one = File(base, "one").apply { mkdirs() }
            val two = File(base, "two").apply { mkdirs() }
            val three = File(base, "three").apply { mkdirs() }
            save(
                one,
                binding("b1", "c1", active = true),
                binding("b2", "c2"),
            )
            save(
                two,
                binding("b3", "c1", active = true),
                binding("b4", "c1", active = false),
            )
            save(three, binding("b5", "c2", active = true))

            val all = AccountUsage.scan(listOf(one.path, two.path, three.path, two.path))
            assertEquals(listOf("one", "two"), all.getValue("c1").map { it.name })
            assertEquals(1, all.getValue("c1")[0].bindingCount)
            assertEquals(2, all.getValue("c1")[1].bindingCount)
            assertEquals(1, all.getValue("c1")[1].activeBindings)
            assertEquals(listOf("one", "three"), all.getValue("c2").map { it.name })

            val withoutCurrent = AccountUsage.scan(
                listOf(one.path, two.path, three.path),
                excludeRoot = one.path,
            )
            assertEquals(listOf("two"), withoutCurrent.getValue("c1").map { it.name })
            assertEquals(listOf("three"), withoutCurrent.getValue("c2").map { it.name })
            assertNull(withoutCurrent["unknown"])
            assertTrue(withoutCurrent.getValue("c1").single().path.endsWith("two"))
        } finally {
            base.deleteRecursively()
        }
    }

    @Test
    fun `reads bindings from a linked worktree common directory`() {
        val base = Files.createTempDirectory("git-chan-account-worktree").toFile()
        try {
            val main = File(base, "main").apply { mkdirs() }
            val common = File(main, ".git").apply { mkdirs() }
            val worktreeGit = File(common, "worktrees/wt").apply { mkdirs() }
            File(worktreeGit, "commondir").writeText("../..\n")
            val worktree = File(base, "wt").apply { mkdirs() }
            File(worktree, ".git").writeText("gitdir: ${worktreeGit.path}\n")
            AdapterStore.forRepository(common.path).save(
                AdapterSettings(bindings = listOf(binding("b1", "c1", active = true))),
            )

            val usage = AccountUsage.scan(listOf(worktree.path))
            assertEquals(listOf("wt"), usage.getValue("c1").map { it.name })
        } finally {
            base.deleteRecursively()
        }
    }

    private fun save(root: File, vararg bindings: RepoAdapterBinding) {
        AdapterStore.forRepository(File(root, ".git").path).save(
            AdapterSettings(bindings = bindings.toList()),
        )
    }

    private fun binding(
        id: String,
        connectionId: String,
        active: Boolean = false,
    ) = RepoAdapterBinding(
        id = id,
        connectionId = connectionId,
        remote = "origin",
        active = active,
    )
}
