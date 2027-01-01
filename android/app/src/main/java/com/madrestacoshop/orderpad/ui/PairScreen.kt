package com.madrestacoshop.orderpad.ui

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.madrestacoshop.orderpad.R
import com.madrestacoshop.orderpad.host.NearbyStation
import com.madrestacoshop.orderpad.station.NoticeKind
import com.madrestacoshop.orderpad.station.StationState
import com.madrestacoshop.orderpad.ui.theme.Brand

internal const val ADDRESS_HINT = "An IP address or a hostname. Add a port, such as :443, if it isn't 8443."

/** Shown until this tablet has a station, and when it is to join another one. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PairScreen(state: StationState, vm: OrderViewModel) {
    BackHandler(enabled = state.joining && !state.busy) { vm.station.showJoining(false) }

    // On a phone held sideways the keyboard leaves room for little more than the field being typed in.
    val typing = WindowInsets.isImeVisible && LocalConfiguration.current.screenHeightDp < SHORT_PANEL_DP

    Column(Modifier.fillMaxSize().background(Brand.Page)) {
        Row(
            Modifier
                .fillMaxWidth()
                .background(Brand.BrownSelected)
                .windowInsetsPadding(
                    WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
                )
                .heightIn(min = if (typing) 0.dp else 64.dp)
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (!typing) Image(painterResource(R.drawable.logo_white), "Madres Taco Shop", Modifier.height(40.dp))
        }
        Column(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .windowInsetsPadding(
                    WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom),
                )
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(Modifier.widthIn(max = 560.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                state.storageProblem?.let { Text(it, color = Brand.Exception) }
                state.notice?.takeIf { it.kind == NoticeKind.PROBLEM }?.let {
                    Text(it.message, color = Brand.Exception)
                }
                if (state.joining) {
                    Text(
                        "This device's own orders stay on it, for when you come back to them. " +
                            "Devices that joined this one can't print until then.",
                        color = Brand.Brown,
                    )
                }
                if (!state.draft.isBlank) {
                    Text("The order you were building is kept.", color = Brand.BrownMuted)
                }
                state.signInProblem?.let { Text(it, color = Brand.Exception, fontWeight = FontWeight.Bold) }
                NearbyCard(state, vm)
                AddressCard(state, vm)
                if (state.joining) {
                    SecondaryButton(
                        "Keep using this device by itself",
                        onClick = { vm.station.showJoining(false) },
                        enabled = !state.busy,
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    SectionCard {
                        Heading("No other station?")
                        Text("This device can save and print orders by itself. They stay apart from any other station's.")
                        SecondaryButton(
                            "Use this device by itself",
                            onClick = { vm.station.useOwn() },
                            enabled = !state.busy,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        }
    }
}

/** Stations that let tablets join right now, as they are heard of. */
@Composable
private fun NearbyCard(state: StationState, vm: OrderViewModel) {
    val found by remember { vm.station.joinable() }.collectAsStateWithLifecycle(emptyList())
    var chosen by remember { mutableStateOf<NearbyStation?>(null) }
    SectionCard {
        Heading("Join a station")
        val picked = chosen
        if (picked != null) {
            // It may have moved, or stopped being listed, while the code was typed.
            val target = found.firstOrNull { it.id == picked.id && it.name == picked.name } ?: picked
            var code by rememberSaveable(picked.id) { mutableStateOf("") }
            val ready = code.isNotBlank() && !state.busy
            val join = { vm.station.signIn(target.address, "", code, Build.MODEL) }
            Text("Type the code that “${picked.name}” shows, or that is on the slip it printed.")
            OutlinedTextField(
                value = code,
                onValueChange = { code = it },
                label = { Text("Code") },
                supportingText = { Text("18 characters. Dashes don't matter.") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.Characters,
                    autoCorrectEnabled = false,
                    imeAction = ImeAction.Done,
                ),
                keyboardActions = KeyboardActions(onDone = { if (ready) join() }),
                modifier = Modifier.fillMaxWidth().testTag("nearby-code"),
            )
            PrimaryButton(
                if (state.busy) "Joining…" else "Join",
                onClick = join,
                enabled = ready,
                modifier = Modifier.fillMaxWidth().testTag("nearby-join"),
            )
            SecondaryButton(
                "Choose another",
                onClick = { chosen = null },
                enabled = !state.busy,
                modifier = Modifier.fillMaxWidth(),
            )
            return@SectionCard
        }
        Text("To join another Android device, open Order tools > Other devices on it and tap Let a device join.")
        Text(
            "To join Order Pad Station, choose Let a device join in its menu, or print a sign-in code " +
                "from a device that already uses it. If it isn't listed here, enter its address.",
        )
        found.forEach { station ->
            SecondaryButton(
                "${station.name} (${station.address})",
                onClick = { chosen = station },
                enabled = !state.busy,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            Text(
                if (found.isEmpty()) "Looking for stations on this Wi-Fi…" else "Still looking for more…",
                color = Brand.BrownMuted,
            )
        }
    }
}

/** For a station that doesn't announce itself, or a network that keeps tablets from hearing it. */
@Composable
private fun AddressCard(state: StationState, vm: OrderViewModel) {
    var shown by rememberSaveable { mutableStateOf(state.address.isNotBlank()) }
    if (!shown) {
        SecondaryButton("Enter an address instead", onClick = { shown = true }, modifier = Modifier.fillMaxWidth())
        return
    }
    var address by rememberSaveable(state.address) { mutableStateOf(state.address) }
    var check by rememberSaveable { mutableStateOf("") }
    var code by rememberSaveable { mutableStateOf("") }
    val ready = address.isNotBlank() && code.isNotBlank() && !state.busy
    val signIn = { vm.station.signIn(address, check, code, Build.MODEL) }
    SectionCard {
        Heading("Sign in with an address")
        Text(
            "Make a sign-in code on the station, or print one from a device that is already signed in. " +
                "Then type the station's address and the code.",
        )
        OutlinedTextField(
            value = address,
            onValueChange = { address = it },
            label = { Text("Station address") },
            supportingText = { Text(ADDRESS_HINT) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(
                autoCorrectEnabled = false,
                keyboardType = KeyboardType.Uri,
                imeAction = ImeAction.Next,
            ),
            modifier = Modifier.fillMaxWidth().testTag("station-address"),
        )
        OutlinedTextField(
            value = check,
            onValueChange = { check = it },
            label = { Text("Station check") },
            supportingText = { Text("Only for a slip that shows it apart from the code. Otherwise leave this empty.") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.Characters,
                autoCorrectEnabled = false,
                imeAction = ImeAction.Next,
            ),
            modifier = Modifier.fillMaxWidth().testTag("station-check"),
        )
        OutlinedTextField(
            value = code,
            onValueChange = { code = it },
            label = { Text("Sign-in code") },
            supportingText = { Text("From the station's screen or a slip. Works once, for a few minutes.") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.Characters,
                autoCorrectEnabled = false,
                imeAction = ImeAction.Done,
            ),
            // The keyboard can cover the button, so its own Done key signs in too.
            keyboardActions = KeyboardActions(onDone = { if (ready) signIn() }),
            modifier = Modifier.fillMaxWidth().testTag("station-code"),
        )
        PrimaryButton(
            if (state.busy) "Signing in…" else "Sign in",
            onClick = signIn,
            enabled = ready,
            modifier = Modifier.fillMaxWidth().testTag("sign-in"),
        )
        Text(
            "Keep this device on a network that reaches the station.",
            style = MaterialTheme.typography.bodySmall,
            color = Brand.BrownMuted,
        )
    }
}
