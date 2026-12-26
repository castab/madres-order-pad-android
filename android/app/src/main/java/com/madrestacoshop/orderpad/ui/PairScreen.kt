package com.madrestacoshop.orderpad.ui

import android.os.Build
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.madrestacoshop.orderpad.R
import com.madrestacoshop.orderpad.station.NoticeKind
import com.madrestacoshop.orderpad.station.StationState
import com.madrestacoshop.orderpad.ui.theme.Brand

internal const val ADDRESS_HINT = "An IP address or a hostname. Add a port, such as :443, if it isn't 8443."

/** Shown until this tablet holds a sign-in to a station. */
@Composable
fun PairScreen(state: StationState, vm: OrderViewModel) {
    var address by rememberSaveable(state.address) { mutableStateOf(state.address) }
    var check by rememberSaveable { mutableStateOf("") }
    var code by rememberSaveable { mutableStateOf("") }
    val ready = address.isNotBlank() && check.isNotBlank() && code.isNotBlank() && !state.busy
    val signIn = { vm.station.signIn(address, check, code, Build.MODEL) }

    Column(Modifier.fillMaxSize().background(Brand.Page)) {
        Row(
            Modifier
                .fillMaxWidth()
                .background(Brand.BrownSelected)
                .windowInsetsPadding(
                    WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
                )
                .heightIn(min = 64.dp)
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Image(painterResource(R.drawable.logo_white), "Madres Taco Shop", Modifier.height(40.dp))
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
                SectionCard {
                    Heading("Sign in to the order station")
                    Text(
                        "Print a sign-in slip on the station, or from a tablet that is already signed in. " +
                            "Then type the station's address and what the slip says.",
                    )
                    if (!state.draft.isBlank) {
                        Text("The order you were building is kept.", color = Brand.BrownMuted)
                    }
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
                        supportingText = { Text("8 characters. Proves it is your station before anything is sent.") },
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
                        supportingText = { Text("10 characters. Works once, for an hour.") },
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
                    state.signInProblem?.let { Text(it, color = Brand.Exception) }
                    PrimaryButton(
                        if (state.busy) "Signing in…" else "Sign in",
                        onClick = signIn,
                        enabled = ready,
                        modifier = Modifier.fillMaxWidth().testTag("sign-in"),
                    )
                    Text(
                        "Keep this tablet on a network that reaches the station.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Brand.BrownMuted,
                    )
                }
            }
        }
    }
}
