package au.yehan.wolctl

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { AppRoot() }
    }
}

private fun phaseColor(p: Phase): Color = when (p) {
    Phase.Up, Phase.Woke -> Color(0xFF4CAF50)
    Phase.Suspended -> Color(0xFF9C27B0)
    Phase.Waking, Phase.Suspending, Phase.Checking -> Color(0xFF2196F3)
    Phase.Down -> Color(0xFFF44336)
    Phase.Failed -> Color(0xFFFF9800)
    Phase.Idle -> Color(0xFF7A7A7A)
}

private fun phaseLabel(p: Phase): String = when (p) {
    Phase.Idle -> "unknown"
    Phase.Checking -> "checking"
    Phase.Up -> "up"
    Phase.Down -> "down"
    Phase.Waking -> "waking"
    Phase.Woke -> "awake"
    Phase.Suspending -> "suspending"
    Phase.Suspended -> "asleep"
    Phase.Failed -> "error"
}

private fun copyToClipboard(ctx: android.content.Context, label: String, text: String) {
    ctx.getSystemService(ClipboardManager::class.java)
        .setPrimaryClip(ClipData.newPlainText(label, text))
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppRoot() {
    val ctx = LocalContext.current
    val state = remember { AppState(ctx) }
    val scope = rememberCoroutineScope()
    var editing by remember { mutableStateOf<Host?>(null) }
    var setupFor by remember { mutableStateOf<Host?>(null) }
    var showKey by remember { mutableStateOf(false) }
    var confirmReset by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) { state.warmKey() }

    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Color(0xFF7FB2FF),
            secondary = Color(0xFF9BD1A6),
            background = Color(0xFF101215),
            surface = Color(0xFF181B20),
        )
    ) {
        Scaffold(
            floatingActionButton = {
                FloatingActionButton(onClick = { editing = state.blankHost() }) {
                    Text("+", style = MaterialTheme.typography.headlineSmall)
                }
            },
            topBar = {
                TopAppBar(
                    title = { Text("Wake") },
                    actions = {
                        TextButton(onClick = { showKey = true }) { Text("key") }
                        TextButton(onClick = { confirmReset = true }) { Text("reset") }
                    }
                )
            }
        ) { pad ->
            Column(
                modifier = Modifier
                    .padding(pad)
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 8.dp)
            ) {
                if (state.hosts.isEmpty()) {
                    Text(
                        "No hosts yet. Tap + to add one.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(16.dp))
                }

                state.hosts.forEach { h ->
                    HostCard(
                        host = h,
                        run = state.run(h.id),
                        onWake = { scope.launch { state.wake(h) } },
                        onSuspend = { scope.launch { state.suspendHost(h) } },
                        onCheck = { scope.launch { state.refresh(h) } },
                        onTestKey = { scope.launch { state.testSsh(h) } },
                        onEdit = { editing = h },
                        onSetup = { setupFor = h },
                    )
                    Spacer(Modifier.height(12.dp))
                }

                Spacer(Modifier.height(56.dp))
                Text(
                    "Wake sends a magic packet to the subnet broadcast and the host address. " +
                        "Sleep runs the host's suspend command over SSH. \"setup\" on a host " +
                        "shows the key line and sudo command it needs.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        editing?.let { h ->
            val isNew = !state.isExisting(h.id)
            EditDialog(
                original = h,
                isNew = isNew,
                onDismiss = { editing = null },
                onSave = { state.upsertHost(it); editing = null },
                onDelete = if (isNew) null else ({ state.deleteHost(h.id); editing = null }),
            )
        }

        setupFor?.let { h ->
            SetupDialog(
                host = h,
                publicKey = state.publicKey(),
                onDismiss = { setupFor = null },
            )
        }

        if (showKey) {
            KeyDialog(
                pub = state.publicKey(),
                fingerprint = state.fingerprint(),
                onRegenerate = { state.regenerateKey() },
                onDismiss = { showKey = false },
            )
        }

        if (confirmReset) {
            AlertDialog(
                onDismissRequest = { confirmReset = false },
                title = { Text("Reset hosts?") },
                text = { Text("Restore the two built-in host entries and discard your edits.") },
                confirmButton = {
                    TextButton(onClick = { state.resetHosts(); confirmReset = false }) { Text("Reset") }
                },
                dismissButton = {
                    TextButton(onClick = { confirmReset = false }) { Text("Cancel") }
                },
            )
        }
    }
}

@Composable
private fun HostCard(
    host: Host,
    run: Run,
    onWake: () -> Unit,
    onSuspend: () -> Unit,
    onCheck: () -> Unit,
    onTestKey: () -> Unit,
    onEdit: () -> Unit,
    onSetup: () -> Unit,
) {
    val busy = run.phase == Phase.Waking || run.phase == Phase.Suspending || run.phase == Phase.Checking
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .size(10.dp)
                        .background(phaseColor(run.phase), CircleShape)
                )
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        host.name.ifBlank { "unnamed" },
                        style = MaterialTheme.typography.titleMedium
                    )
                    Text(
                        "${host.ip.ifBlank { "no ip" }}  ·  ${host.sshUser.ifBlank { "no user" }}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Text(
                    phaseLabel(run.phase),
                    style = MaterialTheme.typography.labelMedium,
                    color = phaseColor(run.phase)
                )
            }

            if (run.note.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                Text(
                    run.note,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(onClick = onWake, enabled = !busy) { Text("Wake") }
                OutlinedButton(onClick = onSuspend, enabled = !busy) { Text("Sleep") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = onCheck, enabled = !busy) { Text("check") }
                TextButton(onClick = onTestKey, enabled = !busy) { Text("test ssh") }
                TextButton(onClick = onSetup) { Text("setup") }
                TextButton(onClick = onEdit) { Text("edit") }
            }
        }
    }
}

