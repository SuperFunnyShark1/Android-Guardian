package com.androidguardian.ui.theme

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

private class StarSpec(
    val xFrac: Float,
    val yFrac: Float,
    val radiusDp: Float,
    val twinkleSpeed: Float,
    val phase: Float,
    val color: Color,
    val isHero: Boolean
)

private class FlakeSpec(
    val xFrac: Float,
    val yOffset: Float,
    val fallSpeed: Float,
    val swayAmpDp: Float,
    val swayFreq: Float,
    val phase: Float,
    val sizeDp: Float,
    val rotSpeed: Float,
    val baseAlpha: Float,
    val detailedCrystal: Boolean
)

private class BatSpec(
    val startXFrac: Float,
    val yFrac: Float,
    val speedX: Float,
    val bobAmpDp: Float,
    val flapSpeed: Float,
    val phase: Float,
    val sizeDp: Float,
    val alpha: Float
)

private class EmberSpec(
    val xFrac: Float,
    val yOffset: Float,
    val riseSpeed: Float,
    val swayAmpDp: Float,
    val phase: Float,
    val radiusDp: Float,
    val color: Color
)

@Composable
fun AnimatedThemeBackground(
    theme: ResolvedAppTheme,
    modifier: Modifier = Modifier
) {
    val lifecycleOwner = LocalLifecycleOwner.current
    var isResumed by remember {
        mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
    }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> isResumed = true
                Lifecycle.Event.ON_PAUSE -> isResumed = false
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    var animSeconds by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(theme, isResumed) {
        if (!isResumed) return@LaunchedEffect
        var lastNanos = 0L
        while (true) {
            withFrameNanos { frameNanos ->
                // Cap at ~60 redraws a second: these slow drifts look the same on a 120 Hz screen
                if (lastNanos == 0L) {
                    lastNanos = frameNanos
                } else if (frameNanos - lastNanos >= MIN_REDRAW_INTERVAL_NANOS) {
                    val dt = ((frameNanos - lastNanos) / 1_000_000_000f).coerceIn(0f, 0.05f)
                    animSeconds += dt
                    lastNanos = frameNanos
                }
            }
        }
    }

    val stars = remember(theme) {
        if (theme != ResolvedAppTheme.DEFAULT) emptyList() else {
            val rng = Random(2026001)
            val colors = listOf(Color(0xFFEEF4FF), Color(0xFFB8D6FF), Color(0xFFFFE7B3))
            List(78) { idx ->
                val isHero = idx < 15
                StarSpec(
                    xFrac = rng.nextFloat(),
                    yFrac = rng.nextFloat() * 0.88f,
                    radiusDp = if (isHero) 1.8f + rng.nextFloat() * 1.4f else 0.7f + rng.nextFloat() * 1.1f,
                    twinkleSpeed = 0.8f + rng.nextFloat() * 2.2f,
                    phase = rng.nextFloat() * (2f * PI.toFloat()),
                    color = colors[idx % colors.size],
                    isHero = isHero
                )
            }
        }
    }

    val snowflakes = remember(theme) {
        if (theme != ResolvedAppTheme.CHRISTMAS) emptyList() else {
            val rng = Random(20261225)
            List(56) { idx ->
                val crystal = idx < 22
                FlakeSpec(
                    xFrac = rng.nextFloat(),
                    yOffset = rng.nextFloat(),
                    fallSpeed = if (crystal) 0.055f + rng.nextFloat() * 0.055f else 0.032f + rng.nextFloat() * 0.038f,
                    swayAmpDp = if (crystal) 12f + rng.nextFloat() * 16f else 6f + rng.nextFloat() * 10f,
                    swayFreq = 0.7f + rng.nextFloat() * 1.1f,
                    phase = rng.nextFloat() * (2f * PI.toFloat()),
                    sizeDp = if (crystal) 5.5f + rng.nextFloat() * 5.5f else 1.8f + rng.nextFloat() * 2.0f,
                    rotSpeed = (if (idx % 2 == 0) 1f else -1f) * (0.4f + rng.nextFloat() * 0.9f),
                    baseAlpha = if (crystal) 0.50f + rng.nextFloat() * 0.35f else 0.28f + rng.nextFloat() * 0.30f,
                    detailedCrystal = crystal
                )
            }
        }
    }

    val bats = remember(theme) {
        if (theme != ResolvedAppTheme.HALLOWEEN) emptyList() else {
            val rng = Random(20261031)
            List(7) { idx ->
                BatSpec(
                    startXFrac = rng.nextFloat(),
                    yFrac = 0.10f + rng.nextFloat() * 0.42f,
                    speedX = (if (idx % 2 == 0) 1f else -1f) * (0.045f + rng.nextFloat() * 0.045f),
                    bobAmpDp = 6f + rng.nextFloat() * 10f,
                    flapSpeed = 6.5f + rng.nextFloat() * 3.5f,
                    phase = rng.nextFloat() * (2f * PI.toFloat()),
                    sizeDp = 12f + rng.nextFloat() * 8f,
                    alpha = 0.32f + rng.nextFloat() * 0.25f
                )
            }
        }
    }

    val embers = remember(theme) {
        if (theme != ResolvedAppTheme.HALLOWEEN) emptyList() else {
            val rng = Random(20261030)
            List(24) { idx ->
                EmberSpec(
                    xFrac = rng.nextFloat(),
                    yOffset = rng.nextFloat(),
                    riseSpeed = 0.035f + rng.nextFloat() * 0.045f,
                    swayAmpDp = 8f + rng.nextFloat() * 12f,
                    phase = rng.nextFloat() * (2f * PI.toFloat()),
                    radiusDp = 1.6f + rng.nextFloat() * 2.2f,
                    color = if (idx % 3 == 0) HallowViolet else HallowPumpkin
                )
            }
        }
    }

    val scratchPath = remember { Path() }

    Spacer(
        modifier = modifier
            .fillMaxSize()
            .drawWithCache {
                // Rebuilt only when the size or theme changes, not on every frame
                val glows = staticGlowsFor(theme, size)
                onDrawBehind {
                    val t = animSeconds
                    when (theme) {
                        ResolvedAppTheme.DEFAULT -> drawStarryNight(t, stars, glows)
                        ResolvedAppTheme.CHRISTMAS -> drawChristmasSnowSky(t, snowflakes, scratchPath, glows)
                        ResolvedAppTheme.HALLOWEEN -> drawHalloweenSky(t, bats, embers, scratchPath)
                    }
                }
            }
    )
}

