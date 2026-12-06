package com.infdesk.hanziwriting.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asComposePath
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.core.graphics.PathParser
import com.infdesk.hanziwriting.utils.HanziTransform

@Composable
fun HanziCanvas(
    viewModel: PracticeViewModel,
    /** Opacity of the full character outline; 0 hides it. */
    templateAlpha: Float,
    /** Draw the next expected stroke and a dot where it starts. */
    highlightNextStroke: Boolean,
    useOriginalStrokes: Boolean = true,
    modifier: Modifier = Modifier
) {
    val currentChar = viewModel.currentChar

    if (currentChar != null && currentChar.medians.isNotEmpty()) {
        val density = LocalDensity.current
        val canvasSizePx = with(density) { 300.dp.toPx() }
        val scale = canvasSizePx / HanziTransform.GRID_WIDTH

        val surfaceVariantColor = MaterialTheme.colorScheme.surfaceVariant
        val gridColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.08f)
        val userColor = MaterialTheme.colorScheme.primary
        val guideColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = templateAlpha)
        val hintColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.38f)
        val hintDotColor = MaterialTheme.colorScheme.primary

        // Keep null entries so SVG path indices continue to match stroke indices.
        val svgPaths: List<Path?> = remember(currentChar.strokes, canvasSizePx) {
            currentChar.strokes.map { svg ->
                runCatching {
                    val androidPath = PathParser.createPathFromPathData(svg)
                    androidPath.transform(HanziTransform.matrix(scale))
                    androidPath.asComposePath()
                }.getOrNull()
            }
        }

        Canvas(
            modifier = modifier
                .size(300.dp)
                .background(surfaceVariantColor)
                .pointerInput(Unit) {
                    detectDragGestures(
                        onDragStart = { offset ->
                            viewModel.currentStrokePoints.clear()
                            viewModel.addPointToCurrentStroke(offset)
                        },
                        onDrag = { change, dragAmount ->
                            change.consume()
                            if (viewModel.currentStrokePoints.isNotEmpty()) {
                                val last = viewModel.currentStrokePoints.last()
                                viewModel.addPointToCurrentStroke(Offset(last.x + dragAmount.x, last.y + dragAmount.y))
                            }
                        },
                        onDragEnd = { viewModel.finishStroke(canvasSizePx) },
                        onDragCancel = { viewModel.currentStrokePoints.clear() }
                    )
                }
        ) {
            drawLine(gridColor, Offset(size.width / 2, 0f), Offset(size.width / 2, size.height), strokeWidth = 2f)
            drawLine(gridColor, Offset(0f, size.height / 2), Offset(size.width, size.height / 2), strokeWidth = 2f)
            drawLine(gridColor, Offset(0f, 0f), Offset(size.width, size.height), strokeWidth = 1.5f)
            drawLine(gridColor, Offset(size.width, 0f), Offset(0f, size.height), strokeWidth = 1.5f)

            if (templateAlpha > 0f && svgPaths.size == currentChar.strokes.size) {
                svgPaths.forEach { path ->
                    if (path != null) drawPath(path, guideColor, style = Fill)
                }
            }

            val nextIndex = viewModel.currentStrokeIndex
            if (highlightNextStroke && nextIndex < currentChar.medians.size) {
                svgPaths.getOrNull(nextIndex)?.let { drawPath(it, hintColor, style = Fill) }
                // Start dot: where the stroke begins, which also shows its direction.
                currentChar.medians[nextIndex].firstOrNull()?.let { start ->
                    drawCircle(
                        color = hintDotColor,
                        radius = size.width * 0.022f,
                        center = HanziTransform.toCanvas(start, scale)
                    )
                }
            }

            val userStrokeWidth = size.width * 0.055f
            viewModel.completedStrokes.forEachIndexed { strokeIndex, points ->
                val originalPath = svgPaths.getOrNull(strokeIndex)
                if (useOriginalStrokes && originalPath != null) {
                    // On a successful stroke, replace the user's rounded gesture line
                    // with the dataset's exact filled SVG outline.
                    drawPath(originalPath, userColor.copy(alpha = 0.96f), style = Fill)
                } else {
                    val path = Path()
                    points.forEachIndexed { i, off ->
                        if (i == 0) path.moveTo(off.x, off.y) else path.lineTo(off.x, off.y)
                    }
                    drawPath(
                        path,
                        userColor.copy(alpha = 0.75f),
                        style = Stroke(
                            width = userStrokeWidth,
                            cap = StrokeCap.Round,
                            join = StrokeJoin.Round
                        )
                    )
                }
            }

            if (viewModel.currentStrokePoints.isNotEmpty()) {
                val path = Path()
                viewModel.currentStrokePoints.forEachIndexed { i, off ->
                    if (i == 0) path.moveTo(off.x, off.y) else path.lineTo(off.x, off.y)
                }
                drawPath(path, userColor, style = Stroke(width = userStrokeWidth, cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
        }
    }
}
