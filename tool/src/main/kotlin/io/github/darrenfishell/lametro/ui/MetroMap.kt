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
import io.github.darrenfishell.lametro.data.Line
import io.github.darrenfishell.lametro.data.MetroIndex
import io.github.darrenfishell.lametro.data.Station
import kotlin.math.cos
import kotlin.math.min

private const val DIAGRAM_UNIT = 40f
private const val GEO_UNIT = 3000f
private const val REF_LAT = 34.05
private const val REF_LON = -118.25
private val COS_REF = cos(Math.toRadians(REF_LAT)).toFloat()

private fun geoWorld(lat: Double, lon: Double) =
    Offset(((lon - REF_LON) * COS_REF * GEO_UNIT).toFloat(), ((REF_LAT - lat) * GEO_UNIT).toFloat())

private class MapModel(index: MetroIndex, val style: MapStyle) {
    val lines: List<Line> = index.lines
    val stations: List<Station> = index.stations.filter {
        if (style == MapStyle.Diagram) !it.minor && it.sx != null && it.sy != null else !it.minor
    }
    val world: Map<String, Offset> = stations.associate { s ->
        s.id to if (style == MapStyle.Diagram) {
            Offset(s.sx!!.toFloat() * DIAGRAM_UNIT, s.sy!!.toFloat() * DIAGRAM_UNIT)
        } else {
            geoWorld(s.lat, s.lon)
        }
    }
    val bounds: Rect = world.values.let { pts ->
        Rect(pts.minOf { it.x }, pts.minOf { it.y }, pts.maxOf { it.x }, pts.maxOf { it.y })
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
    recenterSignal: Int,
    onStationTap: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val model = remember(index, style) { MapModel(index, style) }
    val colors = LightThemeTokens.colors
    val labelStyle = LightThemeTokens.typography.superfine.let { it.copy(fontSize = 11.sp, lineHeight = 12.sp) }
    val measurer = rememberTextMeasurer()

    var canvasSize by remember { mutableStateOf(Size.Zero) }
    var scale by remember(style) { mutableFloatStateOf(0f) }
    var center by remember(style) { mutableStateOf(Offset.Zero) }

    // Slightly padded so terminus bullets just outside the station hull stay reachable.
    val contentBounds = remember(model) {
        val b = model.bounds
        val pad = maxOf(b.width, b.height) * 0.1f
        Rect(b.left - pad, b.top - pad, b.right + pad, b.bottom + pad)
    }

    fun fitScaleFor(size: Size): Float =
        min(size.width / contentBounds.width, size.height / contentBounds.height)

    fun clampCenter(c: Offset, s: Float, size: Size): Offset {
        val halfW = size.width / (2f * s)
        val halfH = size.height / (2f * s)
        val x = if (contentBounds.width <= size.width / s) {
            contentBounds.center.x
        } else {
            c.x.coerceIn(contentBounds.left + halfW, contentBounds.right - halfW)
        }
        val y = if (contentBounds.height <= size.height / s) {
            contentBounds.center.y
        } else {
            c.y.coerceIn(contentBounds.top + halfH, contentBounds.bottom - halfH)
        }
        return Offset(x, y)
    }

    fun fit(size: Size) {
        if (size.width <= 0f) return
        scale = fitScaleFor(size)
        center = clampCenter(contentBounds.center, scale, size)
    }

    LaunchedEffect(recenterSignal, canvasSize, style) {
        if (canvasSize.width > 0f && (scale == 0f || recenterSignal > 0)) fit(canvasSize)
    }

    fun toScreen(p: Offset): Offset =
        Offset((p.x - center.x) * scale + canvasSize.width / 2, (p.y - center.y) * scale + canvasSize.height / 2)

    Canvas(
        modifier
            .clipToBounds()
            .onSizeChanged { canvasSize = Size(it.width.toFloat(), it.height.toFloat()) }
            .pointerInput(style, contentBounds) {
                detectTransformGestures { centroid, pan, zoom, _ ->
                    if (scale == 0f) return@detectTransformGestures
                    val view = Size(size.width.toFloat(), size.height.toFloat())
                    val fitScale = fitScaleFor(view)
                    val newScale = (scale * zoom).coerceIn(fitScale, fitScale * 14f)
                    val half = Offset(view.width / 2f, view.height / 2f)
                    val worldAtCentroid = center + (centroid - half) / scale
                    center = clampCenter(worldAtCentroid - (centroid - half) / newScale - pan / newScale, newScale, view)
                    scale = newScale
                }
            }
            .pointerInput(style, contentBounds) {
                detectTapGestures(
                    onDoubleTap = { pos ->
                        val view = Size(size.width.toFloat(), size.height.toFloat())
                        val fitScale = fitScaleFor(view)
                        val half = Offset(view.width / 2f, view.height / 2f)
                        val world = center + (pos - half) / scale
                        val newScale = (scale * 2f).coerceIn(fitScale, fitScale * 14f)
                        scale = newScale
                        center = clampCenter(world - (pos - half) / newScale, newScale, view)
                    },
                    onTap = { pos ->
                        val hitRadius = 28.dp.toPx()
                        model.stations
                            .map { it to (toScreen(model.world.getValue(it.id)) - pos).getDistance() }
                            .filter { it.second < hitRadius }
                            .minByOrNull { it.second }
                            ?.let { onStationTap(it.first.id) }
                    },
                )
            },
    ) {
        if (scale == 0f) return@Canvas
        val ink = colors.content
        val paper = colors.background
        val faint = colors.contentSecondary

        val zoomedIn = if (canvasSize.width > 0f) scale / fitScaleFor(canvasSize) else 1f

        if (style == MapStyle.Geographic) {
            model.coast.forEach { drawPolyline(it.map(::toScreen), faint, 1.5.dp.toPx()) }
            // Freeways always; primary arterials near the rail network once zoomed in.
            fun roadLayer(kind: String, alpha: Float, widthDp: Float) {
                model.roadsByKind[kind].orEmpty().forEach {
                    drawPolyline(it.map(::toScreen), faint.copy(alpha = alpha), widthDp.dp.toPx())
                }
            }
            roadLayer("freeway", 0.55f, 1.4f)
            if (zoomedIn > 1.35f) roadLayer("arterial", 0.4f, 1.1f)
        }

        drawNetwork(model, style, ::toScreen, ink, paper)

        val placed = mutableListOf<Rect>(legendRect(measurer, labelStyle))
        val selected = selectedId?.let { model.world[it] }?.let(::toScreen)

        model.stations.forEach { s ->
            val p = toScreen(model.world.getValue(s.id))
            val major = model.isMajor(s)
            val r = (if (s.lines.size > 1) 5.5f else if (major) 4.5f else 3.5f).dp.toPx()
            drawCircle(paper, r, p)
            drawCircle(ink, r, p, style = Stroke(1.6.dp.toPx()))
            placed += Rect(p, r + 1.dp.toPx())
        }
        if (selected != null) {
            drawCircle(ink, 11.dp.toPx(), selected, style = Stroke(2.5.dp.toPx()))
        }
        if (style == MapStyle.Geographic && myLocation != null) {
            val me = toScreen(geoWorld(myLocation.lat, myLocation.lon))
            drawCircle(ink, 4.dp.toPx(), me)
            drawCircle(ink, 9.dp.toPx(), me, style = Stroke(1.5.dp.toPx()))
        }

        drawTerminusBullets(model, style, ::toScreen, ink, paper, measurer, placed)

        val ordered = model.stations.sortedWith(
            compareByDescending<Station> { it.id == selectedId }
                .thenByDescending { it.lines.size }
                .thenByDescending { model.isMajor(it) },
        )
        ordered.forEach { s ->
            val showAll = zoomedIn > 1.8f
            if (!showAll && !model.isMajor(s) && s.id != selectedId) return@forEach
            val p = toScreen(model.world.getValue(s.id))
            val bold = s.id == selectedId || s.lines.size > 1
            placeLabel(
                measurer, s.name, p, 8.dp.toPx(),
                labelStyle.copy(fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal), ink, paper, placed,
                force = s.id == selectedId,
            )
        }

        val landmarkMinZoom = mapOf(
            "airport" to 0f, "stadium" to 0.8f, "university" to 1.1f, "landmark" to 1.0f,
            "hospital" to 1.7f, "museum" to 1.9f, "park" to 2.3f, "shopping" to 2.5f,
        )
        index.data.landmarks.forEach { lm ->
            val onDiagram = style != MapStyle.Geographic
            // Schematic only gets a few orientation anchors; the dense OSM set is geographic-only.
            if (onDiagram && lm.kind !in setOf("airport", "stadium", "landmark")) return@forEach
            if (!onDiagram && zoomedIn < (landmarkMinZoom[lm.kind] ?: 1.2f)) return@forEach
            val anchor = if (style == MapStyle.Geographic) {
                toScreen(geoWorld(lm.lat, lm.lon))
            } else {
                lm.nearStation?.let { model.world[it] }?.let(::toScreen) ?: return@forEach
            }
            if (style == MapStyle.Geographic) {
                val h = 3.dp.toPx()
                drawRect(faint, Offset(anchor.x - h, anchor.y - h), Size(2 * h, 2 * h))
            }
            placeLabel(
                measurer, lm.name, anchor, 10.dp.toPx(),
                labelStyle.copy(fontStyle = FontStyle.Italic, fontSize = labelStyle.fontSize * 0.92f), faint, paper, placed,
                preferBelow = true,
            )
        }

        drawLegend(measurer, labelStyle, ink, paper)
    }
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
) {
    val railW = 4.dp.toPx()
    val subwayOuter = 6.dp.toPx()
    val subwayInner = 2.4.dp.toPx()
    val buswayW = 2.5.dp.toPx()
    val dash = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx()))

    if (style == MapStyle.Geographic) {
        val ordered = model.lines.sortedBy { if (it.isBusway) 0 else 1 }
        ordered.forEach { line ->
            val pts = model.geoLines[line.id].orEmpty().map(toScreen)
            when {
                line.isBusway -> drawPolyline(pts, ink, buswayW, dash)
                line.isSubway -> drawPolyline(pts, ink, subwayOuter)
                else -> drawPolyline(pts, ink, railW)
            }
        }
        model.lines.filter { it.isSubway }.forEach { line ->
            drawPolyline(model.geoLines[line.id].orEmpty().map(toScreen), paper, subwayInner)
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
) {
    if (anchor.x < -100 || anchor.y < -40 || anchor.x > size.width + 100 || anchor.y > size.height + 40) return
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
        ?: if (force) candidates.minBy { tl -> Rect(tl, Size(w, h)).let { clashes(it) + if (onScreen(it)) 0 else 100 } } else return
    val rect = Rect(spot, Size(w, h))
    placed += rect
    drawRect(paper.copy(alpha = 0.8f), rect.topLeft, rect.size)
    drawText(layout, topLeft = spot)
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
