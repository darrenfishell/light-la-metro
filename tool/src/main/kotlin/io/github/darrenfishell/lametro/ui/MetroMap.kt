package io.github.darrenfishell.lametro.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.thelightphone.sdk.ui.LightThemeTokens
import io.github.darrenfishell.lametro.LatLon
import io.github.darrenfishell.lametro.MapStyle
import io.github.darrenfishell.lametro.data.Landmark
import io.github.darrenfishell.lametro.data.Line
import io.github.darrenfishell.lametro.data.MetroIndex
import io.github.darrenfishell.lametro.data.Station
import io.github.darrenfishell.lametro.data.distanceMeters
import kotlin.math.cos
import kotlin.math.min

private const val DIAGRAM_UNIT = 40f
private const val GEO_UNIT = 3000f
private const val REF_LAT = 34.05
private const val REF_LON = -118.25
private val COS_REF = cos(Math.toRadians(REF_LAT)).toFloat()

private fun geoWorld(lat: Double, lon: Double) =
    Offset(((lon - REF_LON) * COS_REF * GEO_UNIT).toFloat(), ((REF_LAT - lat) * GEO_UNIT).toFloat())

private class MapModel(
    index: MetroIndex,
    val style: MapStyle,
    /** When non-null, only these line ids (and stations they serve) are drawn. */
    val visibleLineIds: Set<String>? = null,
) {
    val lines: List<Line> = index.lines.filter { visibleLineIds == null || it.id in visibleLineIds }
    val stations: List<Station> = index.stations.filter { s ->
        val onVisibleLine = visibleLineIds == null || s.lines.any { it in visibleLineIds }
        onVisibleLine && if (style == MapStyle.Diagram) !s.minor && s.sx != null && s.sy != null else !s.minor
    }
    val world: Map<String, Offset> = stations.associate { s ->
        s.id to if (style == MapStyle.Diagram) {
            Offset(s.sx!!.toFloat() * DIAGRAM_UNIT, s.sy!!.toFloat() * DIAGRAM_UNIT)
        } else {
            geoWorld(s.lat, s.lon)
        }
    }

    /** Diagram segments keyed by the station pair, listing every line that runs along it. */
    val segments: Map<Pair<String, String>, List<Line>> = buildMap<Pair<String, String>, MutableList<Line>> {
        lines.forEach { line ->
            line.schematicStations.zipWithNext().forEach { (a, b) ->
                if (a in world && b in world && a != b) {
                    val key = if (a < b) a to b else b to a
                    val list = getOrPut(key) { mutableListOf() }
                    if (line !in list) list += line
                }
            }
        }
    }

    val geoLines: Map<String, List<Offset>> = lines.associate { line ->
        line.id to line.geo.map { geoWorld(it[0], it[1]) }
    }

    // Fit must cover station dots and geographic track (routes bow past the station hull).
    val bounds: Rect = run {
        val pts = buildList {
            addAll(world.values)
            if (style == MapStyle.Geographic) geoLines.values.forEach { addAll(it) }
        }
        if (pts.isEmpty()) Rect(0f, 0f, 1f, 1f)
        else Rect(pts.minOf { it.x }, pts.minOf { it.y }, pts.maxOf { it.x }, pts.maxOf { it.y })
    }
    val coast: List<List<Offset>> = index.data.basemap.coast.map { run -> run.map { geoWorld(it[0], it[1]) } }
    val roadsByKind: Map<String, List<List<Offset>>> = index.data.basemap.roads
        .groupBy { it.kind.ifEmpty { "freeway" } }
        .mapValues { (_, roads) -> roads.map { r -> r.points.map { geoWorld(it[0], it[1]) } } }

    private val lineStops: Map<String, Set<String>> = lines.associate { it.id to it.schematicStations.toSet() }
    private val lineEnds: Map<String, Set<String>> =
        lines.associate { it.id to setOfNotNull(it.schematicStations.firstOrNull(), it.schematicStations.lastOrNull()) }

    /** Lines that serve [stationId] without ending there. */
    fun throughLines(stationId: String): Int =
        lines.count { stationId in lineStops.getValue(it.id) && stationId !in lineEnds.getValue(it.id) }

    /** Busway-only stations are drawn smaller so the rail network reads first. */
    fun isMajor(s: Station) = s.lines.size > 1 || termini.contains(s.id)
    val termini: Set<String> = lines.flatMap { listOfNotNull(it.schematicStations.firstOrNull(), it.schematicStations.lastOrNull()) }.toSet()
}

