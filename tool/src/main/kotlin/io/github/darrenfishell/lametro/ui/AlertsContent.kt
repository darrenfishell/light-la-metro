package io.github.darrenfishell.lametro.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.thelightphone.sdk.ui.LightIcon
import com.thelightphone.sdk.ui.LightIcons
import com.thelightphone.sdk.ui.LightScrollView
import com.thelightphone.sdk.ui.LightText
import com.thelightphone.sdk.ui.LightTextVariant
import com.thelightphone.sdk.ui.LightThemeTokens
import com.thelightphone.sdk.ui.gridUnitsAsDp
import com.thelightphone.sdk.ui.lightClickable
import io.github.darrenfishell.lametro.data.METRO_ZONE
import io.github.darrenfishell.lametro.data.MetroIndex
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter

private val DATE = DateTimeFormatter.ofPattern("MMM d, yyyy")

@Composable
fun AlertsContent(
    index: MetroIndex,
    now: Instant,
    onAbout: () -> Unit,
) {
    LightScrollView(Modifier.fillMaxSize().padding(horizontal = 1f.gridUnitsAsDp())) {
        SectionHeader("Schedule data")
        val today = now.atZone(METRO_ZONE).toLocalDate()
        LightText(
            "Built ${index.data.generatedAt.take(10)} from Metro GTFS",
            LightTextVariant.Superfine,
            lighten = true,
        )
        index.data.feeds["busway"]?.end?.takeIf { it.length == 8 }?.let { raw ->
            val end = LocalDate.parse(raw, DateTimeFormatter.BASIC_ISO_DATE)
            val text = if (end.isBefore(today)) {
                "Busway schedule expired ${end.format(DATE)} · update the tool"
            } else {
                "Busway schedule valid through ${end.format(DATE)}"
            }
            LightText(text, LightTextVariant.Superfine, lighten = !end.isBefore(today))
        }
        LightText(
            "Arrivals use the bundled schedule. Live predictions are not included in this release.",
            LightTextVariant.Superfine,
            lighten = true,
        )

        Spacer(Modifier.height(1f.gridUnitsAsDp()))
        Row(
            Modifier.fillMaxWidth().lightClickable(onClickLabel = "About, data and privacy", onClick = onAbout).padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LightText("About, data & privacy", LightTextVariant.Detail, modifier = Modifier.weight(1f))
            LightIcon(LightIcons.ARROW_RIGHT, size = 1.4f, contentDescription = null)
        }
        Spacer(Modifier.height(1f.gridUnitsAsDp()))
    }
}

@Composable
internal fun SectionHeader(text: String) {
    LightText(text, LightTextVariant.Detail, modifier = Modifier.padding(top = 4.dp, bottom = 4.dp))
    Box(Modifier.fillMaxWidth().height(1.dp).background(LightThemeTokens.colors.content))
    Spacer(Modifier.height(6.dp))
}