private const val MIN_REDRAW_INTERVAL_NANOS = 15_000_000L

private val StarrySkyBrush = Brush.verticalGradient(
    colors = listOf(Color(0xFF050811), Color(0xFF0A101E), Color(0xFF10192C))
)
private val ChristmasSkyBrush = Brush.verticalGradient(
    colors = listOf(Color(0xFF071E13), Color(0xFF0F3221), Color(0xFF281016))
)
private val HalloweenSkyBrush = Brush.verticalGradient(
    colors = listOf(Color(0xFF0D0714), Color(0xFF160D22), Color(0xFF26122B))
)

private val ChristmasBulbColors = listOf(
    Color(0xFFFF4545), // Santa Red
    Color(0xFFFFD166), // Warm Gold
    Color(0xFF3CE389), // Garland Emerald
    Color(0xFF7BE3FF)  // Frost Blue
)

private class StaticGlow(color: Color, val center: Offset, val radius: Float) {
    val brush = Brush.radialGradient(
        colors = listOf(color, Color.Transparent),
        center = center,
        radius = radius
    )
}

private fun staticGlowsFor(theme: ResolvedAppTheme, size: Size): List<StaticGlow> {
    if (size.width <= 0f || size.height <= 0f) return emptyList()
    return when (theme) {
        // Soft nocturnal nebula glows
        ResolvedAppTheme.DEFAULT -> listOf(
            StaticGlow(
                color = Color(0xFF243B6B).copy(alpha = 0.20f),
                center = Offset(size.width * 0.22f, size.height * 0.24f),
                radius = size.width * 0.55f
            ),
            StaticGlow(
                color = Color(0xFF42311A).copy(alpha = 0.14f),
                center = Offset(size.width * 0.80f, size.height * 0.56f),
                radius = size.width * 0.45f
            )
        )
        // Warm golden Christmas hearth glow behind center/bottom
        ResolvedAppTheme.CHRISTMAS -> listOf(
            StaticGlow(
                color = Color(0xFFE53935).copy(alpha = 0.14f),
                center = Offset(size.width * 0.5f, size.height * 0.88f),
                radius = size.width * 0.72f
            )
        )
        ResolvedAppTheme.HALLOWEEN -> emptyList()
    }
}

private fun DrawScope.drawGlows(glows: List<StaticGlow>) {
    for (glow in glows) {
        drawCircle(brush = glow.brush, center = glow.center, radius = glow.radius)
    }
}

