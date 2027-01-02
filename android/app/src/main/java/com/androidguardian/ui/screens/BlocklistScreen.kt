package com.androidguardian.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.androidguardian.data.GuardianState
import com.androidguardian.data.GuardianStateStore
import com.androidguardian.ui.theme.GuardianIcons
import com.androidguardian.ui.theme.LocalGuardianColors
import com.androidguardian.ui.theme.OutlinedGuardianText
import com.androidguardian.ui.theme.guardianCardColors
import uniffi.guardian_bridge.isHiddenDefaultUrlPathStr

private val KNOWN_APP_LABELS = mapOf(
    "com.zhiliaoapp.musically" to "TikTok (Global)",
    "com.ss.android.ugc.trill" to "TikTok (Asia)",
    "com.twitter.android" to "X / Twitter",
    "com.reddit.frontpage" to "Reddit",
    "com.ninegag.android.app" to "9GAG",
    "com.patreon.android" to "Patreon",
    "com.tumblr" to "Tumblr",
    "xyz.blueskyweb.app" to "Bluesky",
    "jp.pxv.android" to "Pixiv",
    "com.deviantart.android.damobile" to "DeviantArt",
    "com.imgur.mobile" to "Imgur",
    "mobi.ifunny" to "iFunny",
    "com.vkontakte.android" to "VK",
    "com.fetlife" to "FetLife",
    "org.telegram.messenger" to "Telegram"
)

