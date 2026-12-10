package com.infdesk.hanziwriting.ui

import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Color as AndroidColor
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Path as AndroidPath
import android.graphics.PathMeasure as AndroidPathMeasure
import android.graphics.RectF
import android.os.SystemClock
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.graphics.PathParser
import com.infdesk.hanziwriting.utils.DebugLog
import com.infdesk.hanziwriting.utils.Diagnostics
import com.infdesk.hanziwriting.utils.HanziTransform
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

private class PreparedStroke(
    val svg: AndroidPath?,
    val median: AndroidPath,
    val measure: AndroidPathMeasure,
    val length: Float,
    val maskWidth: Float,
    val penWidth: Float,
    val durationMs: Int,
    val pauseMs: Int,
    val isDot: Boolean,
    val paceProfile: StrokePaceProfile,
    val startX: Float,
    val startY: Float
)

private fun dist(dx: Float, dy: Float): Float = sqrt(dx * dx + dy * dy)

private fun easeInOutCubic(x: Float): Float =
    if (x < 0.5f) 4f * x * x * x else 1f - (-2f * x + 2f).let { it * it * it } / 2f

/**
 * Converts elapsed animation time into distance travelled along a stroke.
 *
 * The profile allocates more time to portions where the median path changes
 * direction sharply. A lookup table keeps this work out of the frame loop and
 * makes the speed change gradual rather than stopping abruptly at a vertex.
 */
private class StrokePaceProfile private constructor(
    private val cumulativeTime: FloatArray
) {
    fun distanceFractionAt(timeFraction: Float): Float {
        if (cumulativeTime.size < 2) return timeFraction.coerceIn(0f, 1f)
        val time = timeFraction.coerceIn(0f, 1f)
        var low = 0
        var high = cumulativeTime.lastIndex
        while (low + 1 < high) {
            val middle = (low + high) ushr 1
            if (cumulativeTime[middle] < time) low = middle else high = middle
        }
        val timeStart = cumulativeTime[low]
        val timeEnd = cumulativeTime[high]
        val segmentFraction = ((time - timeStart) / (timeEnd - timeStart).coerceAtLeast(0.000001f))
            .coerceIn(0f, 1f)
        // Samples are evenly spaced by distance, so the interpolated sample
        // index is also the normalized distance travelled along the path.
        return ((low.toFloat() + segmentFraction) / cumulativeTime.lastIndex)
            .coerceIn(0f, 1f)
    }

    companion object {
        fun create(measure: AndroidPathMeasure, length: Float): StrokePaceProfile {
            if (length <= 0.5f) return StrokePaceProfile(floatArrayOf(0f, 1f))
            // About one sample every 2.5 px, with limits to bound preparation
            // cost for unusually long or very short source paths.
            val sampleCount = ceil(length / 2.5f).toInt().coerceIn(48, 192)
            val samplePosition = FloatArray(2)
            val beforeTangent = FloatArray(2)
            val afterTangent = FloatArray(2)
            val weights = FloatArray(sampleCount)
            val cumulative = FloatArray(sampleCount)
            val tangentWindow = (length * 0.025f).coerceIn(2f, 5f)
            val halfRightAngle = (PI.toFloat() * 0.5f)
            for (index in 0 until sampleCount) {
                val distance = length * index.toFloat() / (sampleCount - 1).toFloat()
                val beforeDistance = (distance - tangentWindow).coerceAtLeast(0f)
                val afterDistance = (distance + tangentWindow).coerceAtMost(length)
                var turnWeight = 1f
                if (afterDistance - beforeDistance > 0.5f &&
                    measure.getPosTan(beforeDistance, samplePosition, beforeTangent) &&
                    measure.getPosTan(afterDistance, samplePosition, afterTangent)
                ) {
                    val cross = beforeTangent[0] * afterTangent[1] -
                        beforeTangent[1] * afterTangent[0]
                    val dot = beforeTangent[0] * afterTangent[0] +
                        beforeTangent[1] * afterTangent[1]
                    val angle = abs(atan2(cross, dot))
                    val turnStrength = (angle / halfRightAngle).coerceIn(0f, 1f)
                    // Square the turn signal so gentle curves stay fluid while
                    // sharper vertices receive a more noticeable slowdown.
                    turnWeight += 1.8f * turnStrength * turnStrength
                }
                weights[index] = turnWeight
            }
            // Integrate the local time-per-distance weights. Trapezoidal
            // integration keeps the profile continuous across sample points.
            var total = 0f
            for (index in 1 until sampleCount) {
                total += (weights[index - 1] + weights[index]) * 0.5f
                cumulative[index] = total
            }
            if (total <= 0f) return StrokePaceProfile(floatArrayOf(0f, 1f))
            for (index in cumulative.indices) {
                cumulative[index] /= total
            }
            cumulative[0] = 0f
            cumulative[cumulative.lastIndex] = 1f
            return StrokePaceProfile(cumulative)
        }
    }
}

