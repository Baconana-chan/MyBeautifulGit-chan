package org.baconana.mybeautifulgit_chan.app

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import org.baconana.mybeautifulgit_chan.domain.PushForce
import org.baconana.mybeautifulgit_chan.domain.RefKind
import org.baconana.mybeautifulgit_chan.domain.forge.AdapterMode
import org.baconana.mybeautifulgit_chan.domain.forge.PublishOutcome
import org.baconana.mybeautifulgit_chan.domain.forge.PublishRequest
import org.baconana.mybeautifulgit_chan.domain.forge.PublishTarget
import org.baconana.mybeautifulgit_chan.domain.forge.RepoAdapterBinding
import org.baconana.mybeautifulgit_chan.domain.forge.PublishTargetCheck
import org.baconana.mybeautifulgit_chan.domain.forge.PublishTargetStatus
import org.baconana.mybeautifulgit_chan.domain.forge.buildPublishPlan
import org.baconana.mybeautifulgit_chan.domain.forge.remoteState
import org.baconana.mybeautifulgit_chan.domain.forge.resolveBinding
import org.baconana.mybeautifulgit_chan.git.quoteArg
import org.baconana.mybeautifulgit_chan.ui.mockup.SectionLabel
import org.baconana.mybeautifulgit_chan.ui.mockup.Term
import org.baconana.mybeautifulgit_chan.ui.mockup.TermButton

/**
 * One button for every host.
 *
 * The dialog only prepares and confirms a publish run: it shows every target,
 * the exact `git push` argv and the per-target result. It never pushes in the
 * background and never rewrites remotes.
 */
