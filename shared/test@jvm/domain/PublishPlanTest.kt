package org.baconana.mybeautifulgit_chan.domain.forge

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.baconana.mybeautifulgit_chan.domain.PushForce

class PublishPlanTest {

    @Test
    fun `each target gets its own push with an explicit refspec`() {
        val plan = buildPublishPlan(
            request(
                targets = listOf(
                    target("github", "origin", "main", primary = true),
                    target("gitlab", "gitlab", "release", required = false),
                ),
                setUpstream = true,
            ),
            remotes = listOf("origin", "gitlab", "bitbucket"),
        )

        assertTrue(plan.canRun)
        assertEquals(2, plan.steps.size)
        assertEquals(
            listOf("push", "--porcelain", "--set-upstream", "origin", "main:main"),
            plan.steps[0].args,
        )
        assertEquals(
            listOf("push", "--porcelain", "gitlab", "main:release"),
            plan.steps[1].args,
        )
        assertEquals("origin", plan.primary?.remote)
        assertTrue(plan.steps[1].target.required.not())
    }

    @Test
    fun `tags are an explicit per-target option`() {
        val plan = buildPublishPlan(
            request(
                listOf(
                    target("a", "origin", "main", primary = true).copy(pushTags = true),
                ),
            ),
            remotes = listOf("origin"),
        )
        assertTrue(plan.steps.single().args.contains("--tags"))
    }

    @Test
    fun `upstream is only changed when the caller opts in`() {
        val plan = buildPublishPlan(
            request(listOf(target("a", "origin", "main", primary = true)), setUpstream = false),
            remotes = listOf("origin"),
        )
        assertFalse(plan.steps.single().args.contains("--set-upstream"))
    }

    @Test
    fun `lease is allowed per target but force is refused for multi-target runs`() {
        val lease = buildPublishPlan(
            request(
                listOf(
                    target("a", "origin", "main", force = PushForce.Lease, primary = true),
                    target("b", "mirror", "main"),
                ),
            ),
            remotes = listOf("origin", "mirror"),
        )
        assertTrue(lease.canRun)
        assertTrue(lease.steps.first().args.contains("--force-with-lease"))

        val force = buildPublishPlan(
            request(
                listOf(
                    target("a", "origin", "main", force = PushForce.Force, primary = true),
                    target("b", "mirror", "main"),
                ),
            ),
            remotes = listOf("origin", "mirror"),
        )
        assertFalse(force.canRun)
        assertEquals(
            listOf(PublishIssueCode.ForceNotAllowed),
            force.issues.map { it.code },
        )

        val single = buildPublishPlan(
            request(listOf(target("a", "origin", "main", force = PushForce.Force, primary = true))),
            remotes = listOf("origin"),
        )
        assertTrue(single.canRun)
        assertTrue(single.steps.single().args.contains("--force"))
    }

    @Test
    fun `invalid and duplicate destinations are rejected before any push`() {
        val plan = buildPublishPlan(
            request(
                listOf(
                    target("a", "origin", "main"),
                    target("b", "origin", "main"),
                    target("c", "missing", "main"),
                    target("d", "origin", "bad..branch"),
                ),
            ),
            remotes = listOf("origin"),
        )

        assertFalse(plan.canRun)
        assertEquals(1, plan.steps.size)
        val codes = plan.issues.map { it.code }.toSet()
        assertTrue(PublishIssueCode.DuplicateDestination in codes)
        assertTrue(PublishIssueCode.InvalidRemote in codes)
        assertTrue(PublishIssueCode.InvalidDestination in codes)
    }

    @Test
    fun `no targets and a detached source are reported`() {
        val noTargets = buildPublishPlan(request(emptyList()), remotes = listOf("origin"))
        assertEquals(listOf(PublishIssueCode.NoTargets), noTargets.issues.map { it.code })
        assertFalse(noTargets.canRun)

        val detached = buildPublishPlan(
            PublishRequest(sourceBranch = "", targets = listOf(target("a", "origin", "main"))),
            remotes = listOf("origin"),
        )
        assertFalse(detached.canRun)
        assertTrue(detached.issues.any { it.code == PublishIssueCode.InvalidSourceBranch })
    }

    @Test
    fun `only one primary target is accepted`() {
        val plan = buildPublishPlan(
            request(
                listOf(
                    target("a", "origin", "main", primary = true),
                    target("b", "mirror", "main", primary = true),
                ),
            ),
            remotes = listOf("origin", "mirror"),
        )
        assertTrue(plan.issues.any { it.code == PublishIssueCode.MultiplePrimary })
    }

    @Test
    fun `failed targets can be retried without touching successful ones`() {
        val plan = buildPublishPlan(
            request(
                listOf(
                    target("a", "origin", "main", primary = true),
                    target("b", "mirror", "main"),
                ),
            ),
            remotes = listOf("origin", "mirror"),
        )
        val outcome = PublishOutcome(
            listOf(
                PublishTargetResult(plan.steps[0].target, PublishTargetStatus.Succeeded),
                PublishTargetResult(plan.steps[1].target, PublishTargetStatus.Failed, message = "rejected"),
            ),
        )
        assertFalse(outcome.ok)
        assertEquals(1, outcome.failed.size)

        val retry = plan.retryFailed(outcome.failed.map { it.target.id })
        assertEquals(listOf("b-mirror"), retry.steps.map { it.target.id })

        val merged = outcome.mergeRetry(
            PublishOutcome(
                listOf(PublishTargetResult(plan.steps[1].target, PublishTargetStatus.Succeeded)),
            ),
        )
        assertEquals(2, merged.succeeded.size)
        assertTrue(merged.failed.isEmpty())
    }

