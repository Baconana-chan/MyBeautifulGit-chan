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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.baconana.mybeautifulgit_chan.domain.BranchCompareSide
import org.baconana.mybeautifulgit_chan.domain.BranchComparison
import org.baconana.mybeautifulgit_chan.domain.RefKind
import org.baconana.mybeautifulgit_chan.domain.forge.AdapterMode
import org.baconana.mybeautifulgit_chan.domain.forge.ContributionConfidence
import org.baconana.mybeautifulgit_chan.domain.forge.ContributionKind
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeBindingState
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeChecksState
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeConnection
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeConnectionState
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeError
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeMergeability
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeOutcome
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeProviders
import org.baconana.mybeautifulgit_chan.domain.forge.ForgePullRequest
import org.baconana.mybeautifulgit_chan.domain.forge.ForgePullRequestEditPreview
import org.baconana.mybeautifulgit_chan.domain.forge.ForgePullRequestState
import org.baconana.mybeautifulgit_chan.domain.forge.ForgePullRequestStatus
import org.baconana.mybeautifulgit_chan.domain.forge.remoteState
import org.baconana.mybeautifulgit_chan.domain.forge.resolveBinding
import org.baconana.mybeautifulgit_chan.domain.parseRemoteUrl
import org.baconana.mybeautifulgit_chan.forge.ForgeApiClient
import org.baconana.mybeautifulgit_chan.forge.ForgeCache
import org.baconana.mybeautifulgit_chan.forge.JdkForgeHttpClient
import org.baconana.mybeautifulgit_chan.i18n.Strings
import org.baconana.mybeautifulgit_chan.platform.DesktopActions
import org.baconana.mybeautifulgit_chan.platform.ForgeAccountManager
import org.baconana.mybeautifulgit_chan.ui.mockup.SectionLabel
import org.baconana.mybeautifulgit_chan.ui.mockup.Term

/**
 * Contribution panel: read-only metadata, contribution state, local/API
 * preflight and an explicitly confirmed PR/MR creation.
 *
 * Opening the panel is the explicit network trigger; nothing is pushed, forked
 * or merged here. A signed-out, read-only or unknown repository still shows
 * what is known and why creation is unavailable instead of a false "ready".
 */
