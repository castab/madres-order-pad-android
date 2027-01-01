package com.madrestacoshop.orderpad.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.madrestacoshop.orderpad.ui.theme.Brand

/** A heading or paragraph of the privacy policy, under the tag it has on the public page. */
data class PolicyBlock(val tag: String, val text: String)

/** Built into the app from docs/privacy.html; see GeneratePrivacyPolicy in the build script. */
const val PRIVACY_POLICY_ASSET = "privacy_policy.txt"

fun parsePolicy(asset: String): List<PolicyBlock> =
    asset.lines().map { line -> PolicyBlock(line.substringBefore('\t'), line.substringAfter('\t')) }

/** The policy as the app carries it, so it can be read with no network. It only reads. */
@Composable
fun PrivacyPolicyDialog(onClose: () -> Unit) {
    val context = LocalContext.current
    val policy = remember {
        parsePolicy(context.assets.open(PRIVACY_POLICY_ASSET).bufferedReader().use { it.readText() })
    }
    PanelDialog("Privacy policy", "Kept in the app, for reading offline", onClose) {
        HorizontalDivider()
        // The list keeps the reader's place when the tablet is turned.
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth().background(Brand.Page).testTag("privacy-policy"),
            contentPadding = PaddingValues(24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            items(policy) { block ->
                when (block.tag) {
                    "h1" -> Text(block.text, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineMedium)
                    "h2" -> Text(block.text, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
                    else -> Text(block.text, style = MaterialTheme.typography.bodyLarge)
                }
            }
        }
    }
}
