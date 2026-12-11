package io.github.darrenfishell.lametro.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.material3.Text
import com.thelightphone.sdk.ui.LightThemeTokens

val BUSWAY_LINES = setOf("G", "J")

/** Metro's letter bullet, filled for rail and outlined for busways. */
@Composable
fun LineBullet(line: String, size: Dp = 22.dp, modifier: Modifier = Modifier) {
    val colors = LightThemeTokens.colors
    val busway = line in BUSWAY_LINES
    val shape = if (busway) {
        Modifier.border(1.5.dp, colors.content, CircleShape)
    } else {
        Modifier.background(colors.content, CircleShape)
    }
    Box(
        modifier
            .size(size)
            .then(shape)
            .semantics { contentDescription = "$line Line" },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = line,
            color = if (busway) colors.content else colors.background,
            fontSize = (size.value * 0.55f).sp,
            fontWeight = FontWeight.Bold,
            style = LightThemeTokens.typography.fine,
        )
    }
}

@Composable
fun LineBullets(lines: List<String>, size: Dp = 22.dp, modifier: Modifier = Modifier) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        lines.forEach { LineBullet(it, size) }
    }
}