@Composable
fun ContributionDialog(
    controller: RepoController,
    onDismiss: () -> Unit,
    onManageAccounts: () -> Unit,
    onOpenPush: () -> Unit,
) {
    val strings = LocalStrings.current
    val scope = rememberCoroutineScope()
    val manager = remember { ForgeAccountManager() }
    var settings by remember(controller.repository.root) {
        mutableStateOf(controller.loadAdapterSettings())
    }
    val cacheTtlSeconds = settings.cacheTtlSeconds.coerceIn(30, 3_600)
    val service = remember(cacheTtlSeconds) {
        ForgeContributionService(
            api = ForgeApiClient(
                JdkForgeHttpClient(),
                cache = ForgeCache(cacheTtlSeconds * 1_000),
            ),
            tokenFor = { connection -> manager.tokenFor(connection.id) },
        )
    }
    DisposableEffect(service) {
        onDispose { service.close() }
    }
    var accounts by remember(controller.repository.root) {
        mutableStateOf(controller.loadForgeAccounts())
    }
    val bindings = settings.bindings.filter { it.mode != AdapterMode.PushOnly }
    val pushOnlyBindings = settings.bindings.filter { it.mode == AdapterMode.PushOnly }
    var selectedBindingId by remember(controller.repository.root) {
        mutableStateOf(bindings.firstOrNull { it.active }?.id ?: bindings.firstOrNull()?.id)
    }
    val binding = bindings.firstOrNull { it.id == selectedBindingId } ?: bindings.firstOrNull()
    val remoteUrl = binding?.let { controller.remoteUrls[it.remote] }
    val status = binding?.let {
        accounts.resolveBinding(it, remoteState = it.remoteState(remoteUrl))
    }
    val remote = remoteUrl?.let(::parseRemoteUrl)
    val providerId = status?.connection?.providerId
        ?: remote?.host?.let { ForgeProviders.byHost(it)?.id }
    val connections = providerId?.let(accounts::forProvider).orEmpty()
    val currentBranch = controller.refs.firstOrNull {
        it.kind == RefKind.LocalBranch && it.isHead
    }?.shortName.orEmpty()
    val branchState = controller.status?.branch
    val dirty = controller.status?.isClean == false

    var snapshot by remember { mutableStateOf<ContributionSnapshot?>(null) }
    var failure by remember { mutableStateOf<ForgeError?>(null) }
    var localError by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(false) }
    var stale by remember { mutableStateOf(false) }
    var reload by remember { mutableStateOf(0) }
    var snapshotKey by remember { mutableStateOf<String?>(null) }
    var title by remember(controller.repository.root) { mutableStateOf(settings.prTitleTemplate) }
    var body by remember(controller.repository.root) { mutableStateOf(settings.prBodyTemplate) }
    var base by remember { mutableStateOf("") }
    var head by remember { mutableStateOf("") }
    var draft by remember(controller.repository.root) { mutableStateOf(settings.prDraft) }
    var preview by remember { mutableStateOf<ContributionPreview?>(null) }
    var creating by remember { mutableStateOf(false) }
    var created by remember { mutableStateOf<ForgePullRequest?>(null) }
    var createdStatus by remember { mutableStateOf<ForgePullRequestStatus?>(null) }
    var refreshingStatus by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(false) }
    var editTitle by remember { mutableStateOf("") }
    var editBody by remember { mutableStateOf("") }
    var editPreview by remember { mutableStateOf<ForgePullRequestEditPreview?>(null) }
    var savingEdit by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    var glossaryOpen by remember { mutableStateOf(false) }
    var comparison by remember { mutableStateOf<BranchComparison?>(null) }
    var comparisonFailed by remember { mutableStateOf(false) }
    val pairVerified = snapshot?.let { base == it.baseBranch && head == it.headBranch } == true
    val canSubmit = pairVerified && failure == null && !loading

    val currentKey = listOf(
        binding?.id,
        binding?.connectionId,
        binding?.active,
        binding?.mode?.name,
        binding?.remoteIdentity,
        remoteUrl,
        currentBranch,
    ).joinToString("|")

    LaunchedEffect(currentKey, reload) {
        val changed = currentKey != snapshotKey
        if (changed) {
            snapshotKey = currentKey
            snapshot = null
            stale = false
            base = ""
            head = ""
            preview = null
            created = null
            createdStatus = null
            refreshingStatus = false
            editing = false
            editPreview = null
            savingEdit = false
            comparison = null
            comparisonFailed = false
        }
        failure = null
        localError = null
        notice = null
        val selected = binding
        val currentStatus = status
        if (selected == null || currentStatus == null) {
            loading = false
            return@LaunchedEffect
        }
        if (!currentStatus.usesProviderApi) {
            loading = false
            return@LaunchedEffect
        }
        if (remoteUrl.isNullOrBlank()) {
            localError = strings.contributionRemoteUnknown
            loading = false
            return@LaunchedEffect
        }
        if (currentBranch.isBlank()) {
            localError = strings.contributionNoBranch
            loading = false
            return@LaunchedEffect
        }
        // An explicit refresh rechecks the edited branches; the first load
        // always uses the provider defaults.
        val useOverrides = !changed && snapshot != null
        loading = true
        try {
            when (
                val result = service.load(
                    binding = selected,
                    accounts = accounts,
                    remoteUrl = remoteUrl,
                    currentBranch = currentBranch,
                    baseBranch = if (useOverrides) base else {
                        settings.prBaseBranch.takeIf { it.isNotBlank() }
                    },
                    headBranch = if (useOverrides) head else null,
                )
            ) {
                is ForgeOutcome.Success -> {
                    snapshot = result.value
                    stale = result.stale
                    base = result.value.baseBranch
                    head = result.value.headBranch
                }

                is ForgeOutcome.Failure -> {
                    failure = result.error
                    stale = snapshot != null
                }
            }
        } finally {
            loading = false
        }
    }

    LaunchedEffect(base, head, binding?.remote) {
        comparison = null
        comparisonFailed = false
        if (binding == null || base.isBlank() || head.isBlank()) return@LaunchedEffect
        delay(250)
        val result = controller.compareContribution(base, head, binding.remote)
        comparison = result
        comparisonFailed = result == null && base != head
    }

    fun selectAccount(connection: ForgeConnection) {
        val selected = binding ?: return
        val updated = selected.copy(connectionId = connection.id)
        val next = settings.copy(
            bindings = settings.bindings.map { if (it.id == selected.id) updated else it },
        )
        if (!controller.saveAdapterSettings(next)) {
            notice = strings.contributionAccountSaveFailed
            return
        }
        settings = next
        accounts = runCatching {
            manager.setActive(connection.providerId, connection.id)
        }.getOrElse { accounts }
    }

    fun open(url: String?) {
        val clean = url?.trim().orEmpty()
        if (clean.isEmpty() || !clean.startsWith("https://", ignoreCase = true)) return
        if (!DesktopActions.openUrl(clean)) {
            DesktopActions.copy(clean)
            notice = strings.contributionOpenFailed
        }
    }

    fun buildPreview() {
        val value = snapshot ?: return
        if (!canSubmit) {
            localError = strings.contributionPairChanged
            preview = null
            return
        }
        if (title.isBlank()) {
            localError = strings.contributionTitleRequired
            preview = null
            return
        }
        val built = service.preview(value, title, body, draft, base, head)
        preview = built
        localError = if (built == null) strings.contributionBlockInvalidBranch else null
    }

    fun create() {
        val value = snapshot ?: return
        val selected = binding ?: return
        if (preview == null || !value.canCreate || !canSubmit || creating) return
        creating = true
        scope.launch {
            try {
                when (
                    val result = service.create(
                        snapshot = value,
                        binding = selected,
                        accounts = accounts,
                        title = title,
                        body = body,
                        draft = draft,
                        baseBranch = base,
                        headBranch = head,
                    )
                ) {
                    is ForgeOutcome.Success -> {
                        created = result.value
                        createdStatus = ForgePullRequestStatus(result.value.state)
                        preview = null
                        failure = null
                        open(result.value.url)
                        snapshot = value.copy(
                            existing = result.value,
                            existingChecked = true,
                            existingError = null,
                            canCreate = false,
                            block = ContributionBlock.ExistingOpen,
                        )
                    }

                    is ForgeOutcome.Failure -> {
                        failure = result.error
                        preview = null
                    }
                }
            } finally {
                creating = false
            }
        }
    }

    fun startEdit(pullRequest: ForgePullRequest) {
        editing = true
        editTitle = pullRequest.title
        editBody = pullRequest.body
        editPreview = null
        notice = null
    }

    fun buildEditPreview() {
        val value = snapshot ?: return
        val pullRequest = created ?: return
        val built = service.editPreview(
            snapshot = value,
            number = pullRequest.number,
            title = editTitle,
            body = editBody,
            draft = pullRequest.draft,
        )
        editPreview = built
        localError = if (built == null) strings.contributionTitleRequired else null
    }

    fun saveEdit() {
        val value = snapshot ?: return
        val pullRequest = created ?: return
        val selected = binding ?: return
        if (editPreview == null || savingEdit) return
        savingEdit = true
        scope.launch {
            try {
                when (
                    val result = service.update(
                        snapshot = value,
                        binding = selected,
                        accounts = accounts,
                        number = pullRequest.number,
                        title = editTitle,
                        body = editBody,
                        draft = pullRequest.draft,
                    )
                ) {
                    is ForgeOutcome.Success -> {
                        created = result.value
                        createdStatus = createdStatus
                            ?.copy(state = result.value.state)
                            ?: ForgePullRequestStatus(result.value.state)
                        editing = false
                        editPreview = null
                        failure = null
                        notice = strings.contributionEditSaved
                    }

                    is ForgeOutcome.Failure -> failure = result.error
                }
            } finally {
                savingEdit = false
            }
        }
    }

    fun refreshCreatedStatus() {
        val value = snapshot ?: return
        val pullRequest = created ?: return
        val selected = binding ?: return
        if (refreshingStatus) return
        refreshingStatus = true
        scope.launch {
            try {
                when (
                    val result = service.refreshStatus(
                        snapshot = value,
                        binding = selected,
                        accounts = accounts,
                        number = pullRequest.number,
                    )
                ) {
                    is ForgeOutcome.Success -> {
                        createdStatus = result.value
                        failure = null
                    }

                    is ForgeOutcome.Failure -> failure = result.error
                }
            } finally {
                refreshingStatus = false
            }
        }
    }

    fun close() {
        if (!creating) onDismiss()
    }

    DialogShell(
        title = strings.contributionTitle,
        width = 920.dp,
        onDismiss = ::close,
    ) {
        Column(
            Modifier.fillMaxWidth().heightIn(max = 640.dp)
                .verticalScroll(rememberScrollState()),
        ) {
            Text(
                strings.contributionIntro,
                fontSize = 8.5.sp,
                fontFamily = Term.mono,
                color = Term.faint,
            )
            Spacer(Modifier.height(4.dp))
            val glossaryLabel = if (glossaryOpen) {
                strings.contributionGlossaryHide
            } else {
                strings.contributionGlossary
            }
            Text(
                "[$glossaryLabel]",
                fontSize = 8.sp,
                fontFamily = Term.mono,
                color = Term.greenDim,
                modifier = Modifier
                    .clickable { glossaryOpen = !glossaryOpen }
                    .a11yButton(strings.contributionGlossary)
                    .padding(horizontal = 2.dp),
            )
            if (glossaryOpen) {
                Column(Modifier.padding(start = 4.dp, top = 3.dp)) {
                    GlossaryLine("fork", strings.contributionGlossaryFork)
                    GlossaryLine("upstream", strings.contributionGlossaryUpstream)
                    GlossaryLine("base", strings.contributionGlossaryBase)
                    GlossaryLine("head", strings.contributionGlossaryHead)
                    GlossaryLine("PR/MR", strings.contributionGlossaryPr)
                    GlossaryLine("checks", strings.contributionGlossaryChecks)
                }
            }

            if (bindings.isEmpty()) {
                Spacer(Modifier.height(12.dp))
                Text(
                    strings.contributionNoBinding,
                    fontSize = 9.sp,
                    fontFamily = Term.mono,
                    color = Term.amber,
                )
                Text(
                    if (pushOnlyBindings.isEmpty()) {
                        strings.contributionNoBindingHint
                    } else {
                        strings.contributionPushOnlyHint
                    },
                    fontSize = 8.5.sp,
                    fontFamily = Term.mono,
                    color = Term.faint,
                )
                Spacer(Modifier.height(7.dp))
                ActionButton(null, strings.contributionOpenAdapters) { onManageAccounts() }
            } else {
                if (bindings.size > 1) {
                    Spacer(Modifier.height(10.dp))
                    SectionLabel(strings.contributionBinding)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        bindings.forEach { candidate ->
                            val account = accounts.byId(candidate.connectionId)?.let { connection ->
                                connection.displayName.trim().ifBlank { connection.account }
                            } ?: strings.adapterNoConnection
                            val label =
                                "${candidate.remote} · $account · #${candidate.id.takeLast(4)}"
                            Text(
                                "[$label]",
                                fontSize = 8.5.sp,
                                fontFamily = Term.mono,
                                color = if (candidate.id == binding?.id) Term.green else Term.faint,
                                modifier = Modifier
                                    .clickable { selectedBindingId = candidate.id }
                                    .a11yButton(
                                        label = label,
                                        selected = candidate.id == binding?.id,
                                    )
                                    .padding(horizontal = 3.dp),
                            )
                            Spacer(Modifier.width(5.dp))
                        }
                    }
                }

                binding?.let { selected ->
                    Spacer(Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "${strings.contributionAccount}:",
                            fontSize = 8.sp,
                            fontFamily = Term.mono,
                            color = Term.faint,
                        )
                        Spacer(Modifier.width(6.dp))
                        if (connections.isEmpty()) {
                            Text(
                                strings.contributionNoAccount,
                                fontSize = 8.5.sp,
                                fontFamily = Term.mono,
                                color = Term.amber,
                            )
                        } else {
                            connections.forEach { connection ->
                                AccountChoice(
                                    label = accountLabel(connection),
                                    selected = status?.connection?.id == connection.id,
                                    warning = !connection.enabled ||
                                        connection.state == ForgeConnectionState.Expired ||
                                        connection.state == ForgeConnectionState.Error,
                                    onClick = { selectAccount(connection) },
                                )
                                Spacer(Modifier.width(6.dp))
                            }
                        }
                        Spacer(Modifier.weight(1f))
                        Text(
                            "[${strings.contributionManageAccounts}]",
                            fontSize = 8.sp,
                            fontFamily = Term.mono,
                            color = Term.cyan,
                            modifier = Modifier
                                .clickable { onManageAccounts() }
                                .a11yButton(strings.contributionManageAccounts)
                                .padding(horizontal = 3.dp),
                        )
                    }
                    if (connections.isEmpty()) {
                        Text(
                            strings.contributionNoAccountHint,
                            fontSize = 8.sp,
                            fontFamily = Term.mono,
                            color = Term.faint,
                        )
                    }

                    if (status == null || !status.usesProviderApi) {
                        Spacer(Modifier.height(10.dp))
                        Text(
                            bindingStateText(status?.state ?: ForgeBindingState.Inactive, strings),
                            fontSize = 9.sp,
                            fontFamily = Term.mono,
                            color = Term.amber,
                        )
                        if (status?.connection == null) {
                            Text(
                                strings.contributionSignedOutHint,
                                fontSize = 8.5.sp,
                                fontFamily = Term.mono,
                                color = Term.faint,
                            )
                        }
                        Spacer(Modifier.height(6.dp))
                        ActionButton(null, strings.contributionOpenAdapters) {
                            onManageAccounts()
                        }
                    } else {
                        Spacer(Modifier.height(10.dp))
                        localError?.let { message ->
                            Text(
                                message,
                                fontSize = 8.5.sp,
                                fontFamily = Term.mono,
                                color = Term.red,
                            )
                        }
                        if (loading && snapshot == null) {
                            Text(
                                strings.contributionLoading,
                                fontSize = 9.sp,
                                fontFamily = Term.mono,
                                color = Term.amber,
                            )
                        }
                        snapshot?.let { value ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                SectionLabel(strings.contributionRepository)
                                if (stale) {
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        "[${strings.contributionStale}]",
                                        fontSize = 8.sp,
                                        fontFamily = Term.mono,
                                        color = Term.amber,
                                    )
                                }
                                if (loading) {
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        "[${strings.contributionLoading}]",
                                        fontSize = 8.sp,
                                        fontFamily = Term.mono,
                                        color = Term.faint,
                                    )
                                }
                                Spacer(Modifier.weight(1f))
                                Text(
                                    "[${strings.contributionRefresh}]",
                                    fontSize = 8.5.sp,
                                    fontFamily = Term.mono,
                                    color = Term.greenDim,
                                    modifier = Modifier
                                        .clickable { reload += 1 }
                                        .a11yButton(strings.contributionRefresh)
                                        .padding(horizontal = 3.dp),
                                )
                            }
                            InfoRow(
                                strings.contributionIdentity,
                                "${value.identity.login} @ ${value.connection.host}",
                            )
                            InfoRow(
                                strings.contributionRepository,
                                value.repository.ref.fullName,
                            )
                            value.repository.canonical?.let { canonical ->
                                InfoRow(strings.contributionCanonical, canonical.ref.fullName)
                            }
                            InfoRow(
                                strings.contributionDefaultBranch,
                                value.targetDefaultBranch,
                            )
                            if (value.repository.fork) {
                                InfoRow(
                                    strings.contributionFork,
                                    value.repository.upstream?.ref?.fullName ?: "—",
                                )
                            }

                            Spacer(Modifier.height(8.dp))
                            SectionLabel(strings.contributionState)
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    kindText(value.contribution.kind, strings),
                                    fontSize = 9.5.sp,
                                    fontFamily = Term.mono,
                                    fontWeight = FontWeight.SemiBold,
                                    color = kindColor(value.contribution.kind),
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    confidenceText(value.contribution.confidence, strings),
                                    fontSize = 8.sp,
                                    fontFamily = Term.mono,
                                    color = Term.faint,
                                )
                            }
                            InfoRow(strings.contributionReason, value.contribution.reason)
                            if (value.contribution.evidence.isNotEmpty()) {
                                InfoRow(
                                    strings.contributionEvidence,
                                    value.contribution.evidence.joinToString(" · "),
                                )
                            }

                            Spacer(Modifier.height(8.dp))
                            SectionLabel(strings.contributionPreflight)
                            InfoRow(strings.contributionBase, value.baseBranch)
                            InfoRow(strings.contributionHead, value.headBranch)
                            InfoRow(
                                "WORKTREE",
                                if (dirty) strings.contributionDirty else strings.contributionClean,
                                if (dirty) Term.amber else Term.greenDim,
                            )
                            InfoRow(
                                "UPSTREAM",
                                branchState?.upstream ?: strings.contributionNoUpstream,
                                if (branchState?.upstream.isNullOrBlank()) Term.faint else Term.text,
                            )
                            InfoRow(
                                "AHEAD/BEHIND",
                                "↑${branchState?.ahead ?: 0} ↓${branchState?.behind ?: 0}",
                                if ((branchState?.ahead ?: 0) > 0) Term.amber else Term.text,
                            )
                            InfoRow(
                                strings.contributionCommits,
                                comparison?.behind?.toString() ?: "—",
                                if ((comparison?.behind ?: 0) > 0) Term.amber else Term.text,
                            )
                            comparison?.commits
                                ?.filter { it.side == BranchCompareSide.Second }
                                ?.take(8)
                                ?.forEach { commit ->
                                    Text(
                                        "  ${commit.shortHash}  ${commit.subject}",
                                        fontSize = 8.sp,
                                        fontFamily = Term.mono,
                                        color = Term.dim,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            if (comparisonFailed) {
                                Text(
                                    strings.contributionBaseMissing,
                                    fontSize = 8.sp,
                                    fontFamily = Term.mono,
                                    color = Term.amber,
                                )
                            }
                            InfoRow(
                                strings.contributionRemoteBranch,
                                when (value.branchExists) {
                                    true -> strings.contributionRemoteBranchPresent
                                    false -> strings.contributionRemoteBranchMissing
                                    null -> strings.contributionRemoteBranchUnknown
                                },
                                when (value.branchExists) {
                                    true -> Term.greenDim
                                    false -> Term.red
                                    null -> Term.faint
                                },
                            )
                            value.branchError?.let { error ->
                                Text(
                                    errorText(error),
                                    fontSize = 8.sp,
                                    fontFamily = Term.mono,
                                    color = Term.amber,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }

                            Spacer(Modifier.height(8.dp))
                            SectionLabel(strings.contributionExisting)
                            val existing = value.existing
                            if (existing != null) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        "#${existing.number} ${existing.title}",
                                        fontSize = 8.5.sp,
                                        fontFamily = Term.mono,
                                        color = Term.text,
                                        modifier = Modifier.weight(1f),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        pullRequestStateText(existing.state, strings),
                                        fontSize = 8.sp,
                                        fontFamily = Term.mono,
                                        color = stateColor(existing.state),
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        "[${strings.contributionOpen}]",
                                        fontSize = 8.5.sp,
                                        fontFamily = Term.mono,
                                        color = Term.greenDim,
                                        modifier = Modifier
                                            .clickable { open(existing.url) }
                                            .a11yButton(strings.contributionOpen)
                                            .padding(horizontal = 2.dp),
                                    )
                                }
                            } else {
                                Text(
                                    if (value.existingChecked) {
                                        strings.contributionNoExisting
                                    } else {
                                        "—"
                                    },
                                    fontSize = 8.5.sp,
                                    fontFamily = Term.mono,
                                    color = Term.faint,
                                )
                            }
                            value.existingError?.let { error ->
                                Text(
                                    errorText(error),
                                    fontSize = 8.sp,
                                    fontFamily = Term.mono,
                                    color = Term.amber,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }

                            Spacer(Modifier.height(8.dp))
                            SectionLabel(strings.contributionCompare)
                            val compareUrl = value.compare.url
                            if (value.compare.verified && compareUrl != null) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        compareUrl,
                                        fontSize = 8.sp,
                                        fontFamily = Term.mono,
                                        color = Term.cyan,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        "[${strings.contributionOpen}]",
                                        fontSize = 8.5.sp,
                                        fontFamily = Term.mono,
                                        color = Term.greenDim,
                                        modifier = Modifier
                                            .clickable { open(compareUrl) }
                                            .a11yButton(strings.contributionCompare)
                                            .padding(horizontal = 2.dp),
                                    )
                                }
                            } else {
                                Text(
                                    "${strings.contributionCompareUnavailable}: ${value.compare.reason}",
                                    fontSize = 8.5.sp,
                                    fontFamily = Term.mono,
                                    color = Term.amber,
                                )
                                Spacer(Modifier.height(4.dp))
                                ActionButton(null, strings.contributionOpenRepo) {
                                    open(value.repository.htmlUrl)
                                }
                            }

                            Spacer(Modifier.height(10.dp))
                            SectionLabel(strings.contributionCreate)
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    strings.contributionBase,
                                    fontSize = 8.sp,
                                    fontFamily = Term.mono,
                                    color = Term.faint,
                                )
                                Spacer(Modifier.width(5.dp))
                                TermTextField(
                                    value = base,
                                    onValueChange = {
                                        base = it
                                        preview = null
                                    },
                                    placeholder = "base",
                                    modifier = Modifier.width(170.dp),
                                )
                                Spacer(Modifier.width(10.dp))
                                Text(
                                    strings.contributionHead,
                                    fontSize = 8.sp,
                                    fontFamily = Term.mono,
                                    color = Term.faint,
                                )
                                Spacer(Modifier.width(5.dp))
                                TermTextField(
                                    value = head,
                                    onValueChange = {
                                        head = it
                                        preview = null
                                    },
                                    placeholder = "head",
                                    modifier = Modifier.width(190.dp),
                                )
                            }
                            if (!pairVerified) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.padding(top = 5.dp),
                                ) {
                                    Text(
                                        strings.contributionPairChanged,
                                        fontSize = 8.sp,
                                        fontFamily = Term.mono,
                                        color = Term.amber,
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    ActionButton(
                                        key = null,
                                        label = strings.contributionRefresh,
                                        enabled = !loading,
                                    ) {
                                        reload += 1
                                    }
                                }
                            }
                            Spacer(Modifier.height(6.dp))
                            TermTextField(
                                value = title,
                                onValueChange = {
                                    title = it
                                    preview = null
                                },
                                placeholder = strings.contributionTitlePlaceholder,
                            )
                            Spacer(Modifier.height(6.dp))
                            TermGrowingTextField(
                                value = body,
                                onValueChange = {
                                    body = it
                                    preview = null
                                },
                                placeholder = strings.contributionBodyPlaceholder,
                                minLines = 2,
                                maxLines = 4,
                            )
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(top = 5.dp).clickable {
                                    draft = !draft
                                    preview = null
                                },
                            ) {
                                Text(
                                    if (draft) "[x]" else "[ ]",
                                    fontSize = 9.sp,
                                    fontFamily = Term.mono,
                                    color = if (draft) Term.green else Term.faint,
                                )
                                Spacer(Modifier.width(5.dp))
                                Text(
                                    strings.contributionDraft,
                                    fontSize = 8.5.sp,
                                    fontFamily = Term.mono,
                                    color = Term.text,
                                )
                            }

                            Spacer(Modifier.height(6.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                ActionButton(
                                    key = null,
                                    label = strings.contributionPreview,
                                    enabled = !creating && title.isNotBlank() && canSubmit,
                                ) {
                                    buildPreview()
                                }
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    strings.contributionConfirmHint,
                                    fontSize = 8.sp,
                                    fontFamily = Term.mono,
                                    color = Term.faint,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                            }

                            preview?.let { action ->
                                Spacer(Modifier.height(6.dp))
                                Column(
                                    Modifier.fillMaxWidth()
                                        .background(Term.black)
                                        .padding(horizontal = 8.dp, vertical = 6.dp),
                                ) {
                                    Text(
                                        "${action.method} ${action.path}",
                                        fontSize = 8.5.sp,
                                        fontFamily = Term.mono,
                                        color = Term.greenDim,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        "${action.source}:${action.headBranch} → " +
                                            "${action.target}:${action.baseBranch}",
                                        fontSize = 8.5.sp,
                                        fontFamily = Term.mono,
                                        color = Term.text,
                                    )
                                    Text(
                                        "${action.title} · ${strings.contributionBodyPlaceholder}: " +
                                            action.bodyChars,
                                        fontSize = 8.5.sp,
                                        fontFamily = Term.mono,
                                        color = Term.text,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    if (action.draft) {
                                        Text(
                                            strings.contributionDraft,
                                            fontSize = 8.sp,
                                            fontFamily = Term.mono,
                                            color = Term.amber,
                                        )
                                    }
                                }
                                Spacer(Modifier.height(6.dp))
                                ActionButton(
                                    key = null,
                                    label = if (creating) {
                                        strings.contributionCreating
                                    } else {
                                        strings.contributionConfirm
                                    },
                                    primary = true,
                                    enabled = value.canCreate && canSubmit && !creating,
                                ) {
                                    create()
                                }
                            }

                            if (!value.canCreate) {
                                Spacer(Modifier.height(6.dp))
                                Text(
                                    blockText(value.block, strings) ?: "",
                                    fontSize = 8.5.sp,
                                    fontFamily = Term.mono,
                                    color = when (value.block) {
                                        ContributionBlock.ReadOnly -> Term.red
                                        else -> Term.amber
                                    },
                                )
                                when (value.block) {
                                    ContributionBlock.BranchMissing -> {
                                        Spacer(Modifier.height(4.dp))
                                        ActionButton(null, strings.contributionOpenPush) {
                                            onOpenPush()
                                        }
                                    }

                                    ContributionBlock.ReadOnly -> {
                                        Spacer(Modifier.height(4.dp))
                                        Text(
                                            strings.contributionReadOnlyHint,
                                            fontSize = 8.sp,
                                            fontFamily = Term.mono,
                                            color = Term.faint,
                                        )
                                        Spacer(Modifier.height(4.dp))
                                        val forkPage = value.forkUrl
                                        if (forkPage != null) {
                                            ActionButton(null, strings.contributionOpenFork) {
                                                open(forkPage)
                                            }
                                        } else {
                                            ActionButton(null, strings.contributionOpenRepo) {
                                                open(value.repository.htmlUrl)
                                            }
                                        }
                                    }

                                    ContributionBlock.MissingCreateCapability -> {
                                        Spacer(Modifier.height(4.dp))
                                        ActionButton(null, strings.contributionOpenAdapters) {
                                            onManageAccounts()
                                        }
                                    }

                                    else -> Unit
                                }
                            }

                            created?.let { pullRequest ->
                                Spacer(Modifier.height(10.dp))
                                SectionLabel(strings.contributionCreated)
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        "#${pullRequest.number} ${pullRequest.title}",
                                        fontSize = 9.sp,
                                        fontFamily = Term.mono,
                                        color = Term.green,
                                        modifier = Modifier.weight(1f),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        "[${strings.contributionOpen}]",
                                        fontSize = 8.5.sp,
                                        fontFamily = Term.mono,
                                        color = Term.greenDim,
                                        modifier = Modifier
                                            .clickable { open(pullRequest.url) }
                                            .a11yButton(strings.contributionOpen)
                                            .padding(horizontal = 2.dp),
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        "[${strings.contributionEdit}]",
                                        fontSize = 8.5.sp,
                                        fontFamily = Term.mono,
                                        color = Term.greenDim,
                                        modifier = Modifier
                                            .clickable { startEdit(pullRequest) }
                                            .a11yButton(strings.contributionEdit)
                                            .padding(horizontal = 2.dp),
                                    )
                                }
                                createdStatus?.let { status ->
                                    Spacer(Modifier.height(3.dp))
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            "${strings.contributionStatus}: " +
                                                "${pullRequestStateText(status.state, strings)} · " +
                                                "${strings.contributionMergeability}: " +
                                                "${mergeabilityText(status.mergeability, strings)} · " +
                                                "${strings.contributionChecks}: " +
                                                checksText(status.checks, strings),
                                            fontSize = 8.sp,
                                            fontFamily = Term.mono,
                                            color = Term.faint,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f),
                                        )
                                        Spacer(Modifier.width(6.dp))
                                        Text(
                                            "[${strings.contributionRefreshStatus}]",
                                            fontSize = 8.sp,
                                            fontFamily = Term.mono,
                                            color = if (refreshingStatus) Term.faint else Term.greenDim,
                                            modifier = Modifier
                                                .clickable { refreshCreatedStatus() }
                                                .a11yButton(strings.contributionRefreshStatus)
                                                .padding(horizontal = 2.dp),
                                        )
                                    }
                                    val checkCount = status.checksPassed +
                                        status.checksPending + status.checksFailed
                                    if (checkCount > 0) {
                                        Text(
                                            strings.contributionChecksCounts(
                                                status.checksPassed,
                                                status.checksPending,
                                                status.checksFailed,
                                            ),
                                            fontSize = 7.5.sp,
                                            fontFamily = Term.mono,
                                            color = Term.faint,
                                        )
                                    }
                                }
                                if (editing) {
                                    Spacer(Modifier.height(6.dp))
                                    SectionLabel(strings.contributionEdit)
                                    TermTextField(
                                        value = editTitle,
                                        onValueChange = {
                                            editTitle = it
                                            editPreview = null
                                        },
                                        placeholder = strings.contributionTitlePlaceholder,
                                    )
                                    Spacer(Modifier.height(5.dp))
                                    TermGrowingTextField(
                                        value = editBody,
                                        onValueChange = {
                                            editBody = it
                                            editPreview = null
                                        },
                                        placeholder = strings.contributionBodyPlaceholder,
                                        minLines = 2,
                                        maxLines = 4,
                                    )
                                    Spacer(Modifier.height(6.dp))
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        ActionButton(
                                            key = null,
                                            label = strings.contributionPreviewEdit,
                                            enabled = editTitle.isNotBlank() && !savingEdit,
                                        ) {
                                            buildEditPreview()
                                        }
                                        Spacer(Modifier.width(6.dp))
                                        ActionButton(
                                            key = null,
                                            label = strings.adapterCancel,
                                            enabled = !savingEdit,
                                        ) {
                                            editing = false
                                            editPreview = null
                                        }
                                    }
                                    editPreview?.let { action ->
                                        Spacer(Modifier.height(6.dp))
                                        Column(
                                            Modifier.fillMaxWidth()
                                                .background(Term.black)
                                                .padding(horizontal = 8.dp, vertical = 6.dp),
                                        ) {
                                            Text(
                                                "${action.method} ${action.path}",
                                                fontSize = 8.5.sp,
                                                fontFamily = Term.mono,
                                                color = Term.greenDim,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Text(
                                                "${action.title} · " +
                                                    "${strings.contributionBodyPlaceholder}: " +
                                                    action.bodyChars,
                                                fontSize = 8.5.sp,
                                                fontFamily = Term.mono,
                                                color = Term.text,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            if (action.draft) {
                                                Text(
                                                    strings.contributionDraft,
                                                    fontSize = 8.sp,
                                                    fontFamily = Term.mono,
                                                    color = Term.amber,
                                                )
                                            }
                                        }
                                        Spacer(Modifier.height(6.dp))
                                        ActionButton(
                                            key = null,
                                            label = if (savingEdit) {
                                                strings.contributionCreating
                                            } else {
                                                strings.contributionConfirmEdit
                                            },
                                            primary = true,
                                            enabled = !savingEdit,
                                        ) {
                                            saveEdit()
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (stale) {
                Spacer(Modifier.height(6.dp))
                Text(
                    strings.contributionStaleHint,
                    fontSize = 8.sp,
                    fontFamily = Term.mono,
                    color = Term.amber,
                )
            }
            failure?.let { error ->
                Spacer(Modifier.height(8.dp))
                ProviderError(error) { failure = null }
            }
            notice?.let { message ->
                Spacer(Modifier.height(6.dp))
                Text(
                    message,
                    fontSize = 8.5.sp,
                    fontFamily = Term.mono,
                    color = Term.amber,
                )
            }

            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                ActionButton(
                    key = null,
                    label = strings.contributionRefresh,
                    enabled = binding != null && status?.usesProviderApi == true && !loading,
                ) {
                    reload += 1
                }
                Spacer(Modifier.width(6.dp))
                ActionButton(null, "CLOSE") { close() }
            }
        }
    }
}

