package io.github.darrenfishell.lametro.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.thelightphone.sdk.ui.LightIcon
import com.thelightphone.sdk.ui.LightIcons
import com.thelightphone.sdk.ui.LightText
import com.thelightphone.sdk.ui.LightTextVariant
import io.github.darrenfishell.lametro.data.Compass

/** "▲ EAST · Pomona North": marks which way the top (or bottom) of a line's list points. */
@Composable
fun CompassCaption(compass: Compass, towardTop: Boolean, place: String, modifier: Modifier = Modifier) {
    Row(
        modifier.fillMaxWidth().padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        LightIcon(
            icon = if (towardTop) LightIcons.UP else LightIcons.DOWN,
            size = 1.2f,
            contentDescription = "${compass.label} toward $place",
        )
        LightText("${compass.label} · $place", LightTextVariant.Superfine, lighten = true, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