private class Viewport(var scale: Float, var center: Offset)

@Composable
fun MetroMap(
    index: MetroIndex,
    style: MapStyle,
    selectedId: String?,
    myLocation: LatLon?,
    /** Bump to pan to [myLocation] without changing zoom. */
    centerOnMeSignal: Int = 0,
    /** Bump to zoom/pan so the visible network fits the canvas. */
    fitAllSignal: Int = 0,
    onStationTap: (String) -> Unit,
    modifier: Modifier = Modifier,
    /** null = every line; otherwise only these line ids. */
    visibleLineIds: Set<String>? = null,
) {
    // Draw this style only after the viewport for it is ready — avoids a zoom jump on toggle.
    var renderStyle by remember { mutableStateOf(style) }
    val model = remember(index, renderStyle, visibleLineIds) { MapModel(index, renderStyle, visibleLineIds) }
    val colors = LightThemeTokens.colors
    val labelStyle = LightThemeTokens.typography.superfine.let { it.copy(fontSize = 11.sp, lineHeight = 12.sp) }
    val measurer = rememberTextMeasurer()

    var canvasSize by remember { mutableStateOf(Size.Zero) }
    // Viewport survives diagram ↔ geographic so we can re-anchor on the tracked station.
    var scale by remember { mutableFloatStateOf(0f) }
    var center by remember { mutableStateOf(Offset.Zero) }
    // Fit scale for the content currently on screen; used to detect “fully zoomed out”
    // and to preserve relative zoom when style or visible lines change.
    var fitScale by remember { mutableFloatStateOf(0f) }
    var trackedModel by remember { mutableStateOf<MapModel?>(null) }
    // Station nearest the screen midpoint — highlighted, and pinned to its screen
    // pixel across diagram ↔ geographic (not snapped to mid-view on toggle).
    var centroidStationId by remember { mutableStateOf<String?>(null) }

    // Pan limits: network hull plus a little slack for terminus badges.
    val contentBounds = remember(model) {
        val b = model.bounds
        val pad = maxOf(b.width, b.height) * 0.08f
        Rect(b.left - pad, b.top - pad, b.right + pad, b.bottom + pad)
    }

    /**
     * Fit scale that keeps [bounds] inside the canvas with a screen-space margin.
     * Extra bottom inset clears the on-canvas legend so southern termini aren't covered.
     */
    fun fitScaleFor(size: Size, bounds: Rect = model.bounds): Float {
        val insetX = size.width * 0.1f
        val insetTop = size.height * 0.08f
        val insetBottom = size.height * 0.08f + size.height * 0.1f // legend + labels
        val availW = (size.width - 2f * insetX).coerceAtLeast(1f)
        val availH = (size.height - insetTop - insetBottom).coerceAtLeast(1f)
        val bw = bounds.width.coerceAtLeast(1f)
        val bh = bounds.height.coerceAtLeast(1f)
        return min(availW / bw, availH / bh)
    }

    fun fitInsets(size: Size): Pair<Float, Float> {
        val insetTop = size.height * 0.08f
        val insetBottom = size.height * 0.08f + size.height * 0.1f
        return insetTop to insetBottom
    }

    fun clampCenter(c: Offset, s: Float, size: Size, bounds: Rect = contentBounds): Offset {
        val halfW = size.width / (2f * s)
        val halfH = size.height / (2f * s)
        val x = if (bounds.width <= size.width / s) {
            bounds.center.x
        } else {
            c.x.coerceIn(bounds.left + halfW, bounds.right - halfW)
        }
        val y = if (bounds.height <= size.height / s) {
            bounds.center.y
        } else {
            c.y.coerceIn(bounds.top + halfH, bounds.bottom + halfH)
        }
        return Offset(x, y)
    }

    fun refreshCentroid(at: Offset = center, from: MapModel = model) {
        centroidStationId = from.stations.minByOrNull {
            (from.world.getValue(it.id) - at).getDistance()
        }?.id
    }

    fun fit(size: Size, from: MapModel = model) {
        if (size.width <= 0f) return
        val bounds = from.bounds
        val s = fitScaleFor(size, bounds)
        scale = s
        fitScale = s
        // Optical center sits in the available rect above the legend, not the raw canvas midpoint.
        val (insetTop, insetBottom) = fitInsets(size)
        val availCenterY = insetTop + (size.height - insetTop - insetBottom) / 2f
        val shiftY = (availCenterY - size.height / 2f) / s
        center = Offset(bounds.center.x, bounds.center.y - shiftY)
        refreshCentroid(from = from)
    }

    /** World [center] such that [world] draws at [screen] under [s]. */
    fun centerForWorldAtScreen(world: Offset, screen: Offset, s: Float, size: Size): Offset =
        Offset(
            world.x - (screen.x - size.width / 2f) / s,
            world.y - (screen.y - size.height / 2f) / s,
        )

    /**
     * Scale for [next] so nearby stations keep roughly the same on-screen spacing as in [prev].
     * Fit-relative zoom looks wrong across diagram ↔ geographic (different world metrics).
     */
    fun scalePreservingLocalSpan(
        prev: MapModel,
        next: MapModel,
        anchorId: String,
        currentScale: Float,
        newFit: Float,
    ): Float {
        val anchorPrev = prev.world.getValue(anchorId)
        val neighbors = prev.stations.asSequence()
            .map { it.id }
            .filter { it != anchorId && it in next.world }
            .map { id -> id to (prev.world.getValue(id) - anchorPrev).getDistance() }
            .filter { it.second > 1e-2f }
            .sortedBy { it.second }
            .take(3)
            .toList()
        if (neighbors.isEmpty()) {
            val ratio = if (fitScale > 0f) (currentScale / fitScale).coerceAtLeast(1f) else 1f
            return (newFit * ratio).coerceIn(newFit, newFit * 14f)
        }
        val anchorNext = next.world.getValue(anchorId)
        val target = neighbors.map { (id, dPrev) ->
            val dNext = (next.world.getValue(id) - anchorNext).getDistance().coerceAtLeast(1e-2f)
            dPrev * currentScale / dNext
        }.average().toFloat()
        return target.coerceIn(newFit, newFit * 14f)
    }

    /**
     * Apply viewport for [next] before it becomes the drawn model.
     * Filter changes (favorites ↔ all) always re-fit. Style toggles keep the
     * centroid on the same screen pixel and preserve local station spacing.
     */
    fun adoptModel(next: MapModel, size: Size, forceFit: Boolean = false) {
        val prev = trackedModel
        val filterChanged = prev?.visibleLineIds != next.visibleLineIds
        if (scale == 0f || fitScale <= 0f || prev == null || forceFit || filterChanged) {
            fit(size, next)
            trackedModel = next
            return
        }

        val newFit = fitScaleFor(size, next.bounds)
        // Station nearest the current screen center; must exist in both world systems.
        val anchorId = run {
            val current = centroidStationId?.takeIf { it in prev.world }
                ?: prev.stations.minByOrNull {
                    (prev.world.getValue(it.id) - center).getDistance()
                }?.id
            current?.takeIf { it in next.world }
        }

        val styleChanged = prev.style != next.style
        val newScale = when {
            styleChanged && anchorId != null ->
                scalePreservingLocalSpan(prev, next, anchorId, scale, newFit)
            else -> {
                val zoomRatio = if (fitScale > 0f) (scale / fitScale).coerceAtLeast(1f) else 1f
                (newFit * zoomRatio).coerceIn(newFit, newFit * 14f)
            }
        }

        if (anchorId != null) {
            val oldWorld = prev.world.getValue(anchorId)
            val screen = Offset(
                (oldWorld.x - center.x) * scale + size.width / 2f,
                (oldWorld.y - center.y) * scale + size.height / 2f,
            )
            val newWorld = next.world.getValue(anchorId)
            scale = newScale
            fitScale = newFit
            // Keep that station on the same screen pixel — do not recenter it.
            center = centerForWorldAtScreen(newWorld, screen, newScale, size)
            centroidStationId = anchorId
        } else {
            scale = newScale
            fitScale = newFit
            val panBounds = run {
                val b = next.bounds
                val pad = maxOf(b.width, b.height) * 0.08f
                Rect(b.left - pad, b.top - pad, b.right + pad, b.bottom + pad)
            }
            center = clampCenter(center, newScale, size, panBounds)
            refreshCentroid(from = next)
        }
        trackedModel = next
    }

    /**
     * Center on [myLocation]. Keeps the current zoom when already zoomed in enough to pan;
     * if the network still fits the screen (fit zoom), zoom in first — otherwise
     * [clampCenter] snaps back to the network midpoint and the crosshair looks broken.
     */
    fun centerOnMyLocation(size: Size) {
        if (size.width <= 0f) return
        val loc = myLocation ?: return
        val anchor = if (renderStyle == MapStyle.Geographic) {
            geoWorld(loc.lat, loc.lon)
        } else {
            val nearest = model.stations.minByOrNull {
                distanceMeters(loc.lat, loc.lon, it.lat, it.lon)
            } ?: return
            model.world.getValue(nearest.id)
        }
        val minScale = fitScaleFor(size)
        fitScale = minScale
        // Content fits the viewport when bounds <= size/scale on an axis; pan is then a no-op.
        val canPanX = contentBounds.width > size.width / scale.coerceAtLeast(minScale)
        val canPanY = contentBounds.height > size.height / scale.coerceAtLeast(minScale)
        val needsLocalZoom = scale <= 0f || scale <= minScale * 1.05f || !canPanX || !canPanY
        val targetScale = if (needsLocalZoom) {
            (minScale * 4f).coerceIn(minScale * 1.5f, minScale * 14f)
        } else {
            scale
        }
        scale = targetScale
        center = clampCenter(anchor, targetScale, size)
        refreshCentroid()
    }

    // Refit on size changes while at (or still seeking) fit zoom — the first
    // onSizeChanged can arrive before the map Box has its final height.
    LaunchedEffect(canvasSize) {
        if (canvasSize.width <= 0f) return@LaunchedEffect
        val atFit = scale == 0f || (fitScale > 0f && scale <= fitScale * 1.05f)
        if (atFit) {
            fit(canvasSize)
            trackedModel = model
        }
    }

    LaunchedEffect(centerOnMeSignal) {
        if (centerOnMeSignal > 0 && canvasSize.width > 0f) {
            centerOnMyLocation(canvasSize)
            trackedModel = model
        }
    }

    LaunchedEffect(fitAllSignal) {
        if (fitAllSignal > 0 && canvasSize.width > 0f) {
            fit(canvasSize)
            trackedModel = model
        }
    }

    // Favorites / line-filter changes (same style): always re-fit the new line set.
    LaunchedEffect(model, canvasSize) {
        if (canvasSize.width <= 0f) return@LaunchedEffect
        if (trackedModel === model) return@LaunchedEffect
        if (trackedModel?.style == model.style) {
            adoptModel(model, canvasSize, forceFit = trackedModel?.visibleLineIds != model.visibleLineIds)
        }
    }

    // Style prop changed: lock the current centroid's screen pixel, then flip
    // renderStyle so the first drawn frame of the new style already matches.
    LaunchedEffect(style, canvasSize, visibleLineIds, index) {
        if (style == renderStyle) return@LaunchedEffect
        if (canvasSize.width <= 0f) return@LaunchedEffect
        refreshCentroid()
        val next = MapModel(index, style, visibleLineIds)
        adoptModel(next, canvasSize, forceFit = false)
        renderStyle = style
    }

    fun toScreen(p: Offset): Offset =
        Offset((p.x - center.x) * scale + canvasSize.width / 2, (p.y - center.y) * scale + canvasSize.height / 2)

    fun viewWorldRect(): Rect {
        val halfW = canvasSize.width / (2f * scale)
        val halfH = canvasSize.height / (2f * scale)
        val margin = maxOf(halfW, halfH) * 0.15f
        return Rect(
            center.x - halfW - margin,
            center.y - halfH - margin,
            center.x + halfW + margin,
            center.y + halfH + margin,
        )
    }

    val currentOnStationTap by rememberUpdatedState(onStationTap)

    Canvas(
        modifier
            .clipToBounds()
            .onSizeChanged { canvasSize = Size(it.width.toFloat(), it.height.toFloat()) }
            .pointerInput(model, contentBounds) {
                detectTransformGestures { centroid, pan, zoom, _ ->
                    if (scale == 0f) return@detectTransformGestures
                    val view = Size(size.width.toFloat(), size.height.toFloat())
                    val minScale = fitScaleFor(view)
                    val newScale = (scale * zoom).coerceIn(minScale, minScale * 14f)
                    val half = Offset(view.width / 2f, view.height / 2f)
                    val worldAtCentroid = center + (centroid - half) / scale
                    center = clampCenter(worldAtCentroid - (centroid - half) / newScale - pan / newScale, newScale, view)
                    scale = newScale
                    refreshCentroid()
                }
            }
            .pointerInput(model, contentBounds) {
                detectTapGestures(
                    onDoubleTap = { pos ->
                        val view = Size(size.width.toFloat(), size.height.toFloat())
                        val minScale = fitScaleFor(view)
                        val half = Offset(view.width / 2f, view.height / 2f)
                        val world = center + (pos - half) / scale
                        val newScale = (scale * 2f).coerceIn(minScale, minScale * 14f)
                        scale = newScale
                        center = clampCenter(world - (pos - half) / newScale, newScale, view)
                        refreshCentroid()
                    },
                    onTap = { pos ->
                        val hitRadius = 28.dp.toPx()
                        model.stations
                            .map { it to (toScreen(model.world.getValue(it.id)) - pos).getDistance() }
                            .filter { it.second < hitRadius }
                            .minByOrNull { it.second }
                            ?.let { currentOnStationTap(it.first.id) }
                    },
                )
            },
    ) {
        if (scale == 0f) return@Canvas
        val ink = colors.content
        val paper = colors.background
        val faint = colors.contentSecondary

        val zoomedIn = if (canvasSize.width > 0f) scale / fitScaleFor(canvasSize) else 1f
        val visible = viewWorldRect()

        if (renderStyle == MapStyle.Geographic) {
            model.coast.forEach { run ->
                if (!polylineIntersects(run, visible)) return@forEach
                drawPolyline(run.map(::toScreen), faint, 1.5.dp.toPx())
            }
            fun roadLayer(kind: String, alpha: Float, widthDp: Float) {
                model.roadsByKind[kind].orEmpty().forEach { run ->
                    if (!polylineIntersects(run, visible)) return@forEach
                    drawPolyline(run.map(::toScreen), faint.copy(alpha = alpha), widthDp.dp.toPx())
                }
            }
            roadLayer("freeway", 0.55f, 1.4f)
            if (zoomedIn > 1.35f) roadLayer("arterial", 0.4f, 1.1f)
        }

        drawNetwork(model, renderStyle, ::toScreen, ink, paper, visible)

        val placed = mutableListOf<Rect>(legendRect(measurer, labelStyle))
        val selected = selectedId?.let { model.world[it] }?.let(::toScreen)

        model.stations.forEach { s ->
            val world = model.world.getValue(s.id)
            if (!visible.contains(world) && s.id != selectedId && s.id != centroidStationId) return@forEach
            val p = toScreen(world)
            val major = model.isMajor(s)
            val r = (if (s.lines.size > 1) 5.5f else if (major) 4.5f else 3.5f).dp.toPx()
            // Soft drop shadow on the viewport centroid — same station stays marked across
            // diagram ↔ geographic so the eye can track the fixed anchor.
            if (s.id == centroidStationId) {
                val lift = 2.dp.toPx()
                drawCircle(ink.copy(alpha = 0.12f), r + 2.5.dp.toPx(), p + Offset(lift, lift))
                drawCircle(ink.copy(alpha = 0.28f), r + 1.dp.toPx(), p + Offset(lift * 0.75f, lift * 0.75f))
            }
            drawCircle(paper, r, p)
            drawCircle(ink, r, p, style = Stroke(1.6.dp.toPx()))
            placed += Rect(p, r + 1.dp.toPx())
        }
        if (selected != null) {
            drawCircle(ink, 11.dp.toPx(), selected, style = Stroke(2.5.dp.toPx()))
        }
        if (renderStyle == MapStyle.Geographic && myLocation != null) {
            val me = toScreen(geoWorld(myLocation.lat, myLocation.lon))
            drawCircle(ink, 4.dp.toPx(), me)
            drawCircle(ink, 9.dp.toPx(), me, style = Stroke(1.5.dp.toPx()))
        }

        drawTerminusBullets(model, renderStyle, ::toScreen, ink, paper, measurer, placed)

        val ordered = model.stations.sortedWith(
            compareByDescending<Station> { it.id == selectedId }
                .thenByDescending { it.id == centroidStationId }
                .thenByDescending { it.lines.size }
                .thenByDescending { model.isMajor(it) },
        )
        ordered.forEach { s ->
            val showAll = zoomedIn > 1.8f
            if (!showAll && !model.isMajor(s) && s.id != selectedId && s.id != centroidStationId) return@forEach
            val world = model.world.getValue(s.id)
            if (!visible.contains(world) && s.id != selectedId && s.id != centroidStationId) return@forEach
            val p = toScreen(world)
            val bold = s.id == selectedId || s.id == centroidStationId || s.lines.size > 1
            placeLabel(
                measurer, s.name, p, 8.dp.toPx(),
                labelStyle.copy(fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal), ink, paper, placed,
                force = s.id == selectedId || s.id == centroidStationId,
            )
        }

        // Geographic overview stays sparse — only a few orientation anchors until the user zooms.
        // (OSM baked ~250 places; fit used to flood the map with airports/stadiums/parks.)
        // Relative to fit scale: 2× double-tap is still overview-ish; keep POIs scarce until deeper.
        val landmarkMinZoom = mapOf(
            "airport" to 2.6f, "stadium" to 3.0f, "university" to 3.2f, "landmark" to 2.8f,
            "hospital" to 4.0f, "museum" to 4.2f, "park" to 5.0f, "shopping" to 5.5f,
        )
        val landmarkKindRank = mapOf(
            "airport" to 0, "stadium" to 1, "landmark" to 2, "university" to 3,
            "museum" to 4, "hospital" to 5, "park" to 6, "shopping" to 7,
        )
        // Always OK at fit so the county-scale map still has a handful of bearings.
        val overviewAnchors = setOf(
            "LAX", "Port of LA", "Dodger Stadium", "SoFi Stadium", "Rose Bowl",
            "USC", "UCLA", "Griffith Observatory", "Santa Monica Pier",
        )
        val onDiagram = renderStyle != MapStyle.Geographic
        index.data.landmarks
            .sortedWith(
                compareBy<Landmark> { landmarkKindRank[it.kind] ?: 9 }
                    .thenBy { it.name.length }
                    .thenBy { it.name },
            )
            .forEach { lm ->
                // Schematic: only the overview anchors. Geographic: those at fit, more after zoom.
                if (onDiagram) {
                    if (lm.name !in overviewAnchors) return@forEach
                } else {
                    val overview = lm.name in overviewAnchors
                    if (!overview && zoomedIn < (landmarkMinZoom[lm.kind] ?: 2.0f)) return@forEach
                }
                val anchor = if (renderStyle == MapStyle.Geographic) {
                    val world = geoWorld(lm.lat, lm.lon)
                    if (!visible.contains(world)) return@forEach
                    toScreen(world)
                } else {
                    lm.nearStation?.let { model.world[it] }?.let(::toScreen) ?: return@forEach
                }
                val labeled = placeLabel(
                    measurer, lm.name, anchor, 10.dp.toPx(),
                    labelStyle.copy(fontStyle = FontStyle.Italic, fontSize = labelStyle.fontSize * 0.92f), faint, paper, placed,
                    preferBelow = true,
                )
                // Marker only when the label stuck — orphan squares were adding noise at fit.
                if (labeled && renderStyle == MapStyle.Geographic) {
                    val h = 3.dp.toPx()
                    drawRect(faint, Offset(anchor.x - h, anchor.y - h), Size(2 * h, 2 * h))
                }
            }

        drawLegend(measurer, labelStyle, ink, paper)
    }
}