@Composable
private fun AccountChoice(
    label: String,
    selected: Boolean,
    warning: Boolean,
    onClick: () -> Unit,
) {
    Text(
        "[$label]",
        fontSize = 8.sp,
        fontFamily = Term.mono,
        color = when {
            selected -> Term.green
            warning -> Term.red
            else -> Term.faint
        },
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier
            .clickable { onClick() }
            .a11yButton(label = label, selected = selected)
            .padding(horizontal = 2.dp, vertical = 1.dp),
    )
}

@Composable
private fun GlossaryLine(term: String, text: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 1.dp)) {
        Text(
            term,
            fontSize = 8.sp,
            fontFamily = Term.mono,
            color = Term.cyan,
            modifier = Modifier.width(74.dp),
        )
        Text(
            text,
            fontSize = 8.sp,
            fontFamily = Term.mono,
            color = Term.faint,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun InfoRow(
    label: String,
    value: String,
    color: Color = Term.text,
) {
    Row(Modifier.fillMaxWidth().padding(vertical = 1.dp)) {
        Text(
            label,
            fontSize = 8.sp,
            fontFamily = Term.mono,
            color = Term.faint,
            modifier = Modifier.width(132.dp),
        )
        Text(
            value.ifBlank { "—" },
            fontSize = 8.5.sp,
            fontFamily = Term.mono,
            color = color,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun ProviderError(error: ForgeError, onDismiss: () -> Unit) {
    val strings = LocalStrings.current
    Column(
        Modifier.fillMaxWidth()
            .background(Term.red.copy(alpha = 0.12f))
            .padding(horizontal = 8.dp, vertical = 6.dp),
    ) {
        Row(verticalAlignment = Alignment.Top) {
            Text(
                "[!]",
                fontSize = 9.sp,
                fontFamily = Term.mono,
                fontWeight = FontWeight.Bold,
                color = Term.red,
            )
            Spacer(Modifier.width(6.dp))
            Text(
                errorText(error),
                fontSize = 8.5.sp,
                fontFamily = Term.mono,
                color = Term.text,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(6.dp))
            Text(
                "[x]",
                fontSize = 8.5.sp,
                fontFamily = Term.mono,
                color = Term.faint,
                modifier = Modifier
                    .clickable { onDismiss() }
                    .a11yButton(strings.a11yDismiss)
                    .padding(horizontal = 2.dp),
            )
        }
        error.retryAfterSeconds?.let { seconds ->
            Text(
                "${strings.contributionRetryIn} ${seconds}s",
                fontSize = 8.sp,
                fontFamily = Term.mono,
                color = Term.amber,
            )
        }
    }
}

private fun accountLabel(connection: ForgeConnection): String {
    val name = connection.displayName.ifBlank { connection.account }
    return "$name @ ${connection.host}"
}

private fun errorText(error: ForgeError): String =
    error.detail?.takeIf { it.isNotBlank() }?.let { "${error.message}: $it" } ?: error.message

private fun kindText(kind: ContributionKind, strings: Strings): String = when (kind) {
    ContributionKind.Own -> strings.contributionKindOwn
    ContributionKind.Collaborator -> strings.contributionKindCollaborator
    ContributionKind.Fork -> strings.contributionKindFork
    ContributionKind.ReadOnly -> strings.contributionKindReadOnly
    ContributionKind.Unknown -> strings.contributionKindUnknown
}

private fun kindColor(kind: ContributionKind): Color = when (kind) {
    ContributionKind.Own -> Term.green
    ContributionKind.Collaborator -> Term.cyan
    ContributionKind.Fork -> Term.amber
    ContributionKind.ReadOnly -> Term.red
    ContributionKind.Unknown -> Term.faint
}

private fun confidenceText(
    confidence: ContributionConfidence,
    strings: Strings,
): String = when (confidence) {
    ContributionConfidence.Confirmed -> strings.contributionConfidenceConfirmed
    ContributionConfidence.Probable -> strings.contributionConfidenceProbable
    ContributionConfidence.Unknown -> strings.contributionConfidenceUnknown
}

private fun bindingStateText(state: ForgeBindingState, strings: Strings): String = when (state) {
    ForgeBindingState.Active -> strings.adapterStatusActive
    ForgeBindingState.PushOnly -> strings.adapterStatusPushOnly
    ForgeBindingState.Inactive -> strings.adapterStatusInactive
    ForgeBindingState.ConnectionMissing -> strings.adapterStatusConnectionMissing
    ForgeBindingState.ConnectionDisabled -> strings.adapterStatusConnectionDisabled
    ForgeBindingState.ConnectionExpired -> strings.adapterStatusConnectionExpired
    ForgeBindingState.ConnectionError -> strings.adapterStatusConnectionError
    ForgeBindingState.ProviderUnknown -> strings.adapterStatusProviderUnknown
    ForgeBindingState.NoCapabilities -> strings.adapterStatusNoCapabilities
    ForgeBindingState.RemoteMissing -> strings.adapterStatusRemoteMissing
    ForgeBindingState.RemoteChanged -> strings.adapterStatusRemoteChanged
}

private fun blockText(block: ContributionBlock, strings: Strings): String? = when (block) {
    ContributionBlock.None -> null
    ContributionBlock.NoTarget -> strings.contributionBlockNoTarget
    ContributionBlock.ReadOnly -> strings.contributionReadOnly
    ContributionBlock.UnknownState -> strings.contributionBlockUnknown
    ContributionBlock.MissingCreateCapability -> strings.contributionBlockNoCapability
    ContributionBlock.InvalidBranch -> strings.contributionBlockInvalidBranch
    ContributionBlock.SameBranch -> strings.contributionBlockSameBranch
    ContributionBlock.BranchMissing -> strings.contributionBlockBranchMissing
    ContributionBlock.ExistingOpen -> strings.contributionBlockExisting
}

private fun pullRequestStateText(state: ForgePullRequestState, strings: Strings): String =
    when (state) {
        ForgePullRequestState.Open -> strings.contributionPrOpen
        ForgePullRequestState.Draft -> strings.contributionPrDraft
        ForgePullRequestState.Merged -> strings.contributionPrMerged
        ForgePullRequestState.Closed -> strings.contributionPrClosed
    }

private fun mergeabilityText(value: ForgeMergeability, strings: Strings): String =
    when (value) {
        ForgeMergeability.Mergeable -> strings.contributionMergeable
        ForgeMergeability.Conflicting -> strings.contributionConflicting
        ForgeMergeability.Blocked -> strings.contributionBlocked
        ForgeMergeability.Unknown -> strings.contributionStatusUnknown
    }

private fun checksText(value: ForgeChecksState, strings: Strings): String = when (value) {
    ForgeChecksState.Passing -> strings.contributionChecksPassing
    ForgeChecksState.Pending -> strings.contributionChecksPending
    ForgeChecksState.Failing -> strings.contributionChecksFailing
    ForgeChecksState.Unknown -> strings.contributionStatusUnknown
}

private fun stateColor(state: ForgePullRequestState): Color = when (state) {
    ForgePullRequestState.Open, ForgePullRequestState.Draft -> Term.amber
    ForgePullRequestState.Merged -> Term.green
    ForgePullRequestState.Closed -> Term.faint
}
