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
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.baconana.mybeautifulgit_chan.domain.forge.AdapterMode
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeAccounts
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeCapability
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeCapabilityBlock
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeCapabilityEntry
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeProviders
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeRemoteState
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeConnection
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeConnectionState
import org.baconana.mybeautifulgit_chan.domain.forge.ForgeBindingState
import org.baconana.mybeautifulgit_chan.domain.forge.RepoAdapterBinding
import org.baconana.mybeautifulgit_chan.domain.forge.adoptProviderDefault
import org.baconana.mybeautifulgit_chan.domain.forge.defaultForRemote
import org.baconana.mybeautifulgit_chan.domain.forge.errorOrNull
import org.baconana.mybeautifulgit_chan.domain.forge.planAdapterBinding
import org.baconana.mybeautifulgit_chan.domain.forge.remoteState
import org.baconana.mybeautifulgit_chan.domain.forge.resolveBinding
import org.baconana.mybeautifulgit_chan.domain.forge.valueOrNull
import org.baconana.mybeautifulgit_chan.forge.ForgeApiClient
import org.baconana.mybeautifulgit_chan.forge.GitHubAdapter
import org.baconana.mybeautifulgit_chan.forge.GitLabAdapter
import org.baconana.mybeautifulgit_chan.forge.JdkForgeHttpClient
import org.baconana.mybeautifulgit_chan.platform.AccountRepositoryUsage
import org.baconana.mybeautifulgit_chan.platform.AccountUsage
import org.baconana.mybeautifulgit_chan.domain.parseRemoteUrl
import org.baconana.mybeautifulgit_chan.platform.AdapterSettings
import org.baconana.mybeautifulgit_chan.platform.ForgeAccountManager
import org.baconana.mybeautifulgit_chan.ui.mockup.SectionLabel
import org.baconana.mybeautifulgit_chan.ui.mockup.Term

/**
 * Binding editor: mode, capabilities and the repository-local activation.
 *
 * A binding is not a connection. A global account only becomes usable in this
 * repository when the binding is active; every capability row stays visible,
 * including the ones the provider cannot support, with a reason instead of a
 * silent disappearance. In `Full` mode dangerous capabilities stay off until
 * they are confirmed separately.
 */
@Composable
fun AdapterBindingDialog(
    controller: RepoController,
    onDismiss: () -> Unit,
) {
    val strings = LocalStrings.current
    val initial = remember(controller.repository.root) { controller.loadAdapterSettings() }
    var settings by remember(controller.repository.root) { mutableStateOf(initial) }
    var accounts by remember(controller.repository.root) {
        mutableStateOf(controller.loadForgeAccounts())
    }
    val repositoryName = remember(controller.repository.root) {
        File(controller.repository.root).name.ifBlank { controller.repository.root }
    }
    val knownUsage = remember(
        controller.repository.root,
        accounts.connections.map { it.id },
    ) {
        AccountUsage.known(excludeRoot = controller.repository.root)
    }

    val latest by rememberUpdatedState(settings)
    LaunchedEffect(settings) {
        delay(400)
        withContext(Dispatchers.IO) { controller.saveAdapterSettings(latest) }
    }

    fun update(binding: RepoAdapterBinding) {
        settings = settings.copy(
            bindings = settings.bindings.map { if (it.id == binding.id) binding else it },
        )
    }

    fun addBinding(remote: String) {
        settings = settings.copy(
            bindings = settings.bindings + RepoAdapterBinding(
                id = "binding-${UUID.randomUUID().toString().take(8)}",
                connectionId = accounts.defaultForRemote(controller.remoteUrls[remote])?.id,
                remote = remote,
                remoteIdentity = controller.remoteUrls[remote]?.let { parseRemoteUrl(it).fullName },
                mode = AdapterMode.PushOnly,
                active = false,
            ),
        )
    }

    fun adoptDefault(connection: ForgeConnection) {
        settings = settings.copy(
            bindings = settings.bindings.map { binding ->
                binding.adoptProviderDefault(connection, controller.remoteUrls[binding.remote])
            },
        )
    }

    fun close() {
        controller.saveAdapterSettings(settings)
        onDismiss()
    }

    DialogShell(
        title = strings.adapterTitle,
        width = 860.dp,
        onDismiss = ::close,
    ) {
        Column(
            Modifier.fillMaxWidth().heightIn(max = 600.dp)
                .verticalScroll(rememberScrollState()),
        ) {
            Text(
                strings.adapterIntro,
                fontSize = 8.5.sp,
                fontFamily = Term.mono,
                color = Term.faint,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                strings.adapterSteps,
                fontSize = 8.5.sp,
                fontFamily = Term.mono,
                color = Term.greenDim,
            )

            Spacer(Modifier.height(12.dp))
            ProviderAccountsSection(
                accounts = accounts,
                onChanged = { accounts = it },
                onSetDefault = ::adoptDefault,
                usageFor = { connectionId ->
                    val live = settings.bindings.filter { it.connectionId == connectionId }
                    val current = live.takeIf { it.isNotEmpty() }?.let { matches ->
                        AccountRepositoryUsage(
                            name = repositoryName,
                            path = controller.repository.root,
                            bindingCount = matches.size,
                            activeBindings = matches.count { it.active },
                        )
                    }
                    (listOfNotNull(current) + knownUsage[connectionId].orEmpty())
                        .distinctBy { it.path }
                },
            )

            Spacer(Modifier.height(16.dp))
            SectionLabel(strings.adapterBindings)
            if (settings.bindings.isEmpty()) {
                Spacer(Modifier.height(4.dp))
                Text(
                    strings.adapterNoBindings,
                    fontSize = 8.5.sp,
                    fontFamily = Term.mono,
                    color = Term.faint,
                )
            }
            settings.bindings.forEach { binding ->
                Spacer(Modifier.height(8.dp))
                BindingEditor(
                    binding = binding,
                    accounts = accounts,
                    remoteUrl = controller.remoteUrls[binding.remote],
                    availableRemotes = controller.remotes,
                    onChange = ::update,
                    onRemove = {
                        settings = settings.copy(
                            bindings = settings.bindings.filterNot { it.id == binding.id },
                        )
                    },
                )
            }

            Spacer(Modifier.height(12.dp))
            ApiSettingsSection(settings) { settings = it }

            Spacer(Modifier.height(12.dp))
            // Several bindings may point at one remote, for example two accounts.
            // The user picks the exact binding later on the publish target.
            val available = controller.remotes
            if (controller.remotes.isEmpty()) {
                Text(
                    strings.publishNoRemotes,
                    fontSize = 8.5.sp,
                    fontFamily = Term.mono,
                    color = Term.faint,
                )
            } else if (available.isNotEmpty()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        strings.adapterAddBinding,
                        fontSize = 8.5.sp,
                        fontFamily = Term.mono,
                        color = Term.greenDim,
                    )
                    Spacer(Modifier.width(8.dp))
                    available.take(8).forEach { remote ->
                        Text(
                            "[$remote]",
                            fontSize = 8.5.sp,
                            fontFamily = Term.mono,
                            color = Term.cyan,
                            modifier = Modifier
                                .clickable { addBinding(remote) }
                                .a11yButton(label = remote)
                                .padding(horizontal = 3.dp),
                        )
                    }
                }
            }

            Spacer(Modifier.height(16.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                ActionButton(null, "CLOSE") { close() }
            }
        }
    }
}