private fun polylineIntersects(points: List<Offset>, view: Rect): Boolean {
    if (points.isEmpty()) return false
    var minX = Float.POSITIVE_INFINITY
    var minY = Float.POSITIVE_INFINITY
    var maxX = Float.NEGATIVE_INFINITY
    var maxY = Float.NEGATIVE_INFINITY
    for (p in points) {
        if (p.x < minX) minX = p.x
        if (p.y < minY) minY = p.y
        if (p.x > maxX) maxX = p.x
        if (p.y > maxY) maxY = p.y
    }
    return view.overlaps(Rect(minX, minY, maxX, maxY))
}

private fun DrawScope.drawPolyline(points: List<Offset>, color: Color, width: Float, dash: PathEffect? = null) {
    if (points.size < 2) return
    val path = Path().apply {
        moveTo(points[0].x, points[0].y)
        for (i in 1 until points.size) lineTo(points[i].x, points[i].y)
    }
    drawPath(path, color, style = Stroke(width, cap = StrokeCap.Round, join = StrokeJoin.Round, pathEffect = dash))
}

/**
 * Subway lines are hollow (thick ink, thin paper core), light rail is solid, busways are dashed,
 * so line type reads without color on the monochrome display.
 */
private fun DrawScope.drawNetwork(
    model: MapModel,
    style: MapStyle,
    toScreen: (Offset) -> Offset,
    ink: Color,
    paper: Color,
    visible: Rect,
) {
    val railW = 4.dp.toPx()
    val subwayOuter = 6.dp.toPx()
    val subwayInner = 2.4.dp.toPx()
    val buswayW = 2.5.dp.toPx()
    val dash = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx()))

    if (style == MapStyle.Geographic) {
        val ordered = model.lines.sortedBy { if (it.isBusway) 0 else 1 }
        ordered.forEach { line ->
            val world = model.geoLines[line.id].orEmpty()
            if (!polylineIntersects(world, visible)) return@forEach
            val pts = world.map(toScreen)
            when {
                line.isBusway -> drawPolyline(pts, ink, buswayW, dash)
                line.isSubway -> drawPolyline(pts, ink, subwayOuter)
                else -> drawPolyline(pts, ink, railW)
            }
        }
        model.lines.filter { it.isSubway }.forEach { line ->
            val world = model.geoLines[line.id].orEmpty()
            if (!polylineIntersects(world, visible)) return@forEach
            drawPolyline(world.map(toScreen), paper, subwayInner)
        }
        return
    }

    val gap = 6.5.dp.toPx()
    data class Seg(val a: Offset, val b: Offset, val line: Line)
    val segs = model.segments.flatMap { (key, lines) ->
        val a = toScreen(model.world.getValue(key.first))
        val b = toScreen(model.world.getValue(key.second))
        val d = b - a
        val len = d.getDistance().takeIf { it > 0f } ?: return@flatMap emptyList()
        val normal = Offset(-d.y / len, d.x / len)
        lines.sortedBy { model.lines.indexOf(it) }.mapIndexed { i, line ->
            val shift = normal * ((i - (lines.size - 1) / 2f) * gap)
            Seg(a + shift, b + shift, line)
        }
    }
    segs.filter { it.line.isBusway }.forEach {
        drawLine(ink, it.a, it.b, buswayW, StrokeCap.Round, dash)
    }
    segs.filter { !it.line.isBusway }.forEach {
        drawLine(ink, it.a, it.b, if (it.line.isSubway) subwayOuter else railW, StrokeCap.Round)
    }
    segs.filter { it.line.isSubway }.forEach {
        drawLine(paper, it.a, it.b, subwayInner, StrokeCap.Round)
    }
}

