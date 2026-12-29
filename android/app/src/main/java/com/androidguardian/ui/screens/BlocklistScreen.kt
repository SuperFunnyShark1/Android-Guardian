package com.androidguardian.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import com.androidguardian.data.GuardianStateStore
import com.androidguardian.ui.theme.AccentAmber

private val PERMANENT_APP_LABELS = mapOf(
    "com.zhiliaoapp.musically" to "TikTok (Global)",
    "com.ss.android.ugc.trill" to "TikTok (Asia)",
    "com.twitter.android" to "X / Twitter",
    "com.reddit.frontpage" to "Reddit"
)

@Composable
fun BlocklistScreen(
    state: GuardianState,
    onAddCustomPackage: (String) -> Unit,
    onAddDomain: (String) -> Unit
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
                Text(
                    "Core apps are permanently locked. Additional apps you add are also permanently blocked.",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                val allPackages = GuardianStateStore.enforcePermanentPackages(state.blockedPackages)
                allPackages.forEach { pkg ->
                    val isPermanentCore = pkg in GuardianStateStore.PERMANENT_BLOCKED_PACKAGES
                    val label = PERMANENT_APP_LABELS[pkg] ?: pkg
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(Modifier.weight(1f).padding(end = 8.dp)) {
                            Text(label, style = MaterialTheme.typography.bodyMedium)
                            Text(
                                pkg,
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Lock,
                                contentDescription = "Locked",
                                tint = AccentAmber,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = if (isPermanentCore) "Permanent" else "Blocked",
                                style = MaterialTheme.typography.labelMedium,
                                color = AccentAmber
                            )
                        }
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
                    "Domains added here are permanently blocked and cannot be removed.",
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
                    Text(
                        "No custom domains blocked yet.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    state.blockedDomains.forEach { domain ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(domain, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Lock,
                                    contentDescription = "Locked",
                                    tint = AccentAmber,
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    text = "Blocked",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = AccentAmber
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
