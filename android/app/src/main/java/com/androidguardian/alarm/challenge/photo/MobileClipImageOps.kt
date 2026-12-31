package com.androidguardian.alarm.challenge.photo

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Pure-Kotlin ARGB image geometry & anti-aliased bilinear resampler matching
 * Pillow's `Image.Resampling.BILINEAR` separable tent filter and Python export
 * `make_views_for_framing` (`tta_3crop_lb_center_zoom`, `letterbox_256`,
 * `center_crop_256`, `squash_256`).
 *
 * Kept free of `android.graphics.*` dependencies so JVM unit tests verify
 * exact crop and resampling parity directly.
 */
data class ArgbImage(
    val width: Int,
    val height: Int,
    val pixels: IntArray
) {
    init {
        require(width > 0 && height > 0) { "Image dimensions must be positive: ${width}x${height}" }
        require(pixels.size >= width * height) {
            "Expected at least ${width * height} pixels, got ${pixels.size}"
        }
    }
}

object MobileClipImageOps {

    private data class Resample1DKernel(
        val starts: IntArray,
        val counts: IntArray,
        val offsets: IntArray,
        val weights: FloatArray
    )

    /**
     * Separable anti-aliased bilinear (triangle / tent) resampler matching Pillow's
     * `ImagingResampleHorizontal` / `ImagingResampleVertical` with `BILINEAR`.
     *
     * Avoids aliasing errors caused by Android's single-step `Canvas.drawBitmap`
     * when downscaling high-resolution captures (e.g., 2040 -> 256).
     */
    fun resampleBilinearAntiAliased(src: ArgbImage, outW: Int, outH: Int): ArgbImage {
        require(outW > 0 && outH > 0) { "Target dimensions must be positive: ${outW}x${outH}" }
        if (src.width == outW && src.height == outH) {
            return ArgbImage(outW, outH, src.pixels.copyOf(outW * outH))
        }

        val srcW = src.width
        val srcH = src.height
        val xKernel = buildTentKernel1D(srcW, outW)
        val yKernel = buildTentKernel1D(srcH, outH)

        // Horizontal pass: [srcH, srcW] -> 3 float planes [srcH, outW]
        val tmpSize = srcH * outW
        val rTmp = FloatArray(tmpSize)
        val gTmp = FloatArray(tmpSize)
        val bTmp = FloatArray(tmpSize)

        for (y in 0 until srcH) {
            val srcRowBase = y * srcW
            val dstRowBase = y * outW
            for (ox in 0 until outW) {
                val x0 = xKernel.starts[ox]
                val count = xKernel.counts[ox]
                val wBase = xKernel.offsets[ox]
                var accR = 0f
                var accG = 0f
                var accB = 0f
                for (k in 0 until count) {
                    val px = src.pixels[srcRowBase + x0 + k]
                    val w = xKernel.weights[wBase + k]
                    accR += ((px ushr 16) and 0xFF) * w
                    accG += ((px ushr 8) and 0xFF) * w
                    accB += (px and 0xFF) * w
                }
                val dstIdx = dstRowBase + ox
                rTmp[dstIdx] = accR
                gTmp[dstIdx] = accG
                bTmp[dstIdx] = accB
            }
        }

        // Vertical pass: [srcH, outW] -> packed ARGB [outH, outW]
        val outPixels = IntArray(outW * outH)
        for (oy in 0 until outH) {
            val y0 = yKernel.starts[oy]
            val count = yKernel.counts[oy]
            val wBase = yKernel.offsets[oy]
            val outRowBase = oy * outW
            for (ox in 0 until outW) {
                var accR = 0f
                var accG = 0f
                var accB = 0f
                for (k in 0 until count) {
                    val srcIdx = (y0 + k) * outW + ox
                    val w = yKernel.weights[wBase + k]
                    accR += rTmp[srcIdx] * w
                    accG += gTmp[srcIdx] * w
                    accB += bTmp[srcIdx] * w
                }
                val r = accR.roundToInt().coerceIn(0, 255)
                val g = accG.roundToInt().coerceIn(0, 255)
                val b = accB.roundToInt().coerceIn(0, 255)
                outPixels[outRowBase + ox] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }

        return ArgbImage(outW, outH, outPixels)
    }

    private fun buildTentKernel1D(inLen: Int, outLen: Int): Resample1DKernel {
        val scale = inLen.toDouble() / outLen.toDouble()
        val filterScale = max(scale, 1.0)
        val support = filterScale
        val starts = IntArray(outLen)
        val counts = IntArray(outLen)
        val offsets = IntArray(outLen)

        var totalTaps = 0
        for (i in 0 until outLen) {
            val center = (i + 0.5) * scale
            val i0 = max(0, floor(center - support + 0.5).toInt())
            val i1 = minOf(inLen, ceil(center + support + 0.5).toInt())
            val count = max(1, i1 - i0)
            starts[i] = i0.coerceIn(0, inLen - 1)
            counts[i] = count
            offsets[i] = totalTaps
            totalTaps += count
        }

        val weights = FloatArray(totalTaps)
        for (i in 0 until outLen) {
            val center = (i + 0.5) * scale
            val i0 = starts[i]
            val count = counts[i]
            val base = offsets[i]
            var wSum = 0.0
            for (k in 0 until count) {
                val d = abs(((i0 + k) + 0.5 - center) / filterScale)
                val w = max(0.0, 1.0 - d)
                weights[base + k] = w.toFloat()
                wSum += w
            }
            if (wSum > 1e-12) {
                val inv = (1.0 / wSum).toFloat()
                for (k in 0 until count) {
                    weights[base + k] *= inv
                }
            } else {
                weights[base] = 1.0f
            }
        }

        return Resample1DKernel(starts, counts, offsets, weights)
    }

    fun crop(src: ArgbImage, left: Int, top: Int, cropW: Int, cropH: Int): ArgbImage {
        val clampedW = cropW.coerceIn(1, src.width)
        val clampedH = cropH.coerceIn(1, src.height)
        val safeLeft = left.coerceIn(0, src.width - clampedW)
        val safeTop = top.coerceIn(0, src.height - clampedH)
        if (safeLeft == 0 && safeTop == 0 && clampedW == src.width && clampedH == src.height) {
            return ArgbImage(clampedW, clampedH, src.pixels.copyOf(clampedW * clampedH))
        }
        val out = IntArray(clampedW * clampedH)
        for (y in 0 until clampedH) {
            val srcOffset = (safeTop + y) * src.width + safeLeft
            val dstOffset = y * clampedW
            System.arraycopy(src.pixels, srcOffset, out, dstOffset, clampedW)
        }
        return ArgbImage(clampedW, clampedH, out)
    }

    fun resizeShortestAndCenterCrop(src: ArgbImage, size: Int = 256): ArgbImage {
        if (src.width == size && src.height == size) {
            return ArgbImage(size, size, src.pixels.copyOf(size * size))
        }
        val newW: Int
        val newH: Int
        if (src.width < src.height) {
            newW = size
            newH = max(size, (src.height.toDouble() * size / src.width).roundToInt())
        } else {
            newH = size
            newW = max(size, (src.width.toDouble() * size / src.height).roundToInt())
        }
        val resized = resampleBilinearAntiAliased(src, newW, newH)
        val left = (newW - size) / 2
        val top = (newH - size) / 2
        return crop(resized, left, top, size, size)
    }

    /**
     * Scales longest side to [size] with aspect ratio preserved, then pads onto a
     * [size]x[size] square canvas using either [padValue] (gray) or the mean RGB
     * color of the resized image when [padValue] is null (matching Python export).
     */
    fun letterboxSquare(src: ArgbImage, size: Int = 256, padValue: Int? = null): ArgbImage {
        val scale = size.toDouble() / max(src.width, src.height).toDouble()
        val newW = max(1, (src.width * scale).roundToInt()).coerceAtMost(size)
        val newH = max(1, (src.height * scale).roundToInt()).coerceAtMost(size)
        val resized = resampleBilinearAntiAliased(src, newW, newH)

        val padArgb = if (padValue != null) {
            val v = padValue.coerceIn(0, 255)
            (0xFF shl 24) or (v shl 16) or (v shl 8) or v
        } else {
            var sumR = 0L
            var sumG = 0L
            var sumB = 0L
            val count = newW * newH
            for (i in 0 until count) {
                val px = resized.pixels[i]
                sumR += (px ushr 16) and 0xFF
                sumG += (px ushr 8) and 0xFF
                sumB += px and 0xFF
            }
            val mr = (sumR.toDouble() / count).roundToInt().coerceIn(0, 255)
            val mg = (sumG.toDouble() / count).roundToInt().coerceIn(0, 255)
            val mb = (sumB.toDouble() / count).roundToInt().coerceIn(0, 255)
            (0xFF shl 24) or (mr shl 16) or (mg shl 8) or mb
        }

        val canvas = IntArray(size * size) { padArgb }
        val left = (size - newW) / 2
        val top = (size - newH) / 2
        for (y in 0 until newH) {
            System.arraycopy(resized.pixels, y * newW, canvas, (top + y) * size + left, newW)
        }
        return ArgbImage(size, size, canvas)
    }

    fun squashResize(src: ArgbImage, targetW: Int = 256, targetH: Int = 256): ArgbImage =
        resampleBilinearAntiAliased(src, targetW, targetH)

    fun centerZoomCrop(src: ArgbImage, frac: Double = 0.75, size: Int = 256): ArgbImage {
        val cw = max(1, (src.width * frac).roundToInt()).coerceAtMost(src.width)
        val ch = max(1, (src.height * frac).roundToInt()).coerceAtMost(src.height)
        val left = (src.width - cw) / 2
        val top = (src.height - ch) / 2
        val zoomed = crop(src, left, top, cw, ch)
        return resizeShortestAndCenterCrop(zoomed, size)
    }

    fun buildViewsForFraming(src: ArgbImage, config: MobileClipConfig): List<ArgbImage> {
        val size = config.preprocessing.targetSize.coerceAtLeast(1)
        val pad = config.preprocessing.padValue
        return when (config.preprocessing.resizeMode) {
            MobileClipResizeMode.TTA_3CROP_LB_CENTER_ZOOM -> listOf(
                letterboxSquare(src, size, pad),
                resizeShortestAndCenterCrop(src, size),
                centerZoomCrop(src, 0.75, size)
            )
            MobileClipResizeMode.TTA_2CROP_LB_CENTER -> listOf(
                letterboxSquare(src, size, pad),
                resizeShortestAndCenterCrop(src, size)
            )
            MobileClipResizeMode.CENTER_CROP -> listOf(
                resizeShortestAndCenterCrop(src, size)
            )
            MobileClipResizeMode.LETTERBOX -> listOf(
                letterboxSquare(src, size, pad)
            )
            MobileClipResizeMode.STRETCH -> listOf(
                squashResize(src, config.modelInfo.inputWidth, config.modelInfo.inputHeight)
            )
        }
    }
}
