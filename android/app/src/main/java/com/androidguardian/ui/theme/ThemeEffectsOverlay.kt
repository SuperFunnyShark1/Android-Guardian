package com.androidguardian.ui.theme

import android.os.SystemClock
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

internal enum class BurstShape {
    SPARK_DOT,
    STAR_4PT,
    SNOWFLAKE_6PT,
    MINI_BAT,
    RING
}

internal class FxParticle {
    var active: Boolean = false
    var x: Float = 0f
    var y: Float = 0f
    var vx: Float = 0f
    var vy: Float = 0f
    var gravity: Float = 0f
    var age: Float = 0f
    var life: Float = 0.5f
    var startRadius: Float = 6f
    var endRadius: Float = 2f
    var rotation: Float = 0f
    var rotSpeed: Float = 0f
    var color: Color = Color.White
    var shape: BurstShape = BurstShape.SPARK_DOT
}

@Stable
class ThemeEffectsController(
    private val soundEngine: ThemeSoundPlayer,
    private val clockMs: () -> Long = { SystemClock.uptimeMillis() }
) {
    var currentTheme: ResolvedAppTheme = ResolvedAppTheme.DEFAULT
    var fxAllowed: Boolean = true
    var soundEnabled: Boolean = true

    internal val pool = Array(MAX_PARTICLES) { FxParticle() }
    internal var hasActiveFx by mutableStateOf(false)
    internal var frameTick by mutableIntStateOf(0)

    internal var tabPulseActive: Boolean = false
    internal var tabPulseOrigin: Offset = Offset.Zero
    internal var tabPulseAge: Float = 0f
    internal var tabPulseColor: Color = Color.White

    private val rng = Random(777)
    private var lastPriorityBurstMs: Long = 0L

    fun onTap(position: Offset) {
        if (!fxAllowed || currentTheme == ResolvedAppTheme.DEFAULT) return
        val now = clockMs()
        if (now - lastPriorityBurstMs < PRIORITY_GUARD_MS) return

        spawnBurst(
            theme = currentTheme,
            origin = position,
            count = 11,
            speedScale = 1.0f,
            upwardBias = 65f,
            ringRadiusEnd = 82f
        )
        if (soundEnabled) {
            soundEngine.playClick(currentTheme)
        }
    }

    fun onTabSwitch(
        tabIndex: Int,
        tabCount: Int,
        widthPx: Float,
        heightPx: Float,
        bottomNavHeightPx: Float
    ) {
        if (!fxAllowed || currentTheme == ResolvedAppTheme.DEFAULT) return
        lastPriorityBurstMs = clockMs()
        val safeCount = tabCount.coerceAtLeast(1)
        val centerX = if (widthPx > 0f) {
            ((tabIndex + 0.5f) / safeCount.toFloat()) * widthPx
        } else {
            200f
        }
        val originY = (heightPx - bottomNavHeightPx * 0.5f).coerceAtLeast(0f)
        val origin = Offset(centerX, originY)

        tabPulseActive = true
        tabPulseOrigin = origin
        tabPulseAge = 0f
        tabPulseColor = when (currentTheme) {
            ResolvedAppTheme.CHRISTMAS -> XmasGold
            ResolvedAppTheme.HALLOWEEN -> HallowPumpkin
            ResolvedAppTheme.DEFAULT -> Color(0xFFB8D6FF)
        }

        spawnBurst(
            theme = currentTheme,
            origin = origin,
            count = 16,
            speedScale = 1.35f,
            upwardBias = 210f,
            ringRadiusEnd = 130f
        )
        if (soundEnabled) {
            soundEngine.playTabSwitch(currentTheme)
        }
    }

    fun onThemeSelect(newTheme: ResolvedAppTheme, origin: Offset) {
        if (!fxAllowed || newTheme == ResolvedAppTheme.DEFAULT) {
            clearAll()
            return
        }
        lastPriorityBurstMs = clockMs()
        tabPulseActive = true
        tabPulseOrigin = origin
        tabPulseAge = 0f
        tabPulseColor = when (newTheme) {
            ResolvedAppTheme.CHRISTMAS -> XmasHollyRed
            ResolvedAppTheme.HALLOWEEN -> HallowPumpkin
            ResolvedAppTheme.DEFAULT -> AccentAmber
        }
        spawnBurst(
            theme = newTheme,
            origin = origin,
            count = 22,
            speedScale = 1.45f,
            upwardBias = 110f,
            ringRadiusEnd = 175f
        )
        if (soundEnabled) {
            soundEngine.playThemeSelect(newTheme)
        }
    }

    fun clearAll() {
        for (p in pool) {
            p.active = false
        }
        tabPulseActive = false
        hasActiveFx = false
    }

    internal fun stepFrame(dt: Float): Boolean {
        var anyAlive = false
        for (p in pool) {
            if (!p.active) continue
            p.age += dt
            if (p.age >= p.life) {
                p.active = false
                continue
            }
            p.x += p.vx * dt
            p.y += p.vy * dt
            p.vy += p.gravity * dt
            p.vx *= (1f - 1.4f * dt).coerceAtLeast(0.5f)
            p.rotation += p.rotSpeed * dt
            anyAlive = true
        }
        if (tabPulseActive) {
            tabPulseAge += dt
            if (tabPulseAge >= TAB_PULSE_LIFE) {
                tabPulseActive = false
            } else {
                anyAlive = true
            }
        }
        hasActiveFx = anyAlive
        frameTick++
        return anyAlive
    }

    private fun allocateSlot(): FxParticle {
        for (p in pool) {
            if (!p.active) return p
        }
        // Evict oldest particle if bounded pool is full
        var oldest = pool[0]
        for (i in 1 until pool.size) {
            if (pool[i].age > oldest.age) oldest = pool[i]
        }
        return oldest
    }

    private fun spawnBurst(
        theme: ResolvedAppTheme,
        origin: Offset,
        count: Int,
        speedScale: Float,
        upwardBias: Float,
        ringRadiusEnd: Float
    ) {
        // Expanding themed ring
        allocateSlot().apply {
            active = true
            x = origin.x
            y = origin.y
            vx = 0f
            vy = 0f
            gravity = 0f
            age = 0f
            life = 0.42f
            startRadius = 10f
            endRadius = ringRadiusEnd
            rotation = 0f
            rotSpeed = 0f
            shape = BurstShape.RING
            color = when (theme) {
                ResolvedAppTheme.CHRISTMAS -> XmasGold
                ResolvedAppTheme.HALLOWEEN -> HallowPumpkin
                ResolvedAppTheme.DEFAULT -> Color(0xFFCDE2FF)
            }
        }

        for (i in 0 until count) {
            val angle = rng.nextFloat() * (2f * PI.toFloat())
            val speed = (80f + rng.nextFloat() * 190f) * speedScale
            val p = allocateSlot()
            p.active = true
            p.x = origin.x
            p.y = origin.y
            p.vx = cos(angle) * speed
            p.vy = sin(angle) * speed - upwardBias
            p.age = 0f
            p.rotation = rng.nextFloat() * 3.14f
            p.rotSpeed = (rng.nextFloat() - 0.5f) * 6f

            when (theme) {
                ResolvedAppTheme.CHRISTMAS -> {
                    p.life = 0.48f + rng.nextFloat() * 0.34f
                    p.gravity = 190f
                    p.shape = when (i % 4) {
                        0 -> BurstShape.SNOWFLAKE_6PT
                        1 -> BurstShape.STAR_4PT
                        else -> BurstShape.SPARK_DOT
                    }
                    p.startRadius = if (p.shape == BurstShape.SNOWFLAKE_6PT) 12f else 9f
                    p.endRadius = 2f
                    p.color = when (i % 4) {
                        0 -> Color(0xFFF7FBFF)
                        1 -> XmasGold
                        2 -> XmasHollyRed
                        else -> XmasEmerald
                    }
                }
                ResolvedAppTheme.HALLOWEEN -> {
                    p.life = 0.50f + rng.nextFloat() * 0.36f
                    p.gravity = if (i % 5 == 0) -60f else 130f
                    p.shape = when {
                        i % 6 == 0 -> BurstShape.MINI_BAT
                        i % 3 == 0 -> BurstShape.STAR_4PT
                        else -> BurstShape.SPARK_DOT
                    }
                    p.startRadius = if (p.shape == BurstShape.MINI_BAT) 15f else 9f
                    p.endRadius = 2f
                    p.color = when (i % 3) {
                        0 -> HallowPumpkin
                        1 -> HallowViolet
                        else -> HallowMint
                    }
                }
                ResolvedAppTheme.DEFAULT -> {
                    p.life = 0.40f + rng.nextFloat() * 0.25f
                    p.gravity = 120f
                    p.shape = if (i % 3 == 0) BurstShape.STAR_4PT else BurstShape.SPARK_DOT
                    p.startRadius = 8f
                    p.endRadius = 1.5f
                    p.color = when (i % 3) {
                        0 -> Color(0xFFEEF4FF)
                        1 -> Color(0xFFB8D6FF)
                        else -> AccentAmber
                    }
                }
            }
        }
        hasActiveFx = true
    }

    companion object {
        private const val MAX_PARTICLES = 64
        private const val PRIORITY_GUARD_MS = 140L
        internal const val TAB_PULSE_LIFE = 0.36f
    }
}