    @Test
    fun `required failures fail the run and optional ones do not`() {
        val target = target("a", "origin", "main")
        val failed = PublishTargetResult(target, PublishTargetStatus.Failed, exitCode = 1)
        assertFalse(PublishOutcome(listOf(failed)).ok)
        assertTrue(PublishOutcome(listOf(failed.copy(target = target.copy(required = false)))).ok)
    }

    @Test
    fun `branch validation follows git ref rules`() {
        listOf("main", "feature/x", "release-1.0").forEach {
            assertTrue(validPublishBranchName(it), it)
        }
        listOf("", "-main", "main branch", "a..b", "a:b", "x.lock", "a//b", ".hidden", "a.", "HEAD")
            .forEach {
                assertFalse(validPublishBranchName(it), it)
            }
    }

    @Test
    fun `steps expose the exact refspec that will be pushed`() {
        val plan = buildPublishPlan(
            request(
                listOf(
                    target("a", "origin", "main", primary = true),
                    target("b", "mirror", "release"),
                ),
            ),
            remotes = listOf("origin", "mirror"),
        )
        assertEquals(listOf("main:main", "main:release"), plan.steps.map { it.refspec })
        assertEquals(plan.steps.map { it.refspec }, plan.steps.map { it.args.last() })
    }

    @Test
    fun `a plan needs at least one primary target`() {
        val missing = buildPublishPlan(
            request(
                listOf(
                    target("a", "origin", "main"),
                    target("b", "mirror", "main"),
                ),
            ),
            remotes = listOf("origin", "mirror"),
        )
        assertFalse(missing.canRun)
        assertEquals(listOf(PublishIssueCode.MissingPrimary), missing.issues.map { it.code })

        val present = buildPublishPlan(
            request(
                listOf(
                    target("a", "origin", "main", primary = true),
                    target("b", "mirror", "main"),
                ),
            ),
            remotes = listOf("origin", "mirror"),
        )
        assertTrue(present.canRun)
        assertEquals("origin", present.primary?.remote)
    }

    @Test
    fun `preview keeps actionable errors and drops hints shown elsewhere`() {
        val plan = buildPublishPlan(
            PublishRequest(
                sourceBranch = "",
                targets = listOf(
                    target("a", "missing", "main", primary = true),
                    target("b", "origin", "bad..branch"),
                ),
            ),
            remotes = listOf("origin"),
        )

        assertTrue(plan.issues.any { it.code == PublishIssueCode.InvalidSourceBranch })
        assertEquals(
            setOf(PublishIssueCode.InvalidRemote, PublishIssueCode.InvalidDestination),
            plan.previewIssues.map { it.code }.toSet(),
        )

        val empty = buildPublishPlan(request(emptyList()), remotes = listOf("origin"))
        assertTrue(empty.issues.any { it.code == PublishIssueCode.NoTargets })
        assertTrue(empty.previewIssues.isEmpty())
    }

    @Test
    fun `a target binding must exist and belong to the same remote`() {
        val bindings = listOf(
            RepoAdapterBinding(id = "b1", connectionId = "c1", remote = "origin"),
            RepoAdapterBinding(id = "b2", connectionId = "c2", remote = "mirror"),
        )
        val base = target("a", "origin", "main", primary = true)

        val selected = buildPublishPlan(
            request(listOf(base.copy(bindingId = "b1"))),
            remotes = listOf("origin", "mirror"),
            bindings = bindings,
        )
        assertTrue(selected.canRun)
        assertEquals("b1", selected.steps.single().target.bindingId)

        val wrongRemote = buildPublishPlan(
            request(listOf(base.copy(bindingId = "b2"))),
            remotes = listOf("origin", "mirror"),
            bindings = bindings,
        )
        assertFalse(wrongRemote.canRun)
        assertEquals(
            listOf(PublishIssueCode.InvalidBinding),
            wrongRemote.issues.map { it.code },
        )

        val missing = buildPublishPlan(
            request(listOf(base.copy(bindingId = "missing"))),
            remotes = listOf("origin"),
            bindings = bindings,
        )
        assertFalse(missing.canRun)
        assertEquals("missing", missing.issues.single { it.code == PublishIssueCode.InvalidBinding }.detail)
    }

    @Test
    fun `a duplicate remote and destination pair names the pair`() {
        val plan = buildPublishPlan(
            request(
                listOf(
                    target("a", "origin", "main", primary = true),
                    target("b", "origin", " main "),
                ),
            ),
            remotes = listOf("origin"),
        )

        assertFalse(plan.canRun)
        assertEquals(1, plan.steps.size)
        val issue = plan.issues.single { it.code == PublishIssueCode.DuplicateDestination }
        assertEquals("origin:main", issue.detail)
    }

    private fun request(
        targets: List<PublishTarget>,
        setUpstream: Boolean = false,
    ) = PublishRequest(
        sourceBranch = "main",
        targets = targets,
        setUpstream = setUpstream,
    )

    private fun target(
        id: String,
        remote: String,
        destination: String,
        force: PushForce = PushForce.None,
        required: Boolean = true,
        primary: Boolean = false,
    ) = PublishTarget(
        id = "$id-mirror",
        remote = remote,
        destinationBranch = destination,
        force = force,
        required = required,
        primary = primary,
    )
}
