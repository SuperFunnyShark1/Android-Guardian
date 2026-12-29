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
import androidx.compose.material3.OutlinedButton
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
import uniffi.guardian_bridge.isHiddenDefaultUrlPathStr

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
    onRequestRemovePackage: (String) -> Unit = {},
    onAddDomain: (String) -> Unit,
    onRequestRemoveDomain: (String) -> Unit = {},
    onAddUrlPath: (String) -> Unit = {},
    onRequestRemoveUrlPath: (String) -> Unit = {}
) {
    var domainInput by remember { mutableStateOf("") }
    var urlPathInput by remember { mutableStateOf("") }
    var packageInput by remember { mutableStateOf("") }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Blocked Apps, Domains & URL Paths", style = MaterialTheme.typography.headlineSmall)

        // Apps Card
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Blocked Apps", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Core apps are permanently locked. Custom apps require a 5-quote challenge to remove.",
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
                        if (isPermanentCore) {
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
                                    text = "Permanent",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = AccentAmber
                                )
                            }
                        } else {
                            OutlinedButton(onClick = { onRequestRemovePackage(pkg) }) {
                                Text("Remove (5 Quotes)")
                            }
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

        // Blocked Domains Card
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Blocked Domains", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Removing a blocked domain requires a 5-quote challenge.",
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
                            OutlinedButton(onClick = { onRequestRemoveDomain(domain) }) {
                                Text("Remove (5 Quotes)")
                            }
                        }
                    }
                }
            }
        }

        // Blocked URL Paths Card (hidden baseline paths never displayed here)
        val visibleUrlPaths = state.blockedUrlPaths.filterNot { path ->
            runCatching { isHiddenDefaultUrlPathStr(path) }.getOrDefault(false)
        }
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Blocked URL Paths", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Block specific site sections (e.g. example.com/section) without blocking the whole domain. Removing a rule requires 5 quotes.",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = urlPathInput,
                        onValueChange = { urlPathInput = it },
                        label = { Text("host.com/path") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    Button(
                        onClick = {
                            onAddUrlPath(urlPathInput)
                            urlPathInput = ""
                        },
                        enabled = urlPathInput.isNotBlank()
                    ) {
                        Text("Add")
                    }
                }
                if (visibleUrlPaths.isEmpty()) {
                    Text(
                        "No custom URL path blocks added yet.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    visibleUrlPaths.forEach { urlPath ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(urlPath, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                            OutlinedButton(onClick = { onRequestRemoveUrlPath(urlPath) }) {
                                Text("Remove (5 Quotes)")
                            }
                        }
                    }
                }
            }
        }
    }
}