private fun DrawScope.drawTerminusBullets(
    model: MapModel,
    style: MapStyle,
    toScreen: (Offset) -> Offset,
    ink: Color,
    paper: Color,
    measurer: TextMeasurer,
    placed: MutableList<Rect>,
) {
    val r = 8.5.dp.toPx()
    model.lines.forEach { line ->
        val seq = line.schematicStations.filter { it in model.world }
        if (seq.size < 2) return@forEach
        listOf(seq.first() to seq[1], seq.last() to seq[seq.size - 2]).forEach { (end, prev) ->
            if (model.throughLines(end) > 0) return@forEach
            val p = toScreen(model.world.getValue(end))
            val q = toScreen(model.world.getValue(prev))
            val d = p - q
            val len = d.getDistance().takeIf { it > 0f } ?: return@forEach
            var c = p + d / len * (r * 2.3f)
            while (placed.any { it.overlaps(Rect(c, r)) }) c += d / len * (r * 1.2f)
            placed += Rect(c, r)
            if (line.isBusway) {
                drawCircle(paper, r, c)
                drawCircle(ink, r, c, style = Stroke(1.5.dp.toPx()))
            } else {
                drawCircle(ink, r, c)
            }
            val text = measurer.measure(
                line.id,
                TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Bold, color = if (line.isBusway) ink else paper),
            )
            drawText(text, topLeft = c - Offset(text.size.width / 2f, text.size.height / 2f))
        }
    }
}

