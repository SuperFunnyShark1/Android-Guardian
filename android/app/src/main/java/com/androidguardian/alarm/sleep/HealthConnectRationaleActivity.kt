package com.androidguardian.alarm.sleep

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.androidguardian.ui.theme.AndroidGuardianTheme
import com.androidguardian.ui.theme.GuardianThemeMode

/**
 * Required Android 14+ Health Connect permission rationale activity.
 */
class HealthConnectRationaleActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            AndroidGuardianTheme(mode = GuardianThemeMode.DefaultDark) {
                Scaffold { innerPadding ->
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding)
                            .padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Text(
                            text = "Sleep Stage Read Permission",
                            style = MaterialTheme.typography.headlineSmall
                        )
                        Text(
                            text = "Android Guardian reads your recent sleep stages locally on-device from Health Connect solely to avoid waking you directly out of Stage 3 Deep Sleep when your Galaxy Watch 7 provides fresh sleep stage data.",
                            style = MaterialTheme.typography.bodyMedium
                        )
                        Text(
                            text = "Note: Samsung Health often syncs Watch 7 sleep stages after waking up. If no fresh (<10 min) deep-sleep sample is present, Guardian Alarm rings on schedule without guessing.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Button(
                            onClick = { finish() },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Close")
                        }
                    }
                }
            }
        }
    }
}