@Composable
private fun BindingEditor(
    binding: RepoAdapterBinding,
    accounts: ForgeAccounts,
    remoteUrl: String?,
    availableRemotes: List<String>,
    onChange: (RepoAdapterBinding) -> Unit,
    onRemove: () -> Unit,
) {
    val strings = LocalStrings.current
    // The status is the single source of truth: connected is not active, and a
    // disabled/expired/error connection must be visible even when a mode is set.
    val remoteState = binding.remoteState(remoteUrl)
    val currentIdentity = remoteUrl?.let { parseRemoteUrl(it).fullName }
    val status = accounts.resolveBinding(binding, remoteState = remoteState)
    val connection = status.connection
    val provider = status.provider
    val plan = planAdapterBinding(
        mode = binding.mode,
        selected = binding.capabilities,
        supported = provider?.capabilities ?: emptySet(),
        confirmed = binding.confirmedCapabilities,
    )

    fun toggleCapability(entry: ForgeCapabilityEntry) {
        when {
            binding.mode == AdapterMode.Selected -> {
                val next = if (entry.capability in binding.capabilities) {
                    binding.capabilities - entry.capability
                } else {
                    binding.capabilities + entry.capability
                }
                onChange(binding.copy(capabilities = next))
            }
            binding.mode == AdapterMode.Full && entry.capability.requiresConfirmation -> {
                val next = if (entry.capability in binding.confirmedCapabilities) {
                    binding.confirmedCapabilities - entry.capability
                } else {
                    binding.confirmedCapabilities + entry.capability
                }
                onChange(binding.copy(confirmedCapabilities = next))
            }
        }
    }

    Column(
        Modifier.fillMaxWidth()
            .background(Term.black.copy(alpha = 0.35f))
            .padding(horizontal = 8.dp, vertical = 7.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "[${if (binding.active) "x" else " "}]",
                fontSize = 9.sp,
                fontFamily = Term.mono,
                color = if (binding.active) Term.green else Term.faint,
                modifier = Modifier
                    .clickable { onChange(binding.copy(active = !binding.active)) }
                    .a11yButton(label = strings.adapterActive, selected = binding.active)
                    .padding(horizontal = 2.dp),
            )
            Spacer(Modifier.width(4.dp))
            Text(
                binding.remote,
                fontSize = 9.5.sp,
                fontFamily = Term.mono,
                fontWeight = FontWeight.SemiBold,
                color = Term.cyan,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.width(5.dp))
            Text(
                "#${binding.id.takeLast(4)}",
                fontSize = 7.5.sp,
                fontFamily = Term.mono,
                color = Term.faint,
            )
            Spacer(Modifier.width(7.dp))
            Text(
                strings.adapterActive,
                fontSize = 8.sp,
                fontFamily = Term.mono,
                color = if (binding.active) Term.greenDim else Term.faint,
            )
            Spacer(Modifier.weight(1f))
            Text(
                "[x] ${strings.adapterRemove}",
                fontSize = 8.sp,
                fontFamily = Term.mono,
                color = Term.red,
                modifier = Modifier
                    .clickable { onRemove() }
                    .a11yButton(strings.adapterRemove)
                    .padding(horizontal = 3.dp),
            )
        }

        Spacer(Modifier.height(4.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "STATUS",
                fontSize = 8.sp,
                fontFamily = Term.mono,
                color = Term.faint,
            )
            Spacer(Modifier.width(6.dp))
            Text(
                statusText(status.state, strings),
                fontSize = 8.5.sp,
                fontFamily = Term.mono,
                color = when (status.state) {
                    ForgeBindingState.Active -> Term.green
                    ForgeBindingState.PushOnly -> Term.faint
                    ForgeBindingState.Inactive,
                    ForgeBindingState.NoCapabilities,
                    -> Term.amber
                    else -> Term.red
                },
            )
            if (status.pendingConfirmation.isNotEmpty()) {
                Spacer(Modifier.width(8.dp))
                Text(
                    "${strings.adapterStatusPending}: ${status.pendingConfirmation.size}",
                    fontSize = 8.sp,
                    fontFamily = Term.mono,
                    color = Term.amber,
                )
            }
        }
        if (remoteState == ForgeRemoteState.Missing) {
            Spacer(Modifier.height(3.dp))
            Text(
                strings.adapterRemoteMissingHint,
                fontSize = 8.sp,
                fontFamily = Term.mono,
                color = Term.amber,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (availableRemotes.isNotEmpty()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    availableRemotes.take(5).forEach { remote ->
                        Text(
                            "[${strings.adapterRemoteUse} $remote]",
                            fontSize = 8.sp,
                            fontFamily = Term.mono,
                            color = Term.cyan,
                            modifier = Modifier
                                .clickable { onChange(binding.copy(remote = remote)) }
                                .a11yButton(remote)
                                .padding(horizontal = 3.dp),
                        )
                    }
                }
            }
        }
        if (binding.mode != AdapterMode.PushOnly && remoteState == ForgeRemoteState.Changed) {
            Spacer(Modifier.height(3.dp))
            Text(
                strings.adapterRemoteChangedHint,
                fontSize = 8.sp,
                fontFamily = Term.mono,
                color = Term.amber,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            currentIdentity?.let { identity ->
                Text(
                    "[${strings.adapterConfirmRemote} $identity]",
                    fontSize = 8.sp,
                    fontFamily = Term.mono,
                    color = Term.cyan,
                    modifier = Modifier
                        .clickable {
                            onChange(binding.copy(remoteIdentity = identity))
                        }
                        .a11yButton(strings.adapterConfirmRemote)
                        .padding(vertical = 1.dp),
                )
            }
        }

        Spacer(Modifier.height(5.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "${strings.adapterAccount}:",
                fontSize = 8.sp,
                fontFamily = Term.mono,
                color = Term.faint,
            )
            Spacer(Modifier.width(6.dp))
            AccountChoice(
                label = strings.adapterNoConnection,
                selected = binding.connectionId == null,
            ) { onChange(binding.copy(connectionId = null)) }
            accounts.connections.take(4).forEach { candidate ->
                Spacer(Modifier.width(5.dp))
                AccountChoice(
                    label = accountLabel(candidate),
                    selected = connection?.id == candidate.id,
                ) { onChange(binding.copy(connectionId = candidate.id)) }
            }
        }
        if (binding.connectionId == null && accounts.connections.isNotEmpty()) {
            Spacer(Modifier.height(3.dp))
            Text(
                strings.adapterSelectAccountHint,
                fontSize = 8.sp,
                fontFamily = Term.mono,
                color = Term.amber,
            )
        }

        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(strings.adapterModeLabel, fontSize = 8.sp, fontFamily = Term.mono, color = Term.faint)
            Spacer(Modifier.width(6.dp))
            AdapterMode.entries.forEach { mode ->
                Text(
                    "[${mode.name}]",
                    fontSize = 8.5.sp,
                    fontFamily = Term.mono,
                    color = when {
                        binding.mode == mode -> Term.green
                        else -> Term.faint
                    },
                    modifier = Modifier
                        .clickable { onChange(modeChange(binding, mode, plan.capabilities)) }
                        .a11yButton(
                            label = mode.name,
                            selected = binding.mode == mode,
                        )
                        .padding(horizontal = 3.dp),
                )
            }
        }
        Text(
            when (binding.mode) {
                AdapterMode.PushOnly -> strings.adapterPushOnlyHint
                AdapterMode.Selected -> strings.adapterSelectedHint
                AdapterMode.Full -> strings.adapterFullHint
            },
            fontSize = 8.sp,
            fontFamily = Term.mono,
            color = Term.faint,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )

        Spacer(Modifier.height(6.dp))
        SectionLabel(strings.adapterCapabilities)
        Spacer(Modifier.height(2.dp))
        plan.entries.forEach { entry ->
            CapabilityRow(
                entry = entry,
                mode = binding.mode,
                providerAvailable = provider != null,
                effectiveCapabilities = status.capabilities,
                onClick = { toggleCapability(entry) },
            )
        }
    }
}

