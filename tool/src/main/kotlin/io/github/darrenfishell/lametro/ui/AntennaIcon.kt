package io.github.darrenfishell.lametro.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.unit.dp
import com.thelightphone.sdk.ui.LightThemeTokens

/**
 * A small broadcast antenna for the location toggle. When [on] it radiates a signal either side of the
 * mast; when off the waves are replaced by a slash.
 */
@Composable
fun rememberAntennaPainter(on: Boolean): Painter {
    val color = LightThemeTokens.colors.content
    val image = remember(on, color) {
        val ink = SolidColor(color)
        ImageVector.Builder(
            name = if (on) "antenna_on" else "antenna_off",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            // Mast and base.
            path(stroke = ink, strokeLineWidth = 1.6f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(12f, 10f); lineTo(12f, 21f)
                moveTo(8f, 21f); lineTo(16f, 21f)
            }
            // Emitter.
            path(fill = ink) {
                moveTo(10.2f, 8f)
                arcTo(1.8f, 1.8f, 0f, true, true, 13.8f, 8f)
                arcTo(1.8f, 1.8f, 0f, true, true, 10.2f, 8f)
                close()
            }
            if (on) {
                path(stroke = ink, strokeLineWidth = 1.6f, strokeLineCap = StrokeCap.Round) {
                    // Inner waves.
                    moveTo(15.45f, 5.1f); arcTo(4.5f, 4.5f, 0f, false, true, 15.45f, 10.9f)
                    moveTo(8.55f, 5.1f); arcTo(4.5f, 4.5f, 0f, false, false, 8.55f, 10.9f)
                    // Outer waves.
                    moveTo(18.1f, 2.9f); arcTo(8f, 8f, 0f, false, true, 18.1f, 13.1f)
                    moveTo(5.9f, 2.9f); arcTo(8f, 8f, 0f, false, false, 5.9f, 13.1f)
                }
            } else {
                path(stroke = ink, strokeLineWidth = 1.6f, strokeLineCap = StrokeCap.Round) {
                    moveTo(4f, 3f); lineTo(20f, 19f)
                }
            }
        }.build()
    }
    return rememberVectorPainter(image)
}