private fun DrawScope.drawStarryNight(t: Float, stars: List<StarSpec>, glows: List<StaticGlow>) {
    drawRect(brush = StarrySkyBrush)
    drawGlows(glows)

    for (star in stars) {
        val cx = star.xFrac * size.width
        val cy = star.yFrac * size.height
        val wave = 0.5f + 0.5f * sin(t * star.twinkleSpeed + star.phase)
        val alpha = 0.22f + 0.72f * wave
        val r = star.radiusDp.dp.toPx()

        if (star.isHero) {
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(star.color.copy(alpha = alpha * 0.45f), Color.Transparent),
                    center = Offset(cx, cy),
                    radius = r * 4.5f
                ),
                center = Offset(cx, cy),
                radius = r * 4.5f
            )
            val arm = r * (2.2f + 1.1f * wave)
            val flareColor = star.color.copy(alpha = alpha * 0.85f)
            drawLine(flareColor, Offset(cx - arm, cy), Offset(cx + arm, cy), strokeWidth = 1.2f)
            drawLine(flareColor, Offset(cx, cy - arm), Offset(cx, cy + arm), strokeWidth = 1.2f)
        }

        drawCircle(
            color = star.color.copy(alpha = alpha),
            radius = r,
            center = Offset(cx, cy)
        )
    }

    // Periodic shooting star every 8.5 seconds
    val cycle = t % 8.5f
    if (cycle < 1.15f) {
        val p = cycle / 1.15f
        val startX = size.width * 0.12f
        val startY = size.height * 0.10f
        val headX = startX + p * size.width * 0.68f
        val headY = startY + p * size.height * 0.26f
        val tailLen = size.width * 0.16f
        val tailX = headX - tailLen * 0.92f
        val tailY = headY - tailLen * 0.36f
        val fade = sin(p * PI.toFloat()).coerceIn(0f, 1f)

        drawLine(
            brush = Brush.linearGradient(
                colors = listOf(Color.Transparent, Color(0xFFD6E8FF).copy(alpha = 0.85f * fade)),
                start = Offset(tailX, tailY),
                end = Offset(headX, headY)
            ),
            start = Offset(tailX, tailY),
            end = Offset(headX, headY),
            strokeWidth = 2.6f,
            cap = StrokeCap.Round
        )
        drawCircle(
            color = Color.White.copy(alpha = fade),
            radius = 3.2f,
            center = Offset(headX, headY)
        )
    }
}