@Composable
fun PublishDialog(
    controller: RepoController,
    onDismiss: () -> Unit,
    onOpenContribution: () -> Unit,
) {
    val strings = LocalStrings.current
    val scope = rememberCoroutineScope()
    val currentBranch = controller.refs.firstOrNull {
        it.kind == RefKind.LocalBranch && it.isHead
    }?.shortName.orEmpty()
    val initial = remember(controller.repository.root) { controller.loadAdapterSettings() }
    val accounts = remember(controller.repository.root) { controller.loadForgeAccounts() }
    var targets by remember(controller.repository.root) {
        mutableStateOf(initial.publishTargets)
    }
    var setUpstream by remember(controller.repository.root) {
        mutableStateOf(initial.setUpstream)
    }
    var timeoutSeconds by remember(controller.repository.root) {
        mutableStateOf(initial.publishTimeoutSeconds)
    }
    var outcome by remember(controller.repository.root) { mutableStateOf<PublishOutcome?>(null) }
    var runs by remember(controller.repository.root) { mutableStateOf(controller.loadPublishRuns()) }
    var notice by remember(controller.repository.root) { mutableStateOf<String?>(null) }
    var running by remember { mutableStateOf(false) }
    var checking by remember { mutableStateOf(false) }
    var checks by remember(controller.repository.root) {
        mutableStateOf<Map<String, PublishTargetCheck>>(emptyMap())
    }
    val busy = running || checking || controller.busy
    val dirty = controller.status?.isClean == false
    val plan = buildPublishPlan(
        request = PublishRequest(
            sourceBranch = currentBranch,
            targets = targets,
            setUpstream = setUpstream,
            timeoutSeconds = timeoutSeconds,
        ),
        remotes = controller.remotes,
        bindings = initial.bindings,
    )

    fun bindingLabel(binding: RepoAdapterBinding): String {
        val connection = accounts.byId(binding.connectionId)
        val account = connection?.displayName?.trim()?.takeIf { it.isNotEmpty() }
            ?: connection?.account
            ?: strings.adapterNoConnection
        return "$account · #${binding.id.takeLast(4)}"
    }

    // Keep the per-repository file in sync while editing; a short debounce
    // avoids a write per keystroke.
    val latestTargets by rememberUpdatedState(targets)
    val latestUpstream by rememberUpdatedState(setUpstream)
    val latestTimeout by rememberUpdatedState(timeoutSeconds)
    LaunchedEffect(targets, setUpstream, timeoutSeconds) {
        delay(450)
        withContext(Dispatchers.IO) {
            controller.savePublishTargets(latestTargets, latestUpstream, latestTimeout)
        }
    }

    fun update(target: PublishTarget) {
        targets = targets.map { if (it.id == target.id) target else it }
        checks = checks - target.id
        outcome = null
    }

    fun togglePrimary(id: String) {
        val wasPrimary = targets.firstOrNull { it.id == id }?.primary == true
        targets = targets.map { it.copy(primary = it.id == id && !wasPrimary) }
        outcome = null
    }

    fun addTarget(remote: String) {
        val destination = currentBranch.ifBlank { "main" }
        if (targets.any { it.remote == remote && it.destinationBranch == destination }) {
            notice = "${strings.publishDuplicateDestination} $remote:$destination"
            return
        }
        notice = null
        targets = targets + PublishTarget(
            id = "$remote-${UUID.randomUUID().toString().take(6)}",
            remote = remote,
            destinationBranch = destination,
            primary = targets.isEmpty(),
        )
        outcome = null
    }

    fun run(list: List<PublishTarget>, merge: Boolean) {
        if (busy || list.isEmpty()) return
        controller.savePublishTargets(targets, setUpstream, timeoutSeconds)
        running = true
        scope.launch {
            try {
                val result = controller.publish(list, setUpstream, timeoutSeconds)
                if (result != null) {
                    outcome = if (merge) outcome?.mergeRetry(result) ?: result else result
                }
                runs = withContext(Dispatchers.IO) { controller.loadPublishRuns() }
            } finally {
                running = false
            }
        }
    }

    fun checkTargets() {
        if (busy || targets.isEmpty()) return
        val snapshot = targets.map { it.id to (it.remote to it.destinationBranch) }
        checking = true
        checks = emptyMap()
        scope.launch {
            try {
                val result = controller.checkPublishTargets(targets, timeoutSeconds)
                if (targets.map { it.id to (it.remote to it.destinationBranch) } == snapshot) {
                    checks = result.associateBy { it.target.id }
                }
            } finally {
                checking = false
            }
        }
    }

    fun close() {
        if (busy) return
        controller.savePublishTargets(targets, setUpstream, timeoutSeconds)
        onDismiss()
    }

    DialogShell(
        title = strings.publishTitle,
        width = 880.dp,
        onDismiss = ::close,
    ) {
        Column(
            Modifier.fillMaxWidth().heightIn(max = 560.dp)
                .verticalScroll(rememberScrollState()),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SectionLabel("${strings.publishSource}: ")
                Text(
                    currentBranch.ifBlank { "<detached HEAD>" },
                    fontSize = 10.sp,
                    fontFamily = Term.mono,
                    fontWeight = FontWeight.SemiBold,
                    color = if (currentBranch.isBlank()) Term.red else Term.green,
                )
                if (dirty) {
                    Spacer(Modifier.width(10.dp))
                    Text(
                        strings.publishDirty,
                        fontSize = 8.sp,
                        fontFamily = Term.mono,
                        color = Term.amber,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
            if (currentBranch.isBlank()) {
                Spacer(Modifier.height(4.dp))
                Text(
                    strings.publishDetached,
                    fontSize = 8.5.sp,
                    fontFamily = Term.mono,
                    color = Term.red,
                )
            }

            Spacer(Modifier.height(12.dp))
            SectionLabel(strings.publishTargets)
            if (targets.isEmpty()) {
                Spacer(Modifier.height(4.dp))
                Text(
                    strings.publishNoTargets,
                    fontSize = 8.5.sp,
                    fontFamily = Term.mono,
                    color = Term.faint,
                )
            }
            targets.forEach { target ->
                PublishTargetRow(
                    target = target,
                    onPrimary = { togglePrimary(target.id) },
                    onChange = ::update,
                    onRemove = {
                        targets = targets.filterNot { it.id == target.id }
                        checks = checks - target.id
                        notice = null
                        outcome = null
                    },
                )
                val targetBindings = initial.bindings.filter { it.remote == target.remote }
                if (targetBindings.isNotEmpty()) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth().padding(start = 28.dp),
                    ) {
                        Text(
                            "${strings.publishBinding}:",
                            fontSize = 7.5.sp,
                            fontFamily = Term.mono,
                            color = Term.faint,
                        )
                        Spacer(Modifier.width(5.dp))
                        Text(
                            "[${strings.publishNoBinding}]",
                            fontSize = 7.5.sp,
                            fontFamily = Term.mono,
                            color = if (target.bindingId == null) Term.green else Term.faint,
                            modifier = Modifier
                                .clickable {
                                    update(target.copy(bindingId = null))
                                }
                                .a11yButton(strings.publishNoBinding, target.bindingId == null)
                                .padding(horizontal = 2.dp),
                        )
                        targetBindings.forEach { binding ->
                            Text(
                                "[${bindingLabel(binding)}]",
                                fontSize = 7.5.sp,
                                fontFamily = Term.mono,
                                color = if (target.bindingId == binding.id) Term.green else Term.faint,
                                modifier = Modifier
                                    .clickable {
                                        update(target.copy(bindingId = binding.id))
                                    }
                                    .a11yButton(bindingLabel(binding), target.bindingId == binding.id)
                                    .padding(horizontal = 2.dp),
                            )
                        }
                    }
                }
                checks[target.id]?.let { check -> PublishCheckRow(check) }
            }

            Spacer(Modifier.height(6.dp))
            if (controller.remotes.isEmpty()) {
                Text(
                    strings.publishNoRemotes,
                    fontSize = 8.5.sp,
                    fontFamily = Term.mono,
                    color = Term.faint,
                )
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        strings.publishAddTarget,
                        fontSize = 8.5.sp,
                        fontFamily = Term.mono,
                        color = Term.greenDim,
                    )
                    Spacer(Modifier.width(8.dp))
                    controller.remotes.take(8).forEach { remote ->
                        Text(
                            "[$remote]",
                            fontSize = 8.5.sp,
                            fontFamily = Term.mono,
                            color = if (targets.any { it.remote == remote }) Term.faint else Term.cyan,
                            modifier = Modifier
                                .clickable { addTarget(remote) }
                                .a11yButton(label = remote)
                                .padding(horizontal = 3.dp),
                        )
                    }
                }
                notice?.let { message ->
                    Spacer(Modifier.height(3.dp))
                    Text(
                        message,
                        fontSize = 8.sp,
                        fontFamily = Term.mono,
                        color = Term.red,
                    )
                }
            }

            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                ActionButton(
                    key = null,
                    label = strings.publishCheckTargets,
                    enabled = targets.isNotEmpty() && !busy,
                ) { checkTargets() }
                Spacer(Modifier.width(8.dp))
                Text(
                    if (checking) strings.publishChecking else strings.publishCheckHint,
                    fontSize = 8.sp,
                    fontFamily = Term.mono,
                    color = if (checking) Term.amber else Term.faint,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            }

            Spacer(Modifier.height(10.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.clickable { setUpstream = !setUpstream },
            ) {
                Text(
                    if (setUpstream) "[x]" else "[ ]",
                    fontSize = 9.sp,
                    fontFamily = Term.mono,
                    color = if (setUpstream) Term.green else Term.faint,
                )
                Spacer(Modifier.width(5.dp))
                Text(
                    strings.publishSetUpstream,
                    fontSize = 8.5.sp,
                    fontFamily = Term.mono,
                    color = Term.text,
                )
            }
            Text(
                strings.publishSetUpstreamHint,
                fontSize = 8.sp,
                fontFamily = Term.mono,
                color = Term.faint,
            )
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    strings.publishTimeout,
                    fontSize = 8.5.sp,
                    fontFamily = Term.mono,
                    color = Term.text,
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    "[-]",
                    fontSize = 9.sp,
                    fontFamily = Term.mono,
                    color = Term.cyan,
                    modifier = Modifier
                        .clickable {
                            timeoutSeconds =
                                (timeoutSeconds - 30).coerceAtLeast(PublishRequest.MIN_TIMEOUT_SECONDS)
                        }
                        .a11yButton(strings.publishTimeoutDecrease)
                        .padding(horizontal = 3.dp),
                )
                Text(
                    "${timeoutSeconds}s",
                    fontSize = 9.sp,
                    fontFamily = Term.mono,
                    color = Term.greenDim,
                )
                Text(
                    "[+]",
                    fontSize = 9.sp,
                    fontFamily = Term.mono,
                    color = Term.cyan,
                    modifier = Modifier
                        .clickable {
                            timeoutSeconds =
                                (timeoutSeconds + 30).coerceAtMost(PublishRequest.MAX_TIMEOUT_SECONDS)
                        }
                        .a11yButton(strings.publishTimeoutIncrease)
                        .padding(horizontal = 3.dp),
                )
            }

            Spacer(Modifier.height(12.dp))
            SectionLabel(strings.publishCommands)
            Spacer(Modifier.height(4.dp))
            Column(
                Modifier.fillMaxWidth().background(Term.black)
                    .padding(horizontal = 8.dp, vertical = 6.dp),
            ) {
                if (plan.steps.isEmpty()) {
                    Text("—", fontSize = 8.5.sp, fontFamily = Term.mono, color = Term.faint)
                }
                plan.steps.forEach { step ->
                    val command = "git " + step.args.joinToString(" ") { quoteArg(it) }
                    Text(
                        "$ $command",
                        fontSize = 8.5.sp,
                        fontFamily = Term.mono,
                        color = Term.greenDim,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            plan.previewIssues.forEach { issue ->
                val detail = issue.detail?.takeIf { it.isNotBlank() }?.let { ": $it" }.orEmpty()
                Spacer(Modifier.height(3.dp))
                Text(
                    controller.publishIssueMessage(issue) + detail,
                    fontSize = 8.sp,
                    fontFamily = Term.mono,
                    color = Term.red,
                )
            }

            outcome?.let { result ->
                Spacer(Modifier.height(12.dp))
                SectionLabel(strings.publishResults)
                Spacer(Modifier.height(4.dp))
                result.results.forEach { item ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            if (item.status == PublishTargetStatus.Succeeded) "[ok]" else "[!]",
                            fontSize = 9.sp,
                            fontFamily = Term.mono,
                            fontWeight = FontWeight.Bold,
                            color = if (item.status == PublishTargetStatus.Succeeded) Term.green else Term.red,
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            item.target.remote,
                            fontSize = 8.5.sp,
                            fontFamily = Term.mono,
                            color = Term.cyan,
                            modifier = Modifier.width(82.dp),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            item.refspec.ifBlank {
                                "${plan.sourceBranch}:${item.target.destinationBranch}"
                            },
                            fontSize = 8.5.sp,
                            fontFamily = Term.mono,
                            color = Term.text,
                            modifier = Modifier.weight(1f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (!item.target.required) {
                            Text(
                                " ${strings.publishOptional}",
                                fontSize = 8.sp,
                                fontFamily = Term.mono,
                                color = Term.faint,
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        Text(
                            if (item.status == PublishTargetStatus.Succeeded) {
                                strings.publishStatusSucceeded
                            } else {
                                strings.publishStatusFailed
                            },
                            fontSize = 8.5.sp,
                            fontFamily = Term.mono,
                            color = if (item.status == PublishTargetStatus.Succeeded) Term.greenDim else Term.red,
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            "${item.durationMs} ms",
                            fontSize = 8.sp,
                            fontFamily = Term.mono,
                            color = Term.faint,
                        )
                    }
                    if (item.message.isNotBlank()) {
                        Text(
                            item.message,
                            fontSize = 8.sp,
                            fontFamily = Term.mono,
                            color = Term.amber,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(start = 32.dp),
                        )
                    }
                }
                if (result.failed.isNotEmpty() && !busy) {
                    Spacer(Modifier.height(6.dp))
                    ActionButton(
                        key = null,
                        label = "${strings.publishRetryFailed} (${result.failed.size})",
                    ) {
                        run(result.failed.map { it.target }, merge = true)
                    }
                }
                val primary = plan.primary
                val primaryBinding = primary?.bindingId?.let { bindingId ->
                    initial.bindings.firstOrNull { binding ->
                        binding.id == bindingId &&
                            binding.active &&
                            binding.mode != AdapterMode.PushOnly &&
                            binding.remote == primary.remote
                    }
                }
                val primaryStatus = primaryBinding?.let { binding ->
                    accounts.resolveBinding(
                        binding,
                        remoteState = binding.remoteState(controller.remoteUrls[binding.remote]),
                    )
                }
                if (result.succeeded.any { it.target.primary } && primaryStatus?.usesProviderApi == true) {
                    Spacer(Modifier.height(6.dp))
                    ActionButton(key = null, label = strings.publishCreatePr) {
                        onOpenContribution()
                    }
                    Spacer(Modifier.height(3.dp))
                    Text(
                        strings.publishCreatePrHint,
                        fontSize = 8.sp,
                        fontFamily = Term.mono,
                        color = Term.faint,
                    )
                }
            }

            if (runs.isNotEmpty()) {
                Spacer(Modifier.height(12.dp))
                SectionLabel(strings.publishRuns)
                Spacer(Modifier.height(4.dp))
                runs.take(5).forEach { run ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            if (run.failed == 0) "[ok]" else "[!]",
                            fontSize = 8.5.sp,
                            fontFamily = Term.mono,
                            color = if (run.failed == 0) Term.green else Term.amber,
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            runTime(run.startedAtEpochMillis),
                            fontSize = 8.sp,
                            fontFamily = Term.mono,
                            color = Term.faint,
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            "${run.sourceBranch} → ${run.succeeded}/${run.total}",
                            fontSize = 8.5.sp,
                            fontFamily = Term.mono,
                            color = Term.text,
                        )
                        if (run.failed > 0) {
                            Spacer(Modifier.width(6.dp))
                            Text(
                                run.results.firstOrNull { !it.succeeded }?.message.orEmpty(),
                                fontSize = 8.sp,
                                fontFamily = Term.mono,
                                color = Term.amber,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }

            controller.error?.let { message ->
                Spacer(Modifier.height(8.dp))
                ErrorBanner(message, controller::dismissError)
            }

            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                ActionButton(null, "CANCEL") { close() }
                Spacer(Modifier.width(6.dp))
                ActionButton(
                    key = null,
                    label = if (running) {
                        strings.publishRunning
                    } else {
                        "${strings.publishConfirm} (${plan.steps.size})"
                    },
                    primary = true,
                    enabled = plan.canRun && !busy,
                ) {
                    run(targets, merge = false)
                }
            }
        }
    }
}

@Composable
private fun PublishCheckRow(check: PublishTargetCheck) {
    val strings = LocalStrings.current
    val (label, color) = when {
        check.invalid -> strings.publishCheckInvalid to Term.red
        !check.reachable -> strings.publishCheckUnreachable to Term.red
        check.destinationExists -> strings.publishCheckExists to Term.green
        else -> strings.publishCheckMissing to Term.amber
    }
    val detail = check.message.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty()
    Text(
        "    [$label]$detail",
        fontSize = 8.sp,
        fontFamily = Term.mono,
        color = color,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.padding(start = 8.dp, bottom = 2.dp),
    )
}

private val RUN_TIME_FORMAT = DateTimeFormatter.ofPattern("MM-dd HH:mm")

private fun runTime(epochMillis: Long): String =
    Instant.ofEpochMilli(epochMillis).atZone(ZoneId.systemDefault()).format(RUN_TIME_FORMAT)

@Composable
private fun PublishTargetRow(
    target: PublishTarget,
    onPrimary: () -> Unit,
    onChange: (PublishTarget) -> Unit,
    onRemove: () -> Unit,
) {
    val strings = LocalStrings.current
    Row(
        Modifier.fillMaxWidth().padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            if (target.primary) "[★]" else "[ ]",
            fontSize = 9.sp,
            fontFamily = Term.mono,
            color = if (target.primary) Term.green else Term.faint,
            modifier = Modifier
                .clickable { onPrimary() }
                .a11yButton(label = strings.publishPrimary, selected = target.primary)
                .padding(horizontal = 2.dp),
        )
        Spacer(Modifier.width(5.dp))
        Text(
            target.remote,
            fontSize = 9.sp,
            fontFamily = Term.mono,
            color = Term.cyan,
            modifier = Modifier.width(96.dp),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text("→", fontSize = 9.sp, fontFamily = Term.mono, color = Term.faint)
        Spacer(Modifier.width(5.dp))
        TermTextField(
            value = target.destinationBranch,
            onValueChange = { onChange(target.copy(destinationBranch = it)) },
            placeholder = strings.publishDestination,
            modifier = Modifier.width(190.dp),
        )
        Spacer(Modifier.width(8.dp))
        Text(
            if (target.required) "[${strings.publishRequired}]" else "[${strings.publishOptional}]",
            fontSize = 8.5.sp,
            fontFamily = Term.mono,
            color = if (target.required) Term.text else Term.faint,
            modifier = Modifier
                .clickable { onChange(target.copy(required = !target.required)) }
                .a11yButton(label = strings.publishRequired, selected = target.required)
                .padding(horizontal = 2.dp),
        )
        Spacer(Modifier.width(6.dp))
        Text(
            "[${strings.publishTags}]",
            fontSize = 8.5.sp,
            fontFamily = Term.mono,
            color = if (target.pushTags) Term.green else Term.faint,
            modifier = Modifier
                .clickable { onChange(target.copy(pushTags = !target.pushTags)) }
                .a11yButton(label = strings.publishTags, selected = target.pushTags)
                .padding(horizontal = 2.dp),
        )
        Spacer(Modifier.width(6.dp))
        TermButton(
            hotkey = "f",
            label = strings.publishLease,
            active = target.force == PushForce.Lease,
        ) {
            onChange(
                target.copy(
                    force = if (target.force == PushForce.Lease) PushForce.None else PushForce.Lease,
                ),
            )
        }
        Spacer(Modifier.weight(1f))
        Text(
            "[x]",
            fontSize = 9.sp,
            fontFamily = Term.mono,
            color = Term.red,
            modifier = Modifier
                .clickable { onRemove() }
                .a11yButton(strings.publishRemove)
                .padding(horizontal = 3.dp),
        )
    }
}
