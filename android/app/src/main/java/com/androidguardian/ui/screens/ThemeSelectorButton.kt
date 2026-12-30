package com.androidguardian.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.androidguardian.ui.theme.AppThemePreference
import com.androidguardian.ui.theme.GuardianIcons
import com.androidguardian.ui.theme.LocalGuardianColors
import com.androidguardian.ui.theme.ResolvedAppTheme

@Composable
fun CompactThemeSelectorButton(
    preference: AppThemePreference,
    resolvedTheme: ResolvedAppTheme,
    onSelectPreference: (AppThemePreference) -> Unit,
    soundEnabled: Boolean = true,
    onToggleSound: (Boolean) -> Unit = {},
    modifier: Modifier = Modifier
) {
    var expanded by remember { mutableStateOf(false) }
    val semantics = LocalGuardianColors.current

    val currentIcon = when (resolvedTheme) {
        ResolvedAppTheme.CHRISTMAS -> GuardianIcons.AcUnit
        ResolvedAppTheme.HALLOWEEN -> GuardianIcons.HalloweenPumpkin
        ResolvedAppTheme.DEFAULT -> GuardianIcons.Palette
    }
    val shortLabel = when {
        preference == AppThemePreference.AUTO -> when (resolvedTheme) {
            ResolvedAppTheme.CHRISTMAS -> "Auto · Xmas"
            ResolvedAppTheme.HALLOWEEN -> "Auto · Oct"
            ResolvedAppTheme.DEFAULT -> "Auto"
        }
        preference == AppThemePreference.CHRISTMAS -> "Xmas"
        preference == AppThemePreference.HALLOWEEN -> "Oct"
        else -> "Theme"
    }

    Box(modifier = modifier) {
        Surface(
            onClick = { expanded = true },
            shape = RoundedCornerShape(18.dp),
            color = MaterialTheme.colorScheme.surfaceVariant,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Icon(
                    imageVector = currentIcon,
                    contentDescription = "Select theme",
                    tint = semantics.accent,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = shortLabel,
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                    softWrap = false,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Icon(
                    imageVector = GuardianIcons.ExpandMore,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(15.dp)
                )
            }
        }

        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false }
        ) {
            AppThemePreference.entries.forEach { option ->
                val optionIcon = when (option) {
                    AppThemePreference.AUTO -> GuardianIcons.AutoAwesome
                    AppThemePreference.DEFAULT -> GuardianIcons.DarkMode
                    AppThemePreference.CHRISTMAS -> GuardianIcons.AcUnit
                    AppThemePreference.HALLOWEEN -> GuardianIcons.HalloweenPumpkin
                }
                val isSelected = option == preference
                val subtitleText = if (option == AppThemePreference.AUTO && resolvedTheme != ResolvedAppTheme.DEFAULT) {
                    val activeName = if (resolvedTheme == ResolvedAppTheme.CHRISTMAS) "Christmas" else "Halloween"
                    "${option.subtitle} (Now: $activeName)"
                } else {
                    option.subtitle
                }
                DropdownMenuItem(
                    text = {
                        Column {
                            Text(
                                text = option.displayName,
                                style = MaterialTheme.typography.bodyMedium
                            )
                            Text(
                                text = subtitleText,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = optionIcon,
                            contentDescription = null,
                            tint = if (isSelected) semantics.accent else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp)
                        )
                    },
                    trailingIcon = if (isSelected) {
                        {
                            Icon(
                                imageVector = GuardianIcons.CheckCircle,
                                contentDescription = "Selected",
                                tint = semantics.success,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    } else {
                        null
                    },
                    onClick = {
                        expanded = false
                        onSelectPreference(option)
                    }
                )
            }

            HorizontalDivider()

            DropdownMenuItem(
                text = {
                    Column {
                        Text(
                            text = "Theme Sounds",
                            style = MaterialTheme.typography.bodyMedium
                        )
                        Text(
                            text = "Tap & tab sound effects (seasonal themes)",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                leadingIcon = {
                    Icon(
                        imageVector = if (soundEnabled) GuardianIcons.VolumeUp else GuardianIcons.VolumeOff,
                        contentDescription = null,
                        tint = if (soundEnabled) semantics.accent else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp)
                    )
                },
                trailingIcon = {
                    Text(
                        text = if (soundEnabled) "On" else "Off",
                        style = MaterialTheme.typography.labelMedium,
                        color = if (soundEnabled) semantics.success else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                },
                onClick = {
                    onToggleSound(!soundEnabled)
                }
            )
        }
    }
}