private fun DrawScope.drawChristmasSnowSky(
    t: Float,
    snowflakes: List<FlakeSpec>,
    scratchPath: Path,
    glows: List<StaticGlow>
) {
    drawRect(brush = ChristmasSkyBrush)
    drawGlows(glows)

    // Subtle snow-dusted pine silhouette at the lower horizon
    val horizonY = size.height
    val pineBaseY = horizonY - 46.dp.toPx()
    scratchPath.reset()
    scratchPath.moveTo(0f, horizonY)
    val peaks = 7
    val segW = size.width / peaks
    for (i in 0 until peaks) {
        val leftX = i * segW
        val midX = leftX + segW * 0.5f
        val peakH = if (i % 2 == 0) 44.dp.toPx() else 30.dp.toPx()
        scratchPath.lineTo(leftX + segW * 0.12f, pineBaseY + 20.dp.toPx())
        scratchPath.lineTo(midX, pineBaseY - peakH)
        scratchPath.lineTo(leftX + segW * 0.88f, pineBaseY + 20.dp.toPx())
    }
    scratchPath.lineTo(size.width, horizonY)
    scratchPath.close()
    drawPath(scratchPath, color = Color(0xFF071A10).copy(alpha = 0.55f))

    // Scalloped fairy-light garland cord along top edge
    val wireTopY = 6.dp.toPx()
    val wireSagY = 20.dp.toPx()
    val arches = 4
    val archW = size.width / arches
    scratchPath.reset()
    scratchPath.moveTo(0f, wireTopY)
    for (i in 0 until arches) {
        val x0 = i * archW
        val ctrlX = x0 + archW * 0.5f
        val endX = x0 + archW
        scratchPath.quadraticTo(ctrlX, wireSagY, endX, wireTopY)
    }
    drawPath(
        path = scratchPath,
        color = Color(0xFF1F4D36).copy(alpha = 0.85f),
        style = Stroke(width = 2.2.dp.toPx(), cap = StrokeCap.Round)
    )

    // 11 twinkling holiday bulbs
    val bulbCount = 11
    for (b in 0 until bulbCount) {
        val u = (b + 0.5f) / bulbCount.toFloat()
        val bx = u * size.width
        val localArch = (u * arches) % 1f
        val by = wireTopY + 2f * localArch * (1f - localArch) * (wireSagY - wireTopY) + 3.dp.toPx()
        val bulbColor = ChristmasBulbColors[b % ChristmasBulbColors.size]
        val pulse = 0.55f + 0.45f * sin(t * 2.4f + b * 0.9f)
        val glowR = 14.dp.toPx() * (0.85f + 0.25f * pulse)

        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(bulbColor.copy(alpha = 0.48f * pulse), Color.Transparent),
                center = Offset(bx, by),
                radius = glowR
            ),
            center = Offset(bx, by),
            radius = glowR
        )
        drawCircle(
            color = bulbColor.copy(alpha = 0.78f + 0.22f * pulse),
            radius = 3.2.dp.toPx(),
            center = Offset(bx, by)
        )
        drawCircle(
            color = Color.White.copy(alpha = 0.65f * pulse),
            radius = 1.2.dp.toPx(),
            center = Offset(bx - 0.8.dp.toPx(), by - 0.8.dp.toPx())
        )
    }

    // Raining snowflakes (background flurries + foreground 6-point rotating crystals)
    for (flake in snowflakes) {
        val yProgress = (flake.yOffset + t * flake.fallSpeed) % 1.12f - 0.06f
        val cy = yProgress * size.height
        val sway = sin(t * flake.swayFreq + flake.phase) * flake.swayAmpDp.dp.toPx()
        val cx = flake.xFrac * size.width + sway
        val r = flake.sizeDp.dp.toPx()
        val col = Color(0xFFF6FAFF).copy(alpha = flake.baseAlpha)

        if (!flake.detailedCrystal) {
            drawCircle(color = col, radius = r, center = Offset(cx, cy))
        } else {
            val angle0 = t * flake.rotSpeed + flake.phase
            val strokeW = (r * 0.16f).coerceIn(1.2f, 2.6f)
            for (arm in 0 until 3) {
                val theta = angle0 + arm * (PI.toFloat() / 3f)
                val dx = cos(theta)
                val dy = sin(theta)
                drawLine(
                    color = col,
                    start = Offset(cx - dx * r, cy - dy * r),
                    end = Offset(cx + dx * r, cy + dy * r),
                    strokeWidth = strokeW,
                    cap = StrokeCap.Round
                )
                // Side branches on both halves of each axis
                val branchDist = r * 0.62f
                val branchLen = r * 0.34f
                for (side in 0..1) {
                    val sign = if (side == 0) -1f else 1f
                    val bx = cx + dx * branchDist * sign
                    val by = cy + dy * branchDist * sign
                    val b1Theta = theta + (if (sign > 0) 0.58f else PI.toFloat() - 0.58f)
                    val b2Theta = theta - (if (sign > 0) 0.58f else -(PI.toFloat() - 0.58f))
                    drawLine(
                        color = col,
                        start = Offset(bx, by),
                        end = Offset(bx + cos(b1Theta) * branchLen, by + sin(b1Theta) * branchLen),
                        strokeWidth = strokeW * 0.85f,
                        cap = StrokeCap.Round
                    )
                    drawLine(
                        color = col,
                        start = Offset(bx, by),
                        end = Offset(bx + cos(b2Theta) * branchLen, by + sin(b2Theta) * branchLen),
                        strokeWidth = strokeW * 0.85f,
                        cap = StrokeCap.Round
                    )
                }
            }
        }
    }
}

