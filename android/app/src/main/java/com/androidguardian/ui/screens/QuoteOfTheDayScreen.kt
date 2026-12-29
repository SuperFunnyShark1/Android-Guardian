package com.androidguardian.ui.screens

import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material.icons.filled.WbSunny
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import com.androidguardian.data.LoadedArtwork
import com.androidguardian.ui.QuoteOfTheDayState
import com.androidguardian.ui.theme.QotdBorder
import com.androidguardian.ui.theme.QotdCard
import com.androidguardian.ui.theme.QotdCardWarm
import com.androidguardian.ui.theme.QotdGold
import com.androidguardian.ui.theme.QotdGoldDeep
import com.androidguardian.ui.theme.QotdHopeGreen
import com.androidguardian.ui.theme.QotdInk
import com.androidguardian.ui.theme.QotdMuted
import com.androidguardian.ui.theme.QuoteAttributionStyle
import com.androidguardian.ui.theme.QuotePassageStyle

@Composable
fun QuoteOfTheDayScreen(
    qotd: QuoteOfTheDayState?,
    artwork: LoadedArtwork?,
    isCarriedToday: Boolean,
    offset: Int,
    onStepOffset: (Int) -> Unit,
    onResetToday: () -> Unit,
    onToggleCarryIntoToday: (Long) -> Unit
) {
    val context = LocalContext.current
    var showExplanation by rememberSaveable(qotd?.quoteId) { mutableStateOf(false) }

    val player = remember { ExoPlayer.Builder(context).build() }
    DisposableEffect(Unit) {
        onDispose { player.release() }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Radiant Dawn header
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.WbSunny,
                    contentDescription = null,
                    tint = QotdGold
                )
                Column {
                    Text(
                        text = "Quote of the Day",
                        style = MaterialTheme.typography.headlineSmall,
                        color = QotdInk
                    )
                    Text(
                        text = qotd?.formattedDate ?: "Today",
                        style = MaterialTheme.typography.labelMedium,
                        color = QotdMuted
                    )
                }
            }
            if (qotd != null) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = QotdCardWarm,
                    border = BorderStroke(1.dp, QotdBorder)
                ) {
                    Text(
                        text = "#${qotd.index + 1} / ${qotd.totalQuotes}",
                        style = MaterialTheme.typography.labelMedium,
                        color = QotdGoldDeep,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
            }
        }

        if (qotd == null) {
            Card(
                colors = CardDefaults.cardColors(containerColor = QotdCard),
                border = BorderStroke(1.dp, QotdBorder),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    "Unable to load Quote of the Day.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = QotdInk,
                    modifier = Modifier.padding(16.dp)
                )
            }
            return@Column
        }

        // Featured Western public-domain artwork
        if (artwork != null && !artwork.bitmap.isRecycled) {
            Card(
                colors = CardDefaults.cardColors(containerColor = QotdCard),
                border = BorderStroke(1.dp, QotdBorder),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Image(
                        bitmap = artwork.bitmap.asImageBitmap(),
                        contentDescription = artwork.entry.title,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 180.dp, max = 300.dp)
                            .clip(RoundedCornerShape(10.dp))
                    )
                    Text(
                        text = "${artwork.entry.title} — ${artwork.entry.artist} (${artwork.entry.year})",
                        style = MaterialTheme.typography.titleSmall,
                        color = QotdInk,
                        fontWeight = FontWeight.SemiBold
                    )
                    if (artwork.entry.significance.isNotBlank()) {
                        Text(
                            text = artwork.entry.significance,
                            style = MaterialTheme.typography.bodySmall,
                            color = QotdMuted
                        )
                    }
                }
            }
        }

        // Quote passage card
        Card(
            colors = CardDefaults.cardColors(containerColor = QotdCard),
            border = BorderStroke(1.dp, QotdBorder),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = qotd.categoryLabel.uppercase(),
                    style = MaterialTheme.typography.labelMedium,
                    color = QotdGoldDeep,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "“${qotd.text}”",
                    style = QuotePassageStyle.copy(color = QotdInk)
                )
                Text(
                    text = qotd.attribution,
                    style = QuoteAttributionStyle.copy(color = QotdGoldDeep)
                )

                val normalizedAudioPath = remember(qotd.audioFile) {
                    qotd.audioFile?.trimStart('/')?.let { raw ->
                        if (raw.startsWith("audio/")) raw else "audio/$raw"
                    }
                }
                val audioAvailable = remember(normalizedAudioPath) {
                    if (normalizedAudioPath.isNullOrBlank()) false else runCatching {
                        context.assets.open(normalizedAudioPath).use { true }
                    }.getOrDefault(false)
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedButton(
                        onClick = {
                            if (audioAvailable && normalizedAudioPath != null) {
                                player.setMediaItem(MediaItem.fromUri(Uri.parse("asset:///$normalizedAudioPath")))
                                player.prepare()
                                player.play()
                            }
                        },
                        enabled = audioAvailable,
                        border = BorderStroke(1.dp, QotdBorder)
                    ) {
                        Icon(
                            imageVector = Icons.Default.VolumeUp,
                            contentDescription = null,
                            tint = QotdGoldDeep,
                            modifier = Modifier.padding(end = 6.dp)
                        )
                        Text(
                            if (audioAvailable) "Listen (James)" else "Audio Not Synced",
                            color = QotdInk
                        )
                    }

                    TextButton(onClick = { showExplanation = !showExplanation }) {
                        Text(
                            if (showExplanation) "Hide Explanation" else "Show Explanation",
                            color = QotdGoldDeep
                        )
                        Icon(
                            imageVector = if (showExplanation) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                            contentDescription = null,
                            tint = QotdGoldDeep
                        )
                    }
                }

                if (showExplanation && qotd.explanation.isNotBlank()) {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = QotdCardWarm),
                        border = BorderStroke(1.dp, QotdBorder),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = qotd.explanation,
                            style = MaterialTheme.typography.bodyMedium,
                            color = QotdInk,
                            modifier = Modifier.padding(12.dp)
                        )
                    }
                }
            }
        }

        // Carry Into Today commitment button
        Button(
            onClick = { onToggleCarryIntoToday(qotd.dayNum) },
            colors = ButtonDefaults.buttonColors(
                containerColor = if (isCarriedToday) QotdHopeGreen else QotdGold,
                contentColor = MaterialTheme.colorScheme.onPrimary
            ),
            modifier = Modifier.fillMaxWidth()
        ) {
            if (isCarriedToday) {
                Icon(
                    imageVector = Icons.Default.CheckCircle,
                    contentDescription = null,
                    modifier = Modifier.padding(end = 6.dp)
                )
                Text("Carried Into Today")
            } else {
                Text("Carry Into Today")
            }
        }

        // Browse controls
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedButton(
                onClick = { onStepOffset(-1) },
                border = BorderStroke(1.dp, QotdBorder),
                modifier = Modifier.weight(1f)
            ) {
                Text("Previous", color = QotdInk)
            }
            OutlinedButton(
                onClick = onResetToday,
                enabled = offset != 0,
                border = BorderStroke(1.dp, QotdBorder),
                modifier = Modifier.weight(1f)
            ) {
                Text("Today", color = if (offset != 0) QotdGoldDeep else QotdMuted)
            }
            OutlinedButton(
                onClick = { onStepOffset(1) },
                border = BorderStroke(1.dp, QotdBorder),
                modifier = Modifier.weight(1f)
            ) {
                Text("Next", color = QotdInk)
            }
        }
    }
}