@Composable
private fun AccountChoice(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Text(
        "[${if (selected) "x" else " "}] $label",
        fontSize = 8.sp,
        fontFamily = Term.mono,
        color = if (selected) Term.green else Term.faint,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier
            .clickable { onClick() }
            .a11yButton(label = label, selected = selected)
            .padding(vertical = 1.dp),
    )
}

@Composable
private fun CapabilityRow(
    entry: ForgeCapabilityEntry,
    mode: AdapterMode,
    providerAvailable: Boolean,
    effectiveCapabilities: Set<ForgeCapability>,
    onClick: () -> Unit,
) {
    val strings = LocalStrings.current
    // A selected row is not an enabled row: only capabilities resolved by
    // resolveAdapterBinding may look switched on in this repository.
    val effective = entry.capability in effectiveCapabilities
    val supportedRow = entry.blocked != ForgeCapabilityBlock.Unsupported &&
        entry.blocked != ForgeCapabilityBlock.Dependency
    val clickable = providerAvailable && supportedRow && when (mode) {
        AdapterMode.PushOnly -> false
        AdapterMode.Full -> entry.capability.requiresConfirmation
        AdapterMode.Selected -> entry.blocked == ForgeCapabilityBlock.None ||
            entry.blocked == ForgeCapabilityBlock.NotSelected
    }
    val marker = when {
        effective -> "[x]"
        entry.blocked == ForgeCapabilityBlock.NeedsConfirmation -> "[!]"
        else -> "[ ]"
    }
    // "not supported by this provider" must never be shown when the real
    // reason is that no provider is resolved yet: push-only wins first.
    val reason = when {
        entry.blocked == ForgeCapabilityBlock.PushOnly -> strings.adapterReasonPushOnly
        !providerAvailable -> strings.adapterReasonNoAccount
        entry.blocked == ForgeCapabilityBlock.Unsupported -> strings.adapterReasonUnsupported
        entry.blocked == ForgeCapabilityBlock.Dependency -> strings.adapterReasonDependency
        entry.blocked == ForgeCapabilityBlock.NeedsConfirmation -> strings.adapterReasonConfirmation
        entry.enabled && !effective -> strings.adapterReasonNotEffective
        else -> null
    }

    Row(
        Modifier.fillMaxWidth()
            .then(
                if (clickable) {
                    Modifier
                        .clickable { onClick() }
                        .a11yButton(
                            label = capabilityLabel(entry.capability, strings),
                            selected = effective,
                        )
                } else {
                    Modifier
                },
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            marker,
            fontSize = 8.5.sp,
            fontFamily = Term.mono,
            color = when {
                effective -> Term.green
                entry.blocked == ForgeCapabilityBlock.NeedsConfirmation -> Term.amber
                else -> Term.faint
            },
            modifier = Modifier.width(20.dp),
        )
        Text(
            capabilityLabel(entry.capability, strings),
            fontSize = 8.5.sp,
            fontFamily = Term.mono,
            color = if (effective) Term.text else Term.faint,
        )
        if (entry.capability.requiresConfirmation) {
            Spacer(Modifier.width(6.dp))
            Text(
                "[${strings.adapterDangerous}]",
                fontSize = 8.sp,
                fontFamily = Term.mono,
                color = if (effective) Term.red else Term.amber,
            )
        }
        reason?.let { text ->
            Spacer(Modifier.width(8.dp))
            Text(
                text,
                fontSize = 8.sp,
                fontFamily = Term.mono,
                color = Term.faint,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

private fun modeChange(
    binding: RepoAdapterBinding,
    mode: AdapterMode,
    currentCapabilities: Set<ForgeCapability>,
): RepoAdapterBinding {
    if (binding.mode == mode) return binding
    val selected = when {
        mode != AdapterMode.Selected -> binding.capabilities
        binding.mode == AdapterMode.Full -> currentCapabilities
        else -> binding.capabilities
    }
    return binding.copy(
        mode = mode,
        capabilities = selected,
        // Entering or leaving Full always starts without dangerous consent.
        confirmedCapabilities = emptySet(),
    )
}

private fun statusText(
    state: ForgeBindingState,
    strings: org.baconana.mybeautifulgit_chan.i18n.Strings,
): String = when (state) {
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

/**
 * Global provider accounts. Connecting stores metadata plus an encrypted token
 * only: it never enables a repository binding, and Git push keeps its own
 * credentials. Re-auth and removal act on the global account.
 */
@Composable
private fun ProviderAccountsSection(
    accounts: ForgeAccounts,
    onChanged: (ForgeAccounts) -> Unit,
    onSetDefault: (ForgeConnection) -> Unit,
    usageFor: (String) -> List<AccountRepositoryUsage>,
) {
    val strings = LocalStrings.current
    val manager = remember { ForgeAccountManager() }
    val scope = rememberCoroutineScope()
    var formOpen by remember { mutableStateOf(false) }
    var providerId by remember { mutableStateOf(ForgeProviders.GitHub.id) }
    var accountName by remember { mutableStateOf("") }
    var displayName by remember { mutableStateOf("") }
    var token by remember { mutableStateOf("") }
    var reauthId by remember { mutableStateOf<String?>(null) }
    var reauthToken by remember { mutableStateOf("") }
    var removeConfirmId by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val provider = ForgeProviders.byId(providerId) ?: ForgeProviders.GitHub

    fun perform(action: suspend () -> Unit, onSuccess: () -> Unit = {}) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            try {
                withContext(Dispatchers.IO) { action() }
                onChanged(manager.accounts())
                onSuccess()
            } catch (failure: Throwable) {
                error = strings.adapterAccountActionFailed
            } finally {
                busy = false
            }
        }
    }

    fun connect() {
        when {
            accountName.isBlank() -> {
                error = strings.adapterAccountRequired
                return
            }
            token.isBlank() -> {
                error = strings.adapterTokenRequired
                return
            }
        }
        val name = accountName.trim()
        val display = displayName.trim()
        val secret = token
        perform(
            action = {
                manager.connect(
                    providerId = provider.id,
                    host = provider.hosts.first(),
                    account = name,
                    token = secret,
                    displayName = display,
                )
            },
            onSuccess = {
                formOpen = false
                accountName = ""
                displayName = ""
                token = ""
            },
        )
    }

    fun verify(connection: ForgeConnection) {
        if (busy) return
        val token = manager.tokenFor(connection.id)
        if (token.isNullOrBlank()) {
            error = strings.adapterTokenRequired
            return
        }
        busy = true
        error = null
        scope.launch {
            try {
                val identity = withContext(Dispatchers.IO) {
                    val client = ForgeApiClient(JdkForgeHttpClient())
                    try {
                        val outcome = when (connection.providerId) {
                            ForgeProviders.GitHub.id ->
                                GitHubAdapter(client) { manager.tokenFor(it.id) }.verify(connection, token)
                            ForgeProviders.GitLab.id ->
                                GitLabAdapter(client) { manager.tokenFor(it.id) }.verify(connection, token)
                            else -> null
                        } ?: throw IllegalStateException("Unknown provider")
                        outcome.valueOrNull()
                            ?: throw IllegalStateException(outcome.errorOrNull()?.message)
                    } finally {
                        client.close()
                    }
                }
                manager.markVerified(
                    connection.id,
                    account = identity.login,
                    scopes = identity.scopes.takeIf { it.isNotEmpty() },
                )
                onChanged(manager.accounts())
            } catch (_: Throwable) {
                error = strings.adapterVerifyFailed
            } finally {
                busy = false
            }
        }
    }

    fun reauthenticate(connection: ForgeConnection) {
        if (reauthToken.isBlank()) {
            error = strings.adapterTokenRequired
            return
        }
        val secret = reauthToken
        perform(
            action = { manager.reauthenticate(connection.id, secret) },
            onSuccess = {
                reauthId = null
                reauthToken = ""
            },
        )
    }

    Column(Modifier.fillMaxWidth()) {
        SectionLabel(strings.adapterAccounts)
        Spacer(Modifier.height(3.dp))
        Text(
            strings.adapterAccountsHint,
            fontSize = 8.sp,
            fontFamily = Term.mono,
            color = Term.faint,
        )
        if (accounts.connections.isEmpty()) {
            Spacer(Modifier.height(4.dp))
            Text(
                strings.adapterNoAccounts,
                fontSize = 8.5.sp,
                fontFamily = Term.mono,
                color = Term.amber,
            )
        }
        val duplicateHost = accounts.connections
            .groupBy { it.host.lowercase() }
            .any { (_, sameHost) -> sameHost.size > 1 }
        if (duplicateHost) {
            Spacer(Modifier.height(4.dp))
            Text(
                strings.adapterSharedHostWarning,
                fontSize = 8.sp,
                fontFamily = Term.mono,
                color = Term.amber,
            )
        }
        accounts.connections.forEach { connection ->
            val activeHere = accounts.activeFor(connection.providerId)?.id == connection.id
            val stateText = when {
                !connection.enabled -> strings.adapterConnectionDisabled
                connection.state == ForgeConnectionState.Verified -> strings.adapterConnectionVerified
                connection.state == ForgeConnectionState.Expired -> strings.adapterConnectionExpired
                connection.state == ForgeConnectionState.Error -> strings.adapterConnectionError
                else -> strings.adapterConnectionConfigured
            }
            val stateColor = when {
                !connection.enabled -> Term.faint
                connection.state == ForgeConnectionState.Verified -> Term.green
                connection.state == ForgeConnectionState.Expired -> Term.amber
                connection.state == ForgeConnectionState.Error -> Term.red
                else -> Term.dim
            }
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    accountLabel(connection),
                    fontSize = 8.5.sp,
                    fontFamily = Term.mono,
                    color = Term.cyan,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (activeHere) {
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "[${strings.adapterAccountActive}]",
                        fontSize = 8.sp,
                        fontFamily = Term.mono,
                        color = Term.green,
                    )
                }
                Spacer(Modifier.width(8.dp))
                Text(
                    stateText,
                    fontSize = 8.sp,
                    fontFamily = Term.mono,
                    color = stateColor,
                )
                Spacer(Modifier.weight(1f))
                if (!activeHere) {
                    Text(
                        "[${strings.adapterUseAccount}]",
                        fontSize = 8.sp,
                        fontFamily = Term.mono,
                        color = Term.cyan,
                        modifier = Modifier
                            .clickable {
                                perform({ manager.setActive(connection.providerId, connection.id) }) {
                                    onSetDefault(connection)
                                }
                            }
                            .a11yButton(strings.adapterUseAccount)
                            .padding(horizontal = 3.dp),
                    )
                }
                Text(
                    "[${if (connection.enabled) strings.adapterPause else strings.adapterResume}]",
                    fontSize = 8.sp,
                    fontFamily = Term.mono,
                    color = Term.amber,
                    modifier = Modifier
                        .clickable {
                            perform({ manager.setEnabled(connection.id, !connection.enabled) })
                        }
                        .a11yButton(
                            if (connection.enabled) strings.adapterPause else strings.adapterResume,
                        )
                        .padding(horizontal = 3.dp),
                )
                Text(
                    "[${strings.adapterVerify}]",
                    fontSize = 8.sp,
                    fontFamily = Term.mono,
                    color = Term.cyan,
                    modifier = Modifier
                        .clickable { verify(connection) }
                        .a11yButton(strings.adapterVerify)
                        .padding(horizontal = 3.dp),
                )
                Text(
                    "[${strings.adapterReauth}]",
                    fontSize = 8.sp,
                    fontFamily = Term.mono,
                    color = Term.amber,
                    modifier = Modifier
                        .clickable {
                            reauthId = connection.id
                            reauthToken = ""
                            removeConfirmId = null
                            error = null
                        }
                        .a11yButton(strings.adapterReauth)
                        .padding(horizontal = 3.dp),
                )
                val confirming = removeConfirmId == connection.id
                Text(
                    "[${if (confirming) strings.adapterRemoveConfirm else strings.adapterRemove}]",
                    fontSize = 8.sp,
                    fontFamily = Term.mono,
                    color = if (confirming) Term.red else Term.faint,
                    modifier = Modifier
                        .clickable {
                            if (confirming) {
                                removeConfirmId = null
                                perform({ manager.remove(connection.id) })
                            } else {
                                removeConfirmId = connection.id
                                reauthId = null
                                error = null
                            }
                        }
                        .a11yButton(
                            if (confirming) strings.adapterRemoveConfirm else strings.adapterRemove,
                        )
                        .padding(horizontal = 3.dp),
                )
            }
            Text(
                if (connection.scopes.isEmpty()) {
                    strings.adapterScopesUnknown
                } else {
                    "scopes: ${connection.scopes.joinToString(", ")}"
                },
                fontSize = 7.5.sp,
                fontFamily = Term.mono,
                color = Term.faint,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 2.dp, top = 1.dp),
            )
            val usage = usageFor(connection.id)
            Text(
                strings.adapterUsedBy(usage.size),
                fontSize = 7.5.sp,
                fontFamily = Term.mono,
                color = Term.faint,
                modifier = Modifier.padding(start = 2.dp, top = 1.dp),
            )
            Text(
                strings.adapterUsedByHint,
                fontSize = 7.5.sp,
                fontFamily = Term.mono,
                color = Term.faint,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 2.dp),
            )
            usage.forEach { repository ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth().padding(start = 12.dp),
                ) {
                    Text(
                        repository.name,
                        fontSize = 7.5.sp,
                        fontFamily = Term.mono,
                        color = Term.dim,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        repository.path,
                        fontSize = 7.5.sp,
                        fontFamily = Term.mono,
                        color = Term.faint,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (repository.activeBindings == 0) {
                        Spacer(Modifier.width(4.dp))
                        Text(
                            "[${strings.adapterStatusInactive}]",
                            fontSize = 7.5.sp,
                            fontFamily = Term.mono,
                            color = Term.amber,
                        )
                    }
                }
            }
            if (reauthId == connection.id) {
                Spacer(Modifier.height(4.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TermTextField(
                        value = reauthToken,
                        onValueChange = { reauthToken = it },
                        placeholder = strings.adapterTokenField,
                        secret = true,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(6.dp))
                    ActionButton(
                        key = null,
                        label = strings.adapterSaveToken,
                        primary = true,
                        enabled = !busy,
                    ) { reauthenticate(connection) }
                    Spacer(Modifier.width(6.dp))
                    ActionButton(key = null, label = strings.adapterCancel) {
                        reauthId = null
                        reauthToken = ""
                    }
                }
                Spacer(Modifier.height(3.dp))
                Text(
                    tokenScopeHint(connection.providerId, strings),
                    fontSize = 7.5.sp,
                    fontFamily = Term.mono,
                    color = Term.faint,
                )
            }
        }

        Spacer(Modifier.height(8.dp))
        Text(
            if (formOpen) strings.adapterConnectAccountHide else strings.adapterConnectAccount,
            fontSize = 8.5.sp,
            fontFamily = Term.mono,
            color = Term.greenDim,
            modifier = Modifier
                .clickable {
                    formOpen = !formOpen
                    error = null
                    reauthId = null
                    removeConfirmId = null
                }
                .a11yButton(strings.adapterConnectAccount)
                .padding(vertical = 2.dp),
        )

        if (formOpen) {
            Spacer(Modifier.height(6.dp))
            Column(
                Modifier.fillMaxWidth()
                    .background(Term.black.copy(alpha = 0.35f))
                    .padding(10.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        strings.adapterProvider,
                        fontSize = 8.sp,
                        fontFamily = Term.mono,
                        color = Term.faint,
                        modifier = Modifier.width(90.dp),
                    )
                    ForgeProviders.All.forEach { candidate ->
                        Text(
                            "[${candidate.id}]",
                            fontSize = 8.5.sp,
                            fontFamily = Term.mono,
                            color = if (candidate.id == provider.id) Term.green else Term.faint,
                            modifier = Modifier
                                .clickable { providerId = candidate.id }
                                .a11yButton(
                                    label = candidate.id,
                                    selected = candidate.id == provider.id,
                                )
                                .padding(horizontal = 3.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                    }
                    Spacer(Modifier.width(8.dp))
                    Text(
                        provider.hosts.first(),
                        fontSize = 8.sp,
                        fontFamily = Term.mono,
                        color = Term.cyan,
                    )
                }
                Spacer(Modifier.height(7.dp))
                Text(
                    strings.adapterAccountName,
                    fontSize = 8.sp,
                    fontFamily = Term.mono,
                    color = Term.dim,
                )
                Spacer(Modifier.height(3.dp))
                TermTextField(
                    value = accountName,
                    onValueChange = { accountName = it },
                    placeholder = "octocat",
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    strings.adapterDisplayName,
                    fontSize = 8.sp,
                    fontFamily = Term.mono,
                    color = Term.dim,
                )
                Spacer(Modifier.height(3.dp))
                TermTextField(
                    value = displayName,
                    onValueChange = { displayName = it },
                    placeholder = "work",
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    strings.adapterTokenField,
                    fontSize = 8.sp,
                    fontFamily = Term.mono,
                    color = Term.dim,
                )
                Spacer(Modifier.height(3.dp))
                TermTextField(
                    value = token,
                    onValueChange = { token = it },
                    placeholder = if (provider.id == ForgeProviders.GitLab.id) "glpat-…" else "ghp_…",
                    secret = true,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    tokenScopeHint(provider.id, strings),
                    fontSize = 7.5.sp,
                    fontFamily = Term.mono,
                    color = Term.faint,
                )
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    ActionButton(
                        key = null,
                        label = strings.adapterConnect,
                        primary = true,
                        enabled = !busy,
                    ) { connect() }
                    Spacer(Modifier.width(8.dp))
                    ActionButton(key = null, label = strings.adapterCancel) {
                        formOpen = false
                        token = ""
                        error = null
                    }
                }
            }
        }
        error?.let { message ->
            Spacer(Modifier.height(5.dp))
            Text(
                message,
                fontSize = 8.5.sp,
                fontFamily = Term.mono,
                color = Term.amber,
            )
        }
    }
}