val LocalThemeEffects = staticCompositionLocalOf<ThemeEffectsController?> { null }

@Composable
fun ThemeEffectsOverlay(
    controller: ThemeEffectsController,
    modifier: Modifier = Modifier
) {
    LaunchedEffect(controller.hasActiveFx) {
        if (!controller.hasActiveFx) return@LaunchedEffect
        var lastNanos = 0L
        while (controller.hasActiveFx) {
            withFrameNanos { frameNanos ->
                val dt = if (lastNanos == 0L) {
                    0.016f
                } else {
                    ((frameNanos - lastNanos) / 1_000_000_000f).coerceIn(0.001f, 0.05f)
                }
                lastNanos = frameNanos
                controller.stepFrame(dt)
            }
        }
    }

    if (!controller.hasActiveFx) return

    val scratchPath = androidx.compose.runtime.remember { Path() }
    val tick = controller.frameTick

    Canvas(modifier = modifier.fillMaxSize()) {
        // Read frameTick so Canvas redraws smoothly every active frame
        @Suppress("UNUSED_VARIABLE")
        val frame = tick

        if (controller.tabPulseActive) {
            val p = (controller.tabPulseAge / ThemeEffectsController.TAB_PULSE_LIFE).coerceIn(0f, 1f)
            val pulseAlpha = (1f - p) * 0.28f
            val r = 24.dp.toPx() + p * 120.dp.toPx()
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(controller.tabPulseColor.copy(alpha = pulseAlpha), Color.Transparent),
                    center = controller.tabPulseOrigin,
                    radius = r
                ),
                center = controller.tabPulseOrigin,
                radius = r
            )
        }

        for (particle in controller.pool) {
            if (!particle.active) continue
            val tNorm = (particle.age / particle.life).coerceIn(0f, 1f)
            val alpha = (1f - tNorm) * (1f - tNorm * 0.25f)
            val radius = particle.startRadius + (particle.endRadius - particle.startRadius) * tNorm
            val pos = Offset(particle.x, particle.y)
            val c = particle.color.copy(alpha = alpha)

            when (particle.shape) {
                BurstShape.RING -> {
                    val ringR = particle.startRadius + (particle.endRadius - particle.startRadius) * (1f - (1f - tNorm) * (1f - tNorm))
                    drawCircle(
                        color = particle.color.copy(alpha = alpha * 0.65f),
                        radius = ringR,
                        center = pos,
                        style = Stroke(width = 3.2f * (1f - tNorm * 0.6f))
                    )
                }
                BurstShape.SPARK_DOT -> {
                    drawCircle(
                        color = particle.color.copy(alpha = alpha * 0.35f),
                        radius = radius * 2.1f,
                        center = pos
                    )
                    drawCircle(color = c, radius = radius, center = pos)
                }
                BurstShape.STAR_4PT -> {
                    draw4PointStar(pos, radius * 1.45f, particle.rotation, c)
                }
                BurstShape.SNOWFLAKE_6PT -> {
                    for (arm in 0 until 3) {
                        val theta = particle.rotation + arm * (PI.toFloat() / 3f)
                        val dx = cos(theta) * radius
                        val dy = sin(theta) * radius
                        drawLine(
                            color = c,
                            start = Offset(pos.x - dx, pos.y - dy),
                            end = Offset(pos.x + dx, pos.y + dy),
                            strokeWidth = 2.0f,
                            cap = StrokeCap.Round
                        )
                    }
                }
                BurstShape.MINI_BAT -> {
                    val flap = sin(particle.age * 24f)
                    val w = radius
                    scratchPath.reset()
                    scratchPath.moveTo(pos.x, pos.y - w * 0.15f)
                    scratchPath.quadraticTo(pos.x - w * 0.5f, pos.y - w * 0.45f * flap, pos.x - w, pos.y - w * 0.35f * flap)
                    scratchPath.lineTo(pos.x - w * 0.25f, pos.y + w * 0.18f)
                    scratchPath.lineTo(pos.x, pos.y + w * 0.26f)
                    scratchPath.lineTo(pos.x + w * 0.25f, pos.y + w * 0.18f)
                    scratchPath.lineTo(pos.x + w, pos.y - w * 0.35f * flap)
                    scratchPath.quadraticTo(pos.x + w * 0.5f, pos.y - w * 0.45f * flap, pos.x, pos.y - w * 0.15f)
                    scratchPath.close()
                    drawPath(scratchPath, color = c)
                }
            }
        }
    }
}

private fun DrawScope.draw4PointStar(center: Offset, radius: Float, angle: Float, color: Color) {
    val c1 = cos(angle) * radius
    val s1 = sin(angle) * radius
    val c2 = cos(angle + PI.toFloat() * 0.5f) * radius
    val s2 = sin(angle + PI.toFloat() * 0.5f) * radius
    drawLine(color, Offset(center.x - c1, center.y - s1), Offset(center.x + c1, center.y + s1), strokeWidth = 2.4f, cap = StrokeCap.Round)
    drawLine(color, Offset(center.x - c2, center.y - s2), Offset(center.x + c2, center.y + s2), strokeWidth = 2.4f, cap = StrokeCap.Round)
    drawCircle(color, radius = radius * 0.26f, center = center)
}
