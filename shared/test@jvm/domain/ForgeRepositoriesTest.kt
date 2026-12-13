package org.baconana.mybeautifulgit_chan.domain.forge

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import org.baconana.mybeautifulgit_chan.domain.parseRemoteUrl

class ForgeRepositoriesTest {

    @Test
    fun `only exact github and gitlab hosts resolve to a provider repository`() {
        val github = parseRemoteUrl("https://github.com/team/repo.git")
        val gitlab = parseRemoteUrl("git@gitlab.com:group/sub/repo.git")

        assertEquals("team/repo", assertNotNull(ForgeRepositoryRef.fromRemote(github)).fullName)
        assertNull(ForgeRepositoryRef.fromGitLabRemote(github))
        assertEquals(
            "group/sub/repo",
            assertNotNull(ForgeRepositoryRef.fromGitLabRemote(gitlab)).fullName,
        )
        assertNull(ForgeRepositoryRef.fromRemote(gitlab))
    }

    @Test
    fun `a custom host stays level 1 and never becomes a provider repository`() {
        val custom = parseRemoteUrl("https://git.example.com/team/repo.git")
        val selfHosted = parseRemoteUrl("git@ghe.example.com:team/repo.git")

        assertNull(ForgeRepositoryRef.fromRemote(custom))
        assertNull(ForgeRepositoryRef.fromGitLabRemote(custom))
        assertNull(ForgeRepositoryRef.fromRemote(selfHosted))
        assertNull(ForgeRepositoryRef.fromGitLabRemote(selfHosted))
    }

    @Test
    fun `invalid namespace segments are rejected`() {
        assertNull(ForgeRepositoryRef.takeIfValid("..", "repo"))
        assertNull(ForgeRepositoryRef.takeIfValid("team/repo", "repo"))
        assertNull(ForgeRepositoryRef.takeIfValidNamespace("group/../repo", "project"))
        assertNull(ForgeRepositoryRef.takeIfValidNamespace("group//sub", "project"))
        assertNotNull(ForgeRepositoryRef.takeIfValidNamespace("group/sub", "project"))
    }
}