private fun DrawScope.drawHalloweenSky(
    t: Float,
    bats: List<BatSpec>,
    embers: List<EmberSpec>,
    scratchPath: Path
) {
    drawRect(brush = HalloweenSkyBrush)

    // Delicate top-left cobweb filigree
    val webMax = 105.dp.toPx()
    val webColor = Color(0xFFD9C6EE).copy(alpha = 0.14f)
    for (s in 0..5) {
        val a = (s / 5f) * (PI.toFloat() * 0.5f)
        drawLine(webColor, Offset.Zero, Offset(cos(a) * webMax, sin(a) * webMax), strokeWidth = 1.2f)
    }
    for (ring in 1..4) {
        val rr = webMax * (ring / 4f)
        scratchPath.reset()
        for (s in 0 until 5) {
            val a1 = (s / 5f) * (PI.toFloat() * 0.5f)
            val a2 = ((s + 1) / 5f) * (PI.toFloat() * 0.5f)
            val p1x = cos(a1) * rr
            val p1y = sin(a1) * rr
            val p2x = cos(a2) * rr
            val p2y = sin(a2) * rr
            val midA = (a1 + a2) * 0.5f
            val sag = rr * 0.84f
            if (s == 0) scratchPath.moveTo(p1x, p1y)
            scratchPath.quadraticTo(cos(midA) * sag, sin(midA) * sag, p2x, p2y)
        }
        drawPath(scratchPath, color = webColor, style = Stroke(width = 1.1f))
    }

    // Glowing harvest crescent moon (upper-right)
    val moonCenter = Offset(size.width * 0.83f, size.height * 0.14f)
    val moonR = 26.dp.toPx()
    val moonPulse = 0.88f + 0.12f * sin(t * 1.4f)
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(Color(0xFFFFB24A).copy(alpha = 0.30f * moonPulse), Color.Transparent),
            center = moonCenter,
            radius = moonR * 3.4f
        ),
        center = moonCenter,
        radius = moonR * 3.4f
    )
    scratchPath.reset()
    val topPt = Offset(moonCenter.x + moonR * 0.15f, moonCenter.y - moonR)
    val botPt = Offset(moonCenter.x + moonR * 0.15f, moonCenter.y + moonR)
    scratchPath.moveTo(topPt.x, topPt.y)
    scratchPath.cubicTo(
        moonCenter.x - moonR * 1.10f, moonCenter.y - moonR * 0.60f,
        moonCenter.x - moonR * 1.10f, moonCenter.y + moonR * 0.60f,
        botPt.x, botPt.y
    )
    scratchPath.cubicTo(
        moonCenter.x - moonR * 0.35f, moonCenter.y + moonR * 0.48f,
        moonCenter.x - moonR * 0.35f, moonCenter.y - moonR * 0.48f,
        topPt.x, topPt.y
    )
    scratchPath.close()
    drawPath(scratchPath, color = Color(0xFFFFD485).copy(alpha = 0.88f))

    // Subtle drifting violet mist wisps
    for (m in 0 until 3) {
        val drift = ((0.2f * m + t * 0.018f) % 1.4f) - 0.2f
        val mx = drift * size.width
        val my = size.height * (0.38f + m * 0.22f)
        drawOval(
            brush = Brush.radialGradient(
                colors = listOf(HallowViolet.copy(alpha = 0.08f), Color.Transparent),
                center = Offset(mx, my),
                radius = size.width * 0.45f
            ),
            topLeft = Offset(mx - size.width * 0.45f, my - 55.dp.toPx()),
            size = Size(size.width * 0.90f, 110.dp.toPx())
        )
    }

    // Rising pumpkin-orange and spectral-violet embers
    for (ember in embers) {
        val yProgress = 1.06f - ((ember.yOffset + t * ember.riseSpeed) % 1.12f)
        val ey = yProgress * size.height
        val ex = ember.xFrac * size.width + sin(t * 1.3f + ember.phase) * ember.swayAmpDp.dp.toPx()
        val flicker = 0.35f + 0.55f * (0.5f + 0.5f * sin(t * 3.1f + ember.phase))
        val r = ember.radiusDp.dp.toPx()
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(ember.color.copy(alpha = flicker * 0.55f), Color.Transparent),
                center = Offset(ex, ey),
                radius = r * 3.6f
            ),
            center = Offset(ex, ey),
            radius = r * 3.6f
        )
        drawCircle(
            color = ember.color.copy(alpha = flicker),
            radius = r,
            center = Offset(ex, ey)
        )
    }

    // Gliding flapping bats
    for (bat in bats) {
        var frac = (bat.startXFrac + t * bat.speedX) % 1.24f
        if (frac < 0f) frac += 1.24f
        val bx = (frac - 0.12f) * size.width
        val by = bat.yFrac * size.height + sin(t * 1.6f + bat.phase) * bat.bobAmpDp.dp.toPx()
        val w = bat.sizeDp.dp.toPx()
        val flap = sin(t * bat.flapSpeed + bat.phase)
        val wingTipY = by - w * 0.42f * flap
        val wingMidY = by - w * 0.25f * (0.4f + 0.6f * flap)

        scratchPath.reset()
        scratchPath.moveTo(bx, by - w * 0.14f)
        scratchPath.quadraticTo(bx - w * 0.48f, wingMidY - w * 0.35f, bx - w, wingTipY)
        scratchPath.quadraticTo(bx - w * 0.55f, by + w * 0.18f, bx - w * 0.18f, by + w * 0.22f)
        scratchPath.lineTo(bx, by + w * 0.30f)
        scratchPath.lineTo(bx + w * 0.18f, by + w * 0.22f)
        scratchPath.quadraticTo(bx + w * 0.55f, by + w * 0.18f, bx + w, wingTipY)
        scratchPath.quadraticTo(bx + w * 0.48f, wingMidY - w * 0.35f, bx, by - w * 0.14f)
        scratchPath.close()

        drawPath(scratchPath, color = Color(0xFF07040C).copy(alpha = bat.alpha))
    }
}
