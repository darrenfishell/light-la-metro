package io.github.darrenfishell.lametro

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.thelightphone.sdk.SealedLightActivity
import com.thelightphone.sdk.SimpleLightScreen
import com.thelightphone.sdk.ui.LightBarButton
import com.thelightphone.sdk.ui.LightIcons
import com.thelightphone.sdk.ui.LightScrollView
import com.thelightphone.sdk.ui.LightText
import com.thelightphone.sdk.ui.LightTextVariant
import com.thelightphone.sdk.ui.LightTheme
import com.thelightphone.sdk.ui.LightThemeController
import com.thelightphone.sdk.ui.LightThemeTokens
import com.thelightphone.sdk.ui.LightTopBar
import com.thelightphone.sdk.ui.LightTopBarCenter
import com.thelightphone.sdk.ui.gridUnitsAsDp
import io.github.darrenfishell.lametro.ui.SectionHeader

private val SECTIONS = listOf(
    "Privacy" to listOf(
        "Your location is used on this phone to find the nearest station. It is never sent anywhere.",
        "Live arrivals are fetched on demand through the LA Metro proxy using an anonymous per-install token. Only the station you open is requested.",
        "Saved stations stay on this phone.",
    ),
    "Data" to listOf(
        "Stations, lines and schedules: LA Metro GTFS (gitlab.com/LACMTA), bundled with the tool.",
        "Coastline and freeways: Natural Earth, public domain.",
        "Live arrivals: LA Metro proxy (Swiftly GTFS-RT), falling back to the bundled schedule when offline or unavailable.",
        "Transfer up/down hints come from a hand-made table and may be wrong at some stations. Follow station signs.",
    ),
    "About" to listOf(
        "LA Metro for the Light Phone III is an independent, open-source tool. It is not made or endorsed by LA Metro.",
    ),
)

class AboutScreen(sealedActivity: SealedLightActivity) : SimpleLightScreen<Unit>(sealedActivity) {
    @Composable
    override fun Content() {
        val themeColors by LightThemeController.colors.collectAsState()
        LightTheme(colors = themeColors) {
            Column(Modifier.fillMaxSize().background(LightThemeTokens.colors.background)) {
                LightTopBar(
                    leftButton = LightBarButton.LightIcon(LightIcons.BACK, onClick = { goBack() }),
                    center = LightTopBarCenter.Text("About"),
                )
                LightScrollView(Modifier.weight(1f).padding(horizontal = 1f.gridUnitsAsDp())) {
                    SECTIONS.forEach { (title, paragraphs) ->
                        SectionHeader(title)
                        paragraphs.forEach {
                            LightText(it, LightTextVariant.Detail, modifier = Modifier.padding(bottom = 8.dp))
                        }
                        Spacer(Modifier.height(8.dp))
                    }
                    Spacer(Modifier.height(1f.gridUnitsAsDp()))
                }
            }
        }
    }
}