@Composable
fun BlocklistScreen(
    state: GuardianState,
    onAddCustomPackage: (String) -> Unit,
    onRequestRemovePackage: (String) -> Unit = {},
    onAddDomain: (domain: String, hideForever: Boolean) -> Unit,
    onRequestRemoveDomain: (String) -> Unit = {},
    onAddUrlPath: (String) -> Unit = {},
    onRequestRemoveUrlPath: (String) -> Unit = {},
    onAddInstagramKeyword: (String) -> Unit = {},
    onRequestRemoveInstagramKeyword: (String) -> Unit = {},
    onAddInstagramProfile: (String) -> Unit = {},
    onRequestRemoveInstagramProfile: (String) -> Unit = {}
) {
    var domainInput by remember { mutableStateOf("") }
    var hideDomainForever by remember { mutableStateOf(false) }
    var confirmHideDomain by remember { mutableStateOf(false) }
    var urlPathInput by remember { mutableStateOf("") }
    var packageInput by remember { mutableStateOf("") }
    var showBlockedApps by rememberSaveable { mutableStateOf(false) }
    var showInstagramConfig by rememberSaveable { mutableStateOf(false) }

    BackHandler(enabled = showInstagramConfig) {
        showInstagramConfig = false
    }

    if (showInstagramConfig) {
        InstagramBlockingConfigSection(
            state = state,
            onBack = { showInstagramConfig = false },
            onAddKeyword = onAddInstagramKeyword,
            onRequestRemoveKeyword = onRequestRemoveInstagramKeyword,
            onAddProfile = onAddInstagramProfile,
            onRequestRemoveProfile = onRequestRemoveInstagramProfile
        )
        return
    }

    val semantics = LocalGuardianColors.current
    val accentColor = semantics.accent
    val cardBorder = semantics.cardBorder?.let { BorderStroke(1.dp, it) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        OutlinedGuardianText(
            text = "Blocked Apps, Domains & URL Paths",
            style = MaterialTheme.typography.headlineSmall
        )

        // Apps Card (blocked list hidden by default until user clicks toggle)
        val allPackages = GuardianStateStore.enforcePermanentPackages(state.blockedPackages)
        val customCount = (allPackages.size - GuardianStateStore.PERMANENT_BLOCKED_PACKAGES.size).coerceAtLeast(0)
        Card(
            colors = guardianCardColors(),
            border = cardBorder,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Blocked Apps", style = MaterialTheme.typography.titleMedium)
                Text(
                    "${GuardianStateStore.PERMANENT_BLOCKED_PACKAGES.size} permanent + $customCount custom apps blocked. " +
                        "Core apps are permanently locked; custom apps (including default Telegram) require a 5-quote challenge to remove.",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                OutlinedButton(
                    onClick = { showBlockedApps = !showBlockedApps },
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = accentColor),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            if (showBlockedApps) {
                                "Hide Blocked Apps"
                            } else {
                                "Show Blocked Apps (${allPackages.size})"
                            }
                        )
                        Icon(
                            imageVector = if (showBlockedApps) GuardianIcons.ExpandLess else GuardianIcons.ExpandMore,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }

                if (showBlockedApps) {
                    allPackages.forEach { pkg ->
                        val isPermanentCore = pkg in GuardianStateStore.PERMANENT_BLOCKED_PACKAGES
                        val label = KNOWN_APP_LABELS[pkg] ?: pkg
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
                                        imageVector = GuardianIcons.Lock,
                                        contentDescription = "Locked",
                                        tint = accentColor,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Text(
                                        text = "Permanent",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = accentColor
                                    )
                                }
                            } else {
                                OutlinedButton(
                                    onClick = { onRequestRemovePackage(pkg) },
                                    colors = ButtonDefaults.outlinedButtonColors(contentColor = accentColor)
                                ) {
                                    Text("Remove (5 Quotes)")
                                }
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

        // Instagram Blocking Launcher Card (opens dedicated sub-section inside Blocklist)
        Card(
            colors = guardianCardColors(),
            border = cardBorder,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Instagram Blocking", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Return to the Instagram Home screen automatically if you search blocked words (including derivatives) or open blocked profiles.",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = "${state.instagramBlockedKeywords.size} blocked words • ${state.instagramBlockedProfiles.size} blocked profiles",
                    style = MaterialTheme.typography.bodyMedium,
                    color = accentColor
                )
                Button(
                    onClick = { showInstagramConfig = true },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Configure Instagram Blocking")
                }
            }
        }

        // Blocked Domains Card
        Card(
            colors = guardianCardColors(),
            border = cardBorder,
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
                            if (hideDomainForever) {
                                confirmHideDomain = true
                            } else {
                                onAddDomain(domainInput, false)
                                domainInput = ""
                            }
                        },
                        enabled = domainInput.isNotBlank()
                    ) {
                        Text("Add")
                    }
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .toggleable(
                            value = hideDomainForever,
                            role = Role.Switch,
                            onValueChange = { hideDomainForever = it }
                        ),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(Modifier.weight(1f).padding(end = 8.dp)) {
                        Text("Hide forever", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "Stays blocked but never appears in this list",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = hideDomainForever,
                        onCheckedChange = null,
                        // The theme outline is too dark to see on this card when the switch is off
                        colors = SwitchDefaults.colors(
                            uncheckedThumbColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            uncheckedBorderColor = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    )
                }
                val visibleDomains = state.visibleBlockedDomains
                if (visibleDomains.isEmpty()) {
                    Text(
                        "No custom domains blocked yet.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    visibleDomains.forEach { domain ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(domain, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                            OutlinedButton(
                                onClick = { onRequestRemoveDomain(domain) },
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = accentColor)
                            ) {
                                Text("Remove (5 Quotes)")
                            }
                        }
                    }
                }
            }
        }

        if (confirmHideDomain) {
            AlertDialog(
                onDismissRequest = { confirmHideDomain = false },
                title = { Text("Hide this website forever?") },
                text = {
                    Text(
                        "${domainInput.trim()} will stay blocked and won't appear in the list. " +
                            "You won't be able to unblock it from the app."
                    )
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            onAddDomain(domainInput, true)
                            domainInput = ""
                            hideDomainForever = false
                            confirmHideDomain = false
                        }
                    ) { Text("Hide Forever") }
                },
                dismissButton = {
                    TextButton(onClick = { confirmHideDomain = false }) { Text("Cancel") }
                }
            )
        }

        // Blocked URL Paths Card (hidden baseline paths never displayed here)
        val visibleUrlPaths = state.blockedUrlPaths.filterNot { path ->
            runCatching { isHiddenDefaultUrlPathStr(path) }.getOrDefault(false)
        }
        Card(
            colors = guardianCardColors(),
            border = cardBorder,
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
                            OutlinedButton(
                                onClick = { onRequestRemoveUrlPath(urlPath) },
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = accentColor)
                            ) {
                                Text("Remove (5 Quotes)")
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun InstagramBlockingConfigSection(
    state: GuardianState,
    onBack: () -> Unit,
    onAddKeyword: (String) -> Unit,
    onRequestRemoveKeyword: (String) -> Unit,
    onAddProfile: (String) -> Unit,
    onRequestRemoveProfile: (String) -> Unit
) {
    val semantics = LocalGuardianColors.current
    val cardBorder = semantics.cardBorder?.let { BorderStroke(1.dp, it) }
    var keywordInput by remember { mutableStateOf("") }
    var profileInput by remember { mutableStateOf("") }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            OutlinedButton(
                onClick = onBack,
                colors = ButtonDefaults.outlinedButtonColors(contentColor = semantics.accent)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        imageVector = GuardianIcons.ArrowBack,
                        contentDescription = "Back to Blocklist",
                        modifier = Modifier.size(18.dp)
                    )
                    Text("Back")
                }
            }
            OutlinedGuardianText(
                text = "Instagram Blocking",
                style = MaterialTheme.typography.headlineSmall
            )
        }

        Card(
            colors = guardianCardColors(),
            border = cardBorder,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("How It Works", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Whenever Instagram opens a blocked search or profile, Android Guardian returns to the Instagram Home screen automatically. " +
                        "Blocked search words also catch case variations, dotted/spaced spellings, and repeated letters without over-blocking unrelated words. " +
                        "Removing any word or profile requires a 5-quote challenge.",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        // Blocked Search Words Card
        Card(
            colors = guardianCardColors(),
            border = cardBorder,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Blocked Search Words", style = MaterialTheme.typography.titleMedium)
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = keywordInput,
                        onValueChange = { keywordInput = it },
                        label = { Text("Word or phrase") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    Button(
                        onClick = {
                            onAddKeyword(keywordInput)
                            keywordInput = ""
                        },
                        enabled = keywordInput.isNotBlank()
                    ) {
                        Text("Add")
                    }
                }
                if (state.instagramBlockedKeywords.isEmpty()) {
                    Text(
                        "No Instagram search words blocked yet.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    state.instagramBlockedKeywords.forEach { word ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = word,
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.weight(1f).padding(end = 8.dp)
                            )
                            OutlinedButton(
                                onClick = { onRequestRemoveKeyword(word) },
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = semantics.accent)
                            ) {
                                Text("Remove (5 Quotes)")
                            }
                        }
                    }
                }
            }
        }

        // Blocked Profiles Card
        Card(
            colors = guardianCardColors(),
            border = cardBorder,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Blocked Profiles", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Add Instagram usernames (or paste profile URLs). Returns to the Instagram Home screen when searching or opening the profile or close handle variants.",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = profileInput,
                        onValueChange = { profileInput = it },
                        label = { Text("Username or @handle") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    Button(
                        onClick = {
                            onAddProfile(profileInput)
                            profileInput = ""
                        },
                        enabled = profileInput.isNotBlank()
                    ) {
                        Text("Add")
                    }
                }
                if (state.instagramBlockedProfiles.isEmpty()) {
                    Text(
                        "No Instagram profiles blocked yet.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    state.instagramBlockedProfiles.forEach { profile ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "@$profile",
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.weight(1f).padding(end = 8.dp)
                            )
                            OutlinedButton(
                                onClick = { onRequestRemoveProfile(profile) },
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = semantics.accent)
                            ) {
                                Text("Remove (5 Quotes)")
                            }
                        }
                    }
                }
            }
        }
    }
}
