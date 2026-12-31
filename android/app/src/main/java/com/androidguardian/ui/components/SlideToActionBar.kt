package com.androidguardian.ui.components

import android.view.HapticFeedbackConstants
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.androidguardian.ui.theme.ChBorderStrong
import com.androidguardian.ui.theme.ChSurfaceDeep
import com.androidguardian.ui.theme.ChText
import com.androidguardian.ui.theme.GuardianIcons
import kotlin.math.roundToInt

/**
 * Horizontal slide-to-confirm action bar for Obsidian alarm dismissal/acceptance flows.
 * Tracks pointer position on the static outer track container so thumb offset animation never
 * fights drag deltas. Dragging >= 78% of the track triggers [onConfirmed]; releasing earlier
 * springs smoothly back to 0.
 */
@Composable
fun SlideToActionBar(
    label: String,
    accentColor: Color,
    modifier: Modifier = Modifier,
    resetKey: Any = label,
    confirmedLabel: String = "Opening...",
    enabled: Boolean = true,
    onDragStart: () -> Unit = {},
    onConfirmed: () -> Unit
) {
    val view = LocalView.current
    val density = LocalDensity.current
    val thumbSize = 52.dp
    val trackPadding = 4.dp

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .height(60.dp)
            .clip(RoundedCornerShape(30.dp))
            .background(ChSurfaceDeep)
            .border(BorderStroke(1.5.dp, accentColor.copy(alpha = 0.72f)), RoundedCornerShape(30.dp))
            .semantics {
                contentDescription = label
                if (enabled) {
                    onClick(label = label) {
                        onConfirmed()
                        true
                    }
                }
            }
            .padding(trackPadding)
    ) {
        val thumbPx = with(density) { thumbSize.toPx() }
        val maxOffsetPx = (constraints.maxWidth.toFloat() - thumbPx).coerceAtLeast(1f)
        var rawOffsetPx by remember(resetKey, label) { mutableFloatStateOf(0f) }
        var confirmed by remember(resetKey, label) { mutableStateOf(false) }
        val animatedOffsetPx by animateFloatAsState(
            targetValue = if (confirmed) maxOffsetPx else rawOffsetPx,
            label = "slideOffset"
        )
        val fraction = (animatedOffsetPx / maxOffsetPx).coerceIn(0f, 1f)

        val confirmThreshold = maxOffsetPx * 0.78f

        val trackTouchModifier = Modifier.pointerInput(resetKey, label, enabled, maxOffsetPx) {
            if (!enabled) return@pointerInput
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                if (confirmed) return@awaitEachGesture
                if (down.position.x <= thumbPx * 2.2f) {
                    onDragStart()
                    val postSlop = awaitHorizontalTouchSlopOrCancellation(down.id) { change, _ ->
                        change.consume()
                        rawOffsetPx = (change.position.x - thumbPx * 0.5f).coerceIn(0f, maxOffsetPx)
                    }
                    if (postSlop != null) {
                        rawOffsetPx = (postSlop.position.x - thumbPx * 0.5f).coerceIn(0f, maxOffsetPx)
                        if (!confirmed && rawOffsetPx >= confirmThreshold) {
                            confirmed = true
                            rawOffsetPx = maxOffsetPx
                            runCatching { view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS) }
                            onConfirmed()
                            return@awaitEachGesture
                        }
                        horizontalDrag(postSlop.id) { change ->
                            change.consume()
                            rawOffsetPx = (change.position.x - thumbPx * 0.5f).coerceIn(0f, maxOffsetPx)
                            if (!confirmed && rawOffsetPx >= confirmThreshold) {
                                confirmed = true
                                rawOffsetPx = maxOffsetPx
                                runCatching { view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS) }
                                onConfirmed()
                            }
                        }
                        if (!confirmed) {
                            rawOffsetPx = 0f
                        }
                    } else if (!confirmed) {
                        rawOffsetPx = 0f
                    }
                }
            }
        }

        Box(modifier = Modifier.fillMaxSize().then(trackTouchModifier)) {
            if (fraction > 0.01f) {
                Box(
                    modifier = Modifier
                        .fillMaxHeight()
                        .fillMaxWidth((fraction + 0.14f).coerceIn(0.14f, 1f))
                        .clip(RoundedCornerShape(26.dp))
                        .background(accentColor.copy(alpha = 0.24f))
                )
            }

            Text(
                text = if (confirmed) confirmedLabel else "$label  >>>",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = ChText.copy(alpha = (1f - fraction * 0.65f).coerceIn(0.35f, 1f)),
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(start = thumbSize * 0.65f, end = 12.dp)
            )

            Box(
                modifier = Modifier
                    .offset { IntOffset(animatedOffsetPx.roundToInt(), 0) }
                    .size(thumbSize)
                    .clip(CircleShape)
                    .background(if (enabled) accentColor else ChBorderStrong),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = GuardianIcons.Alarm,
                    contentDescription = null,
                    tint = Color(0xFF0A0803),
                    modifier = Modifier.size(24.dp)
                )
            }
        }
    }
}