/** Returns true when a label was drawn (false if clipped or collision-skipped). */
private fun DrawScope.placeLabel(
    measurer: TextMeasurer,
    text: String,
    anchor: Offset,
    pad: Float,
    style: TextStyle,
    color: Color,
    paper: Color,
    placed: MutableList<Rect>,
    force: Boolean = false,
    preferBelow: Boolean = false,
): Boolean {
    if (anchor.x < -100 || anchor.y < -40 || anchor.x > size.width + 100 || anchor.y > size.height + 40) return false
    val layout = measurer.measure(text, style.copy(color = color))
    val w = layout.size.width.toFloat()
    val h = layout.size.height.toFloat()
    val right = Offset(anchor.x + pad, anchor.y - h / 2)
    val left = Offset(anchor.x - pad - w, anchor.y - h / 2)
    val below = Offset(anchor.x - w / 2, anchor.y + pad * 1.1f)
    val above = Offset(anchor.x - w / 2, anchor.y - pad * 1.1f - h)
    val candidates = if (preferBelow) listOf(below, above, right, left) else listOf(right, left, above, below)
    fun onScreen(r: Rect) = r.left >= 0 && r.top >= 0 && r.right <= size.width && r.bottom <= size.height
    fun clashes(r: Rect) = placed.count { it.overlaps(r) }
    val spot = candidates.firstOrNull { tl -> Rect(tl, Size(w, h)).let { onScreen(it) && clashes(it) == 0 } }
        ?: if (force) candidates.minBy { tl -> Rect(tl, Size(w, h)).let { clashes(it) + if (onScreen(it)) 0 else 100 } } else return false
    val rect = Rect(spot, Size(w, h))
    placed += rect
    drawRect(paper.copy(alpha = 0.8f), rect.topLeft, rect.size)
    drawText(layout, topLeft = spot)
    return true
}

