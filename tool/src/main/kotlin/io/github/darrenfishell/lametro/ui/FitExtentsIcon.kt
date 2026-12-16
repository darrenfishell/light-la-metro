package io.github.darrenfishell.lametro.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.unit.dp

/**
 * Corner-bracket “fit extents” mark — show the whole visible network in the viewport.
 * Drawn in white so [androidx.compose.material3.Icon] can tint it like [com.thelightphone.sdk.ui.LightIcon].
 */
@Composable
fun rememberFitExtentsPainter(): Painter {
    val image = remember {
        val ink = SolidColor(Color.White)
        ImageVector.Builder(
            name = "fit_extents",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            // Corner brackets fill the same optical box as other rail icons (edge-weighted).
            path(
                stroke = ink,
                strokeLineWidth = 1.7f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                // ⌜
                moveTo(2f, 8.5f); lineTo(2f, 2f); lineTo(8.5f, 2f)
                // ⌝
                moveTo(15.5f, 2f); lineTo(22f, 2f); lineTo(22f, 8.5f)
                // ⌟
                moveTo(22f, 15.5f); lineTo(22f, 22f); lineTo(15.5f, 22f)
                // ⌞
                moveTo(8.5f, 22f); lineTo(2f, 22f); lineTo(2f, 15.5f)
            }
        }.build()
    }
    return rememberVectorPainter(image)
}