private fun buildSmoothAndroidPath(points: List<Offset>): AndroidPath {
    val path = AndroidPath()
    if (points.isEmpty()) return path
    path.moveTo(points[0].x, points[0].y)
    if (points.size == 1) return path
    if (points.size == 2) {
        path.lineTo(points[1].x, points[1].y)
        return path
    }
    for (i in 1 until points.size - 1) {
        val current = points[i]
        val next = points[i + 1]
        path.quadTo(
            current.x,
            current.y,
            (current.x + next.x) / 2f,
            (current.y + next.y) / 2f
        )
    }
    path.lineTo(points.last().x, points.last().y)
    return path
}

private fun turnAmount(points: List<Offset>): Float {
    if (points.size < 3) return 0f
    var total = 0f
    for (i in 0 until points.size - 2) {
        val dx1 = points[i + 1].x - points[i].x
        val dy1 = points[i + 1].y - points[i].y
        val dx2 = points[i + 2].x - points[i + 1].x
        val dy2 = points[i + 2].y - points[i + 1].y
        val length1 = dist(dx1, dy1)
        val length2 = dist(dx2, dy2)
        if (length1 > 0.5f && length2 > 0.5f) {
            total += abs(atan2(dx1 * dy2 - dy1 * dx2, dx1 * dx2 + dy1 * dy2))
        }
    }
    return (total / PI.toFloat()).coerceIn(0f, 2f)
}

private fun setBoundsFromPoints(points: List<Offset>, out: RectF) {
    if (points.isEmpty()) {
        out.set(0f, 0f, 0f, 0f)
        return
    }
    var minX = Float.MAX_VALUE
    var minY = Float.MAX_VALUE
    var maxX = -Float.MAX_VALUE
    var maxY = -Float.MAX_VALUE
    for (point in points) {
        minX = min(minX, point.x)
        minY = min(minY, point.y)
        maxX = max(maxX, point.x)
        maxY = max(maxY, point.y)
    }
    out.set(minX, minY, maxX, maxY)
}

private fun estimateMaskWidth(bounds: RectF, canvasSizePx: Float): Float {
    val width = bounds.width()
    val height = bounds.height()
    if (width <= 0f || height <= 0f) return canvasSizePx * 0.11f
    val maxDimension = max(width, height)
    val minDimension = min(width, height)
    val suggested = if (maxDimension < canvasSizePx * 0.20f) {
        maxDimension * 1.45f + canvasSizePx * 0.025f
    } else {
        canvasSizePx * 0.11f + minDimension * 0.12f
    }
    return suggested.coerceIn(canvasSizePx * 0.08f, canvasSizePx * 0.17f)
}

/**
 * Renders a Hanzi stroke animation using the display's frame clock.
 *
 * Completed strokes are drawn from the prepared vector paths on every Canvas
 * draw. This is intentional: mutating an Android Bitmap from the animation
 * coroutine can leave the Canvas showing a stale frame during the inter-stroke
 * pause, especially on devices with slower GPU/compositor paths.
 */