private val LEGEND = listOf("Subway", "Light rail", "Busway")

private fun DrawScope.legendRect(measurer: TextMeasurer, style: TextStyle): Rect {
    val pad = 8.dp.toPx()
    val textW = LEGEND.maxOf { measurer.measure(it, style.copy(fontSize = style.fontSize * 0.9f)).size.width }
    val boxW = 22.dp.toPx() + 6.dp.toPx() + textW + pad * 2
    val boxH = 16.dp.toPx() * LEGEND.size + pad
    return Rect(Offset(pad, size.height - boxH - pad), Size(boxW, boxH))
}

private fun DrawScope.drawLegend(measurer: TextMeasurer, style: TextStyle, ink: Color, paper: Color) {
    val pad = 8.dp.toPx()
    val rowH = 16.dp.toPx()
    val swatch = 22.dp.toPx()
    val entries = LEGEND
    val textStyle = style.copy(color = ink, fontSize = style.fontSize * 0.9f)
    val layouts = entries.map { measurer.measure(it, textStyle) }
    val box = legendRect(measurer, style)
    val boxW = box.width
    val boxH = box.height
    val origin = box.topLeft
    drawRect(paper, origin, Size(boxW, boxH))
    drawRect(ink, origin, Size(boxW, boxH), style = Stroke(1.dp.toPx()))
    entries.forEachIndexed { i, _ ->
        val y = origin.y + pad / 2 + rowH * i + rowH / 2
        val a = Offset(origin.x + pad, y)
        val b = Offset(origin.x + pad + swatch, y)
        when (i) {
            0 -> {
                drawLine(ink, a, b, 6.dp.toPx(), StrokeCap.Butt)
                drawLine(paper, a, b, 2.4.dp.toPx(), StrokeCap.Butt)
            }
            1 -> drawLine(ink, a, b, 4.dp.toPx(), StrokeCap.Butt)
            else -> drawLine(
                ink, a, b, 2.5.dp.toPx(), StrokeCap.Butt,
                PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx())),
            )
        }
        drawText(layouts[i], topLeft = Offset(b.x + 6.dp.toPx(), y - layouts[i].size.height / 2f))
    }
}
