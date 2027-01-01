package com.madrestacoshop.orderpad.ui

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.madrestacoshop.orderpad.host.Host
import com.madrestacoshop.orderpad.host.HostState
import com.madrestacoshop.orderpad.host.Joining
import com.madrestacoshop.orderpad.host.PrinterChoice
import com.madrestacoshop.orderpad.host.SHARED_PORT
import com.madrestacoshop.orderpad.station.StationState
import com.madrestacoshop.orderpad.ui.theme.Brand

/** A setting of this tablet's own station that didn't work out. */
@Composable
fun HostNotice(vm: OrderViewModel) {
    val host = vm.station.host ?: return
    val state by host.state.collectAsStateWithLifecycle()
    val problem = state.problem ?: return
    SectionCard(color = Brand.ExceptionTint, borderColor = Brand.Exception) {
        Text(problem)
        SecondaryButton("Dismiss", onClick = host::dismissProblem)
    }
}

/** Which printer this tablet uses, where that is its own business. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PrinterChoices(state: StationState, host: Host) {
    val now by host.state.collectAsStateWithLifecycle()
    var typing by rememberSaveable { mutableStateOf(false) }
    var address by rememberSaveable(now.printer.address) { mutableStateOf(now.printer.address) }
    val enabled = now.running && !now.busy && !state.busy
    val network = typing || now.printer.kind == PrinterChoice.Kind.NETWORK

    fun choose(kind: PrinterChoice.Kind) {
        typing = false
        host.usePrinter(PrinterChoice(kind))
    }

    Text("Connected by:", style = MaterialTheme.typography.titleSmall)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Choice("USB cable", !network && now.printer.kind == PrinterChoice.Kind.USB, enabled) {
            choose(PrinterChoice.Kind.USB)
        }
        // Nothing changes until there is an address.
        Choice("Network", network, enabled) { typing = true }
        Choice("Simulated", !network && now.printer.kind == PrinterChoice.Kind.SIMULATED, enabled) {
            choose(PrinterChoice.Kind.SIMULATED)
        }
    }
    if (network) {
        val ready = enabled && address.isNotBlank()
        val use = {
            typing = false
            host.usePrinter(PrinterChoice(PrinterChoice.Kind.NETWORK, address.trim()))
        }
        OutlinedTextField(
            value = address,
            onValueChange = { address = it },
            label = { Text("Printer address") },
            supportingText = { Text("The IP address on the printer's own status slip.") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(
                autoCorrectEnabled = false,
                keyboardType = KeyboardType.Uri,
                imeAction = ImeAction.Done,
            ),
            keyboardActions = KeyboardActions(onDone = { if (ready) use() }),
            modifier = Modifier.fillMaxWidth().testTag("printer-address"),
        )
        SecondaryButton("Use this printer", onClick = use, enabled = ready)
    }
    if (now.allowPrinter) {
        PrimaryButton("Allow USB access", onClick = host::allowUsb, modifier = Modifier.fillMaxWidth())
    }
    Text(
        "Works with the Epson TM-T88V. The Star TSP143IIIU, by USB, prints too, but isn't fully checked yet. " +
            "Simulated is for practice: nothing comes out on paper.",
        style = MaterialTheme.typography.bodySmall,
        color = Brand.BrownMuted,
    )
}

@Composable
private fun Choice(label: String, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        enabled = enabled,
        label = { Text(label) },
        modifier = Modifier.heightIn(min = 48.dp),
    )
}

/** Serving other tablets: letting them join, and who has. */
@Composable
internal fun OtherTabletsCard(vm: OrderViewModel, host: Host) {
    val state by host.state.collectAsStateWithLifecycle()
    LaunchedEffect(host) { host.watchTablets() }
    // Only for the note that this tablet is serving others, so the answer changes nothing here.
    val asked = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    val askToNotify = {
        if (Build.VERSION.SDK_INT >= 33) asked.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
    SectionCard {
        Heading("Other devices")
        val joining = state.joining
        if (joining == null) {
            Text("Other devices can take orders too. This one saves and prints them, so it has to stay on.")
            HostName(state, host)
            PrimaryButton(
                "Let a device join",
                onClick = {
                    askToNotify()
                    host.startJoining()
                },
                enabled = state.running && !state.busy,
                modifier = Modifier.fillMaxWidth(),
            )
        } else {
            JoiningPart(state, joining, host)
        }
        if (state.sharing || state.devices.isNotEmpty()) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .toggleable(value = state.sharing, enabled = !state.busy, role = Role.Switch) { on ->
                        if (on) askToNotify()
                        host.setSharing(on)
                    },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Other devices can use this one", Modifier.weight(1f))
                Switch(checked = state.sharing, onCheckedChange = null, enabled = !state.busy)
            }
        }
        state.devices.forEach { device ->
            BesideOrBelow({ Text(device.name, it, style = MaterialTheme.typography.titleMedium) }) {
                SecondaryButton(
                    "Sign out",
                    onClick = { vm.confirmation = Confirmation.SignOutTablet(device) },
                    enabled = !state.busy,
                    danger = true,
                )
            }
        }
    }
}

/** Width, in dp per unit of font scale, that a join code takes on one line. */
private const val WHOLE_CODE_DP = 380

@Composable
private fun JoiningPart(state: HostState, joining: Joining, host: Host) {
    Text("On the other device, tap Join another station in Order tools, pick “${state.name}” and type this code:")
    BoxWithConstraints {
        // Where it can't be one line, it breaks in its middle: XXXX-XXXX- and XXXXX-XXXXX.
        val whole = maxWidth.value / maxOf(1f, LocalDensity.current.fontScale) >= WHOLE_CODE_DP
        val middle = joining.code.indexOf('-', joining.code.indexOf('-') + 1) + 1
        Text(
            if (whole) joining.code else joining.code.take(middle) + "\n" + joining.code.drop(middle),
            Modifier.testTag("join-code"),
            style = MaterialTheme.typography.headlineMedium,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold,
        )
    }
    joining.joined?.let {
        Text("$it joined. The code above is for one more device.", fontWeight = FontWeight.Bold)
    }
    Text("Others can join for ${joining.secondsLeft / 60}:${"%02d".format(joining.secondsLeft % 60)} more.")
    Text(
        if (state.addresses.isEmpty()) {
            "This device isn't on a network. Connect both to the same Wi-Fi."
        } else {
            "Both must be on the same Wi-Fi. If it isn't listed there, type the address " +
                state.addresses.joinToString(" or ") { "$it:$SHARED_PORT" } + "."
        },
        style = MaterialTheme.typography.bodySmall,
        color = Brand.BrownMuted,
    )
    SecondaryButton("Stop", onClick = host::stopJoining, modifier = Modifier.fillMaxWidth())
}

/** What other tablets see in their list. */
@Composable
private fun HostName(state: HostState, host: Host) {
    var name by rememberSaveable(state.name) { mutableStateOf(state.name) }
    val changed = name.isNotBlank() && name.trim() != state.name && !state.busy
    BesideOrBelow({ modifier ->
        OutlinedTextField(
            value = name,
            onValueChange = { name = it },
            label = { Text("This device's name") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { if (changed) host.rename(name) }),
            modifier = modifier.testTag("host-name"),
        )
    }) {
        if (changed) SecondaryButton("Save", onClick = { host.rename(name) })
    }
}