@Composable
fun AnimationCanvas(
    medians: List<List<List<Double>>>,
    strokes: List<String> = emptyList(),
    modifier: Modifier = Modifier,
    autoPlay: Boolean = true,
    loop: Boolean = false,
    showGuide: Boolean = true,
    useSvgFill: Boolean = true,
    frameDelayMs: Int = 16,
    // The glyph is drawn into a bitmap of this size, so it must match the
    // size given in [modifier].
    canvasSize: Dp = 100.dp,
    onComplete: () -> Unit = {}
) {
    val density = LocalDensity.current
    // Live-work probe: counts how many animation canvases are composed right now.
    // If this stays above zero on a screen with no visible animation, a loop is
    // leaking across navigation.
    DisposableEffect(Unit) {
        Diagnostics.anim.incrementAndGet()
        onDispose { Diagnostics.anim.decrementAndGet() }
    }
    val canvasSizePx = with(density) { canvasSize.toPx() }
    val bitmapSize = ceil(canvasSizePx).toInt().coerceAtLeast(1)
    val prepared = remember(medians, strokes, canvasSizePx) {
        // Preparation (SVG parsing + PathMeasure sampling) runs during
        // composition on the main thread; measure and log its cost.
        val prepT0 = SystemClock.uptimeMillis()
        val built = if (medians.isEmpty()) {
            emptyList()
        } else {
            val scale = canvasSizePx / HanziTransform.GRID_WIDTH
            val count = if (strokes.isEmpty()) medians.size else minOf(medians.size, strokes.size)
            val result = ArrayList<PreparedStroke>(count)
            for (i in 0 until count) {
                val points = medians[i].map { HanziTransform.toCanvas(it, scale) }
                if (points.isEmpty()) continue
                val svg = if (i < strokes.size) {
                    try {
                        PathParser.createPathFromPathData(strokes[i]).apply {
                            transform(HanziTransform.matrix(scale))
                        }
                    } catch (_: Exception) {
                        null
                    }
                } else {
                    null
                }
                val median = buildSmoothAndroidPath(points)
                val measure = AndroidPathMeasure().apply { setPath(median, false) }
                val length = measure.length
                val bounds = RectF()
                var hasBounds = false
                if (svg != null) {
                    try {
                        svg.computeBounds(bounds, true)
                        hasBounds = bounds.width() > 0.5f && bounds.height() > 0.5f
                    } catch (_: Exception) {
                        hasBounds = false
                    }
                }
                if (!hasBounds) setBoundsFromPoints(points, bounds)
                if (bounds.width() <= 0f || bounds.height() <= 0f) {
                    bounds.set(0f, 0f, canvasSizePx, canvasSizePx)
                }
                val maskWidth = max(estimateMaskWidth(bounds, canvasSizePx), canvasSizePx * 0.18f)
                val penWidth = if (svg != null) maskWidth * 0.92f else canvasSizePx * 0.075f
                val isDot = points.size <= 1 || length < canvasSizePx * 0.05f
                val turns = turnAmount(points)
                val durationMs = if (isDot) {
                    180
                } else {
                    (250f + (length / canvasSizePx) * 380f + turns * 110f)
                        .toInt()
                        .coerceIn(250, 820)
                }
                result.add(
                    PreparedStroke(
                        svg = svg,
                        median = median,
                        measure = measure,
                        length = length,
                        maskWidth = maskWidth,
                        penWidth = penWidth,
                        durationMs = durationMs,
                        pauseMs = if (isDot) 45 else 75,
                        isDot = isDot,
                        paceProfile = StrokePaceProfile.create(measure, length),
                        startX = points.first().x,
                        startY = points.first().y
                    )
                )
            }
            result
        }
        DebugLog.d(
            "AnimPrep",
            "strokes=${built.size} prepMs=${SystemClock.uptimeMillis() - prepT0} " +
                "thread=${Thread.currentThread().name}"
        )
        built
    }
    val guideColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.22f).toArgb()
    val gridColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.10f).toArgb()
    val inkColor = MaterialTheme.colorScheme.primary.toArgb()
    val surfaceColor = MaterialTheme.colorScheme.surfaceVariant
    val tileShape = RoundedCornerShape(18.dp)
    // Static grid + guide are rasterised once. Only animated ink is redrawn.
    val guideBitmap = remember(prepared, bitmapSize, guideColor, gridColor) {
        Bitmap.createBitmap(bitmapSize, bitmapSize, Bitmap.Config.ARGB_8888).also { bitmap ->
            val canvas = AndroidCanvas(bitmap)
            val gridPaint = Paint().apply {
                isAntiAlias = true
                style = Paint.Style.STROKE
                strokeWidth = (canvasSizePx / 300f).coerceAtLeast(1f)
                color = gridColor
            }
            val middle = canvasSizePx / 2f
            canvas.drawLine(middle, 0f, middle, canvasSizePx, gridPaint)
            canvas.drawLine(0f, middle, canvasSizePx, middle, gridPaint)
            canvas.drawLine(0f, 0f, canvasSizePx, canvasSizePx, gridPaint)
            canvas.drawLine(canvasSizePx, 0f, 0f, canvasSizePx, gridPaint)
            val fillPaint = Paint().apply {
                isAntiAlias = true
                style = Paint.Style.FILL
                color = guideColor
            }
            val strokePaint = Paint().apply {
                isAntiAlias = true
                style = Paint.Style.STROKE
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
                color = guideColor
            }
            for (stroke in prepared) {
                when {
                    stroke.svg != null -> canvas.drawPath(stroke.svg, fillPaint)
                    stroke.isDot -> canvas.drawCircle(
                        stroke.startX,
                        stroke.startY,
                        stroke.penWidth * 0.5f,
                        fillPaint
                    )
                    else -> {
                        strokePaint.strokeWidth = stroke.penWidth * 0.85f
                        canvas.drawPath(stroke.median, strokePaint)
                    }
                }
            }
        }
    }
    val inkFillPaint = remember(inkColor) {
        Paint().apply {
            isAntiAlias = true
            style = Paint.Style.FILL
            color = inkColor
        }
    }
    val inkStrokePaint = remember(inkColor) {
        Paint().apply {
            isAntiAlias = true
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            color = inkColor
        }
    }
    // A pair of tiny software bitmaps is used for the active stroke only.
    // This avoids Mali/GPU clipPath artefacts while keeping the full SVG shape.
    val activeBitmap = remember(bitmapSize) {
        Bitmap.createBitmap(bitmapSize, bitmapSize, Bitmap.Config.ARGB_8888)
    }
    val maskBitmap = remember(bitmapSize) {
        Bitmap.createBitmap(bitmapSize, bitmapSize, Bitmap.Config.ARGB_8888)
    }
    val activeBitmapCanvas = remember(activeBitmap) { AndroidCanvas(activeBitmap) }
    val maskBitmapCanvas = remember(maskBitmap) { AndroidCanvas(maskBitmap) }
    DisposableEffect(activeBitmap, maskBitmap) {
        onDispose {
            if (!activeBitmap.isRecycled) activeBitmap.recycle()
            if (!maskBitmap.isRecycled) maskBitmap.recycle()
        }
    }
    val maskStrokePaint = remember {
        Paint().apply {
            isAntiAlias = true
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            color = AndroidColor.WHITE
        }
    }
    val dstInPaint = remember {
        Paint().apply {
            isAntiAlias = false
            isFilterBitmap = false
            xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
        }
    }
    var currentStroke by remember(prepared) { mutableIntStateOf(0) }
    val progress = remember(prepared) { mutableStateOf(0f) }
    LaunchedEffect(prepared, autoPlay, loop) {
        if (!autoPlay || prepared.isEmpty()) {
            if (!autoPlay) onComplete()
            return@LaunchedEffect
        }
        do {
            // Reset to the guide-only state and let Compose render that state
            // before beginning the first stroke of this cycle.
            currentStroke = 0
            progress.value = 0f
            withFrameNanos { }
            for (index in prepared.indices) {
                val stroke = prepared[index]
                currentStroke = index
                progress.value = 0f
                val startNanos = withFrameNanos { it }
                val durationNanos = stroke.durationMs * 1_000_000L
                var fraction: Float
                do {
                    val frameNanos = withFrameNanos { it }
                    fraction = ((frameNanos - startNanos).toFloat() / durationNanos)
                        .coerceIn(0f, 1f)
                    // First ease the whole stroke at its start and finish,
                    // then allocate extra time to sharp direction changes.
                    val easedTime = easeInOutCubic(fraction)
                    progress.value = stroke.paceProfile.distanceFractionAt(easedTime)
                    val extraDelay = (frameDelayMs.coerceAtLeast(16) - 16).toLong()
                    if (extraDelay > 0L) delay(extraDelay)
                } while (fraction < 1f)
                // Promote the just-finished stroke to the completed range and
                // reset progress in the SAME frame-state handoff. Otherwise,
                // the next stroke briefly inherits progress == 1f and flashes
                // fully drawn before its own animation resets to zero.
                currentStroke = index + 1
                progress.value = 0f
                withFrameNanos { }
                // Completed strokes remain visible for the whole pause above
                // and throughout the next stroke's animation.
                delay(stroke.pauseMs.toLong())
            }
            if (!loop) {
                onComplete()
                break
            }
            delay(500L)
        } while (true)
    }
    val workPath = remember(prepared) { AndroidPath() }
    Canvas(
        modifier = modifier
            .clip(tileShape)
            .background(surfaceColor, tileShape)
    ) {
        val canvas = drawContext.canvas.nativeCanvas
        if (showGuide) canvas.drawBitmap(guideBitmap, 0f, 0f, null)
        // Finished strokes are always rendered as their complete source SVGs.
        // This guarantees that tapered ends remain visible throughout the pause.
        val completedCount = currentStroke.coerceIn(0, prepared.size)
        for (index in 0 until completedCount) {
            val stroke = prepared[index]
            when {
                stroke.svg != null -> canvas.drawPath(stroke.svg, inkFillPaint)
                stroke.isDot -> canvas.drawCircle(
                    stroke.startX,
                    stroke.startY,
                    stroke.penWidth * 0.5f,
                    inkFillPaint
                )
                else -> {
                    inkStrokePaint.strokeWidth = stroke.penWidth
                    canvas.drawPath(stroke.median, inkStrokePaint)
                }
            }
        }
        if (autoPlay && currentStroke < prepared.size) {
            val stroke = prepared[currentStroke]
            val t = progress.value.coerceIn(0f, 1f)
            val svg = stroke.svg
            if (svg != null && useSvgFill) {
                when {
                    stroke.isDot -> {
                        val oldAlpha = inkFillPaint.alpha
                        inkFillPaint.alpha = (255f * t).toInt().coerceIn(0, 255)
                        canvas.drawPath(svg, inkFillPaint)
                        inkFillPaint.alpha = oldAlpha
                    }
                    // Do not leave the tip dependent on how closely the median
                    // matches the SVG outline. Reveal the exact shape at the end.
                    t >= 0.975f -> canvas.drawPath(svg, inkFillPaint)
                    t > 0.005f -> {
                        workPath.reset()
                        if (stroke.measure.getSegment(0f, stroke.length * t, workPath, true)) {
                            // Render the SVG and its moving alpha mask into a small
                            // software bitmap. DST_IN is applied with a full-size
                            // mask bitmap, so transparent pixels outside the brush
                            // path correctly clear the SVG as well.
                            activeBitmap.eraseColor(AndroidColor.TRANSPARENT)
                            maskBitmap.eraseColor(AndroidColor.TRANSPARENT)
                            activeBitmapCanvas.drawPath(svg, inkFillPaint)
                            maskStrokePaint.strokeWidth = stroke.maskWidth
                            maskBitmapCanvas.drawPath(workPath, maskStrokePaint)
                            activeBitmapCanvas.drawBitmap(maskBitmap, 0f, 0f, dstInPaint)
                            canvas.drawBitmap(activeBitmap, 0f, 0f, null)
                        }
                    }
                }
            } else {
                when {
                    stroke.isDot -> {
                        val oldAlpha = inkFillPaint.alpha
                        inkFillPaint.alpha = (255f * t).toInt().coerceIn(0, 255)
                        canvas.drawCircle(
                            stroke.startX,
                            stroke.startY,
                            stroke.penWidth * 0.5f * (0.35f + 0.65f * t),
                            inkFillPaint
                        )
                        inkFillPaint.alpha = oldAlpha
                    }
                    t >= 0.99f -> {
                        if (svg != null) {
                            canvas.drawPath(svg, inkFillPaint)
                        } else {
                            inkStrokePaint.strokeWidth = stroke.penWidth
                            canvas.drawPath(stroke.median, inkStrokePaint)
                        }
                    }
                    t > 0.005f -> {
                        workPath.reset()
                        if (stroke.measure.getSegment(0f, stroke.length * t, workPath, true)) {
                            inkStrokePaint.strokeWidth = stroke.penWidth
                            canvas.drawPath(workPath, inkStrokePaint)
                        }
                    }
                }
            }
        }
    }
}