@Composable
private fun ApiSettingsSection(
    settings: AdapterSettings,
    onChange: (AdapterSettings) -> Unit,
) {
    val strings = LocalStrings.current
    val ttl = settings.cacheTtlSeconds.coerceIn(30, 3_600)
    Column(Modifier.fillMaxWidth()) {
        SectionLabel(strings.adapterApiSettings)
        Spacer(Modifier.height(3.dp))
        Text(
            strings.adapterApiSettingsHint,
            fontSize = 8.sp,
            fontFamily = Term.mono,
            color = Term.faint,
        )
        Spacer(Modifier.height(5.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(strings.adapterCacheTtl, fontSize = 8.5.sp, fontFamily = Term.mono, color = Term.dim)
            Spacer(Modifier.width(6.dp))
            Text(
                "[-]",
                fontSize = 8.5.sp,
                fontFamily = Term.mono,
                color = Term.cyan,
                modifier = Modifier
                    .clickable { onChange(settings.copy(cacheTtlSeconds = (ttl - 30).coerceAtLeast(30))) }
                    .a11yButton(strings.adapterCacheTtlDecrease)
                    .padding(horizontal = 2.dp),
            )
            Text("${ttl}s", fontSize = 8.5.sp, fontFamily = Term.mono, color = Term.greenDim)
            Text(
                "[+]",
                fontSize = 8.5.sp,
                fontFamily = Term.mono,
                color = Term.cyan,
                modifier = Modifier
                    .clickable { onChange(settings.copy(cacheTtlSeconds = (ttl + 30).coerceAtMost(3_600))) }
                    .a11yButton(strings.adapterCacheTtlIncrease)
                    .padding(horizontal = 2.dp),
            )
        }
        Spacer(Modifier.height(5.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.clickable { onChange(settings.copy(prDraft = !settings.prDraft)) },
        ) {
            Text(
                if (settings.prDraft) "[x]" else "[ ]",
                fontSize = 9.sp,
                fontFamily = Term.mono,
                color = if (settings.prDraft) Term.green else Term.faint,
            )
            Spacer(Modifier.width(5.dp))
            Text(strings.adapterPrDraft, fontSize = 8.5.sp, fontFamily = Term.mono, color = Term.text)
        }
        Spacer(Modifier.height(5.dp))
        Text(strings.adapterPrBase, fontSize = 8.sp, fontFamily = Term.mono, color = Term.dim)
        Spacer(Modifier.height(3.dp))
        TermTextField(
            value = settings.prBaseBranch,
            onValueChange = { onChange(settings.copy(prBaseBranch = it)) },
            placeholder = "main",
        )
        Spacer(Modifier.height(5.dp))
        Text(strings.adapterPrTitle, fontSize = 8.sp, fontFamily = Term.mono, color = Term.dim)
        Spacer(Modifier.height(3.dp))
        TermTextField(
            value = settings.prTitleTemplate,
            onValueChange = { onChange(settings.copy(prTitleTemplate = it)) },
            placeholder = strings.adapterPrTitle,
        )
        Spacer(Modifier.height(5.dp))
        Text(strings.adapterPrBody, fontSize = 8.sp, fontFamily = Term.mono, color = Term.dim)
        Spacer(Modifier.height(3.dp))
        TermGrowingTextField(
            value = settings.prBodyTemplate,
            onValueChange = { onChange(settings.copy(prBodyTemplate = it)) },
            placeholder = strings.adapterPrBody,
            maxLines = 4,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            strings.adapterRateLimitHint,
            fontSize = 7.5.sp,
            fontFamily = Term.mono,
            color = Term.faint,
        )
    }
}

private fun accountLabel(connection: ForgeConnection): String {
    val name = connection.displayName.ifBlank { connection.account }
    return "$name @ ${connection.host}"
}

private fun tokenScopeHint(
    providerId: String,
    strings: org.baconana.mybeautifulgit_chan.i18n.Strings,
): String = when (providerId) {
    ForgeProviders.GitLab.id -> strings.adapterTokenScopesGitLab
    else -> strings.adapterTokenScopesGitHub
}

private fun capabilityLabel(
    capability: ForgeCapability,
    strings: org.baconana.mybeautifulgit_chan.i18n.Strings,
): String = when (capability) {
    ForgeCapability.Identity -> strings.adapterCapIdentity
    ForgeCapability.RepositoryMetadata -> strings.adapterCapRepositoryMetadata
    ForgeCapability.Permissions -> strings.adapterCapPermissions
    ForgeCapability.ContributionState -> strings.adapterCapContributionState
    ForgeCapability.PullRequestLookup -> strings.adapterCapPullRequestLookup
    ForgeCapability.PullRequestCreate -> strings.adapterCapPullRequestCreate
    ForgeCapability.Checks -> strings.adapterCapChecks
    ForgeCapability.Reviews -> strings.adapterCapReviews
}
