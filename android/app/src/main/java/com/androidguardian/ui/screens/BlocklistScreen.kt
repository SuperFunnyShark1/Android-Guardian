package com.androidguardian.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.androidguardian.data.GuardianState

private val DEFAULT_APP_PRESETS = listOf(
    "TikTok (Global)" to "com.zhiliaoapp.musically",
    "TikTok (Asia)" to "com.ss.android.ugc.trill",
    "X / Twitter" to "com.twitter.android",
    "Reddit" to "com.reddit.frontpage"
)

@Composable
fun BlocklistScreen(
    state: GuardianState,
    onTogglePackage: (String) -> Unit,
    onAddCustomPackage: (String) -> Unit,
    onAddDomain: (String) -> Unit,
    onRequestRemoveDomain: (String) -> Unit
) {
    var domainInput by remember { mutableStateOf("") }
    var packageInput by remember { mutableStateOf("") }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Blocked Apps & Domains", style = MaterialTheme.typography.headlineSmall)

        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Blocked Apps", style = MaterialTheme.typography.titleMedium)
                val allPackages = (DEFAULT_APP_PRESETS.map { it.second } + state.blockedPackages).distinct()
                allPackages.forEach { pkg ->
                    val label = DEFAULT_APP_PRESETS.firstOrNull { it.second == pkg }?.first ?: pkg
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(label, style = MaterialTheme.typography.bodyMedium)
                            Text(pkg, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Switch(
                            checked = state.blockedPackages.contains(pkg),
                            onCheckedChange = { onTogglePackage(pkg) }
                        )
                    }
                }
                OutlinedTextField(
                    value = packageInput,
                    onValueChange = { packageInput = it },
                    label = { Text("Add package ID") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Button(
                    onClick = {
                        onAddCustomPackage(packageInput)
                        packageInput = ""
                    },
                    enabled = packageInput.isNotBlank()
                ) {
                    Text("Add App")
                }
            }
        }

        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Blocked Domains", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Adding is immediate; removing requires passing a Quote Challenge.",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = domainInput,
                        onValueChange = { domainInput = it },
                        label = { Text("example.com") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    Button(
                        onClick = {
                            onAddDomain(domainInput)
                            domainInput = ""
                        },
                        enabled = domainInput.isNotBlank()
                    ) {
                        Text("Add")
                    }
                }
                if (state.blockedDomains.isEmpty()) {
                    Text("No custom domains blocked yet.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    state.blockedDomains.forEach { domain ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(domain, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                            OutlinedButton(onClick = { onRequestRemoveDomain(domain) }) {
                                Text("Remove")
                            }
                        }
                    }
                }
            }
        }
    }
}