@Composable
private fun EditDialog(
    original: Host,
    isNew: Boolean,
    onDismiss: () -> Unit,
    onSave: (Host) -> Unit,
    onDelete: (() -> Unit)?,
) {
    var draft by remember { mutableStateOf(original) }
    var confirmDelete by remember { mutableStateOf(false) }
    val macOk = Host.parseMac(draft.mac) != null
    val valid = macOk && draft.ip.isNotBlank() && draft.name.isNotBlank()

    if (confirmDelete && onDelete != null) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Remove ${original.name}?") },
            text = { Text("Only removes it from this app. Nothing changes on the host.") },
            confirmButton = {
                TextButton(onClick = { confirmDelete = false; onDelete() }) { Text("Remove") }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
        )
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (isNew) "Add host" else "Edit ${original.name}") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(
                    value = draft.name,
                    onValueChange = { draft = draft.copy(name = it) },
                    label = { Text("Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = draft.mac,
                    onValueChange = { draft = draft.copy(mac = it) },
                    label = { Text("MAC address") },
                    singleLine = true,
                    isError = draft.mac.isNotBlank() && !macOk,
                    supportingText = {
                        if (draft.mac.isNotBlank() && !macOk) Text("need 12 hex digits")
                        else Text("the NIC that stays powered when the machine sleeps")
                    },
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = draft.ip,
                    onValueChange = { draft = draft.copy(ip = it) },
                    label = { Text("IP address") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = draft.sshUser,
                    onValueChange = { draft = draft.copy(sshUser = it) },
                    label = { Text("SSH user") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = draft.sshPort.toString(),
                    onValueChange = { v -> v.toIntOrNull()?.let { draft = draft.copy(sshPort = it) } },
                    label = { Text("SSH port") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = draft.suspendCmd,
                    onValueChange = { draft = draft.copy(suspendCmd = it) },
                    label = { Text("Suspend command") },
                    supportingText = { Text("default: sudo -n systemctl suspend") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(draft) }, enabled = valid) {
                Text(if (isNew) "Add" else "Save")
            }
        },
        dismissButton = {
            Row {
                if (onDelete != null) {
                    TextButton(onClick = { confirmDelete = true }) { Text("Remove") }
                }
                TextButton(onClick = onDismiss) { Text("Cancel") }
            }
        },
    )
}

/**
 * What one host needs, to be run by hand on that machine. Both blocks are
 * copyable because they contain quoting that is easy to mangle by hand.
 */
@Composable
private fun SetupDialog(host: Host, publicKey: String, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    var copied by remember { mutableStateOf("") }
    val keyLine = Setup.authorizedKeyLine(publicKey)
    val sudoCmd = Setup.sudoersCommand(host)
    val verify = Setup.sudoersVerifyCommand(host)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Set up ${host.name.ifBlank { "this host" }}") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("1 · Authorise this key", style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(4.dp))
                Text(
                    "Append to ~/.ssh/authorized_keys on the host (append, never overwrite):",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    keyLine,
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)
                )
                TextButton(onClick = {
                    copyToClipboard(ctx, "authorized_keys line", keyLine)
                    copied = "key"
                }) { Text(if (copied == "key") "copied" else "copy key line") }

                Spacer(Modifier.height(12.dp))
                Text("2 · Allow suspend without a password", style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(4.dp))
                Text(
                    "Run on the host itself, at its keyboard — sudo needs a TTY to prompt, " +
                        "which is why this is not an ssh one-liner:",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    sudoCmd,
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)
                )
                TextButton(onClick = {
                    copyToClipboard(ctx, "sudoers command", sudoCmd)
                    copied = "sudo"
                }) { Text(if (copied == "sudo") "copied" else "copy sudo command") }

                Spacer(Modifier.height(12.dp))
                Text("3 · Check it", style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(4.dp))
                Text(
                    verify,
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    "Grants exactly one action for one user: sudo -n systemctl poweroff must " +
                        "still be refused.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("close") } },
    )
}

@Composable
private fun KeyDialog(
    pub: String,
    fingerprint: String,
    onRegenerate: () -> Unit,
    onDismiss: () -> Unit,
) {
    val ctx = LocalContext.current
    var copied by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("SSH key") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    "One key for every host. Add this line to ~/.ssh/authorized_keys:",
                    style = MaterialTheme.typography.bodySmall
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    Setup.authorizedKeyLine(pub),
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                )
                Spacer(Modifier.height(12.dp))
                Text(
                    "Fingerprint (matches ssh-keygen -lf)",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Medium
                )
                Text(
                    fingerprint,
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                )
                Spacer(Modifier.height(12.dp))
                Text(
                    "Regenerating invalidates every host that trusts the old key.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            TextButton(onClick = {
                copyToClipboard(ctx, "ssh public key", Setup.authorizedKeyLine(pub))
                copied = true
            }) { Text(if (copied) "copied" else "copy") }
        },
        dismissButton = {
            Row {
                TextButton(onClick = { onRegenerate(); copied = false }) { Text("regenerate") }
                TextButton(onClick = onDismiss) { Text("close") }
            }
        },
    )
}
