package eu.chronomap.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.zIndex
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import eu.chronomap.app.generated.resources.Res
import org.jetbrains.compose.resources.ExperimentalResourceApi
import kotlin.math.roundToInt
import kotlin.math.cos
import kotlin.math.PI
import kotlin.math.hypot

private val Ink = Color(0xFF15251F)
private val Muted = Color(0xFF78847D)
private val Green = Color(0xFF226B52)
private val Mint = Color(0xFFBCE6C9)
private val Paper = Color(0xFFF5F6F0)

private const val MAP_MIN_LON = -25.0
private const val MAP_MAX_LON = 45.0
private const val MAP_MIN_LAT = 35.0
private const val MAP_MAX_LAT = 72.0

@Composable
fun ChronoMapApp() {
    var graph by remember { mutableStateOf<RailGraph?>(null) }
    var baseMap by remember { mutableStateOf<List<BasePolygon>>(emptyList()) }
    LaunchedEffect(Unit) {
        withContext(Dispatchers.Default) {
            graph = RailGraph.bundled()
            baseMap = loadBaseMap()
        }
    }
    MaterialTheme(colorScheme = lightColorScheme(primary = Green, background = Paper, surface = Color.White)) {
        if (graph == null) Box(Modifier.fillMaxSize().background(Paper), Alignment.Center) { CircularProgressIndicator(color = Green) }
        else MainScreen(graph!!, baseMap)
    }
}

@Composable
private fun MainScreen(graph: RailGraph, baseMap: List<BasePolygon>) {
    var origin by remember { mutableStateOf(graph.findStation("Paris") ?: graph.stations.first()) }
    var search by remember { mutableStateOf(origin.name) }
    var mode by remember { mutableStateOf(TravelMode.ALL) }
    var hours by remember { mutableFloatStateOf(6f) }
    var showPicker by remember { mutableStateOf(false) }
    var showAll by remember { mutableStateOf(false) }
    var results by remember(origin) { mutableStateOf(emptyList<Reachable>()) }
    var suggestions by remember { mutableStateOf(emptyList<Station>()) }
    LaunchedEffect(origin, mode, hours) {
        // Slider drags can emit many values per second. Let the latest value
        // win instead of starting a full graph traversal for every tick.
        delay(160)
        results = withContext(Dispatchers.Default) { graph.search(origin, (hours * 60).roundToInt(), mode) }
    }
    // Never scan and normalize the full station set during text-field
    // recomposition. Debounce keystrokes and run the bounded search on the
    // background dispatcher so the input remains responsive on older phones.
    LaunchedEffect(search) {
        if (search.isBlank()) {
            suggestions = emptyList()
        } else {
            delay(80)
            suggestions = withContext(Dispatchers.Default) { graph.searchStations(search, 5) }
        }
    }
    val filtered = remember(results) { results.take(10) }

    // Keep every control clear of status/navigation bars on Android and iOS.
    Box(Modifier.fillMaxSize().background(Paper)) {
        Column(Modifier.fillMaxWidth().zIndex(2f).statusBarsPadding().padding(horizontal = 16.dp, vertical = 12.dp)) {
            if (false) Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(35.dp).clip(RoundedCornerShape(12.dp)).background(Mint), Alignment.Center) {
                    Text("↗", color = Green, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text("CHRONOMAP", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold, letterSpacing = 2.sp)
                    Text("EUROPE BY PUBLIC TRANSPORT", color = Color(0xFF9DB6A8), fontSize = 9.sp, letterSpacing = 1.1.sp)
                }
                Text("OFFLINE MAP", color = Mint, fontSize = 9.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp,
                    modifier = Modifier.border(1.dp, Color(0xFF426456), CircleShape).padding(horizontal = 10.dp, vertical = 6.dp))
            }
            if (false) Spacer(Modifier.height(15.dp))
            if (false) Text("Where can you get to?", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
            if (false) Spacer(Modifier.height(10.dp))
            Box {
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Color.White).padding(horizontal = 13.dp, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("FROM", fontSize = 9.sp, color = Muted, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                    Spacer(Modifier.width(12.dp))
                    BasicTextField(value = search, onValueChange = { search = it; showPicker = true }, singleLine = true,
                        textStyle = androidx.compose.ui.text.TextStyle(color = Ink, fontSize = 15.sp, fontWeight = FontWeight.Medium),
                        modifier = Modifier.weight(1f), decorationBox = { inner ->
                            Box { if (search.isEmpty()) Text("Search a city or station", color = Muted, fontSize = 14.sp); inner() }
                        })
                    Text("⌕", color = Green, fontSize = 21.sp, modifier = Modifier.clickable { showPicker = true })
                }
                if (showPicker && suggestions.isNotEmpty()) {
                    Column(Modifier.fillMaxWidth().padding(top = 52.dp).clip(RoundedCornerShape(12.dp)).background(Color.White).border(1.dp, Color(0xFFE0E7E0), RoundedCornerShape(12.dp))) {
                        suggestions.forEach { station ->
                            Row(Modifier.fillMaxWidth().clickable { origin = station; search = station.name; showPicker = false }.padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(station.name, Modifier.weight(1f), color = Ink, fontSize = 14.sp)
                                Text(station.country, color = Muted, fontSize = 11.sp)
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TravelMode.entries.forEach { item ->
                    val selected = item == mode
                    Text(item.label, Modifier.clip(CircleShape).background(if (selected) Mint else Color(0xFF223A30)).clickable { mode = item }.padding(horizontal = 15.dp, vertical = 8.dp),
                        color = if (selected) Ink else Color(0xFFC4D1C9), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }

        Box(Modifier.fillMaxSize().zIndex(0f).background(Color(0xFFEAF0E8))) {
            EuropeMap(graph, origin, results, (hours * 60).roundToInt(), baseMap, Modifier.fillMaxSize())
            Row(Modifier.align(Alignment.BottomStart).navigationBarsPadding().padding(12.dp).clip(RoundedCornerShape(10.dp)).background(Color.White.copy(alpha = .95f)).padding(horizontal = 10.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(8.dp).clip(CircleShape).background(Green)); Spacer(Modifier.width(6.dp))
                Text("${results.size} destinations", color = Ink, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.width(10.dp)); Box(Modifier.width(22.dp).height(1.dp).background(Color(0xFF9BBBA5))); Spacer(Modifier.width(6.dp))
                Text("transit network", color = Muted, fontSize = 10.sp)
            }
            // Compact controls float over the map, leaving it the dominant surface.
            Row(Modifier.align(Alignment.BottomEnd).navigationBarsPadding().padding(12.dp).clip(RoundedCornerShape(12.dp)).background(Color.White.copy(alpha = .96f)).padding(horizontal = 10.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("${results.size} places", color = Green, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.width(6.dp))
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Slider(value = hours, onValueChange = { hours = it }, valueRange = 1f..12f, steps = 10,
                        colors = SliderDefaults.colors(thumbColor = Green, activeTrackColor = Green, inactiveTrackColor = Color(0xFFE5EBE5)), modifier = Modifier.width(125.dp).height(30.dp))
                    Row(Modifier.width(125.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("1h", color = Muted, fontSize = 8.sp)
                        Text("6h", color = Muted, fontSize = 8.sp)
                        Text("12h", color = Muted, fontSize = 8.sp)
                    }
                }
            }
        }

        if (false) Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp)).background(Color.White).padding(horizontal = 20.dp, vertical = 14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Your rail radius", color = Ink, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                    Text("Fastest estimated connections from ${origin.name}", color = Muted, fontSize = 11.sp)
                }
                Text("${results.size}", color = Green, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                Text(" places", color = Muted, fontSize = 11.sp)
            }
            Slider(value = hours, onValueChange = { hours = it }, valueRange = 1f..12f, steps = 10,
                colors = SliderDefaults.colors(thumbColor = Green, activeTrackColor = Green, inactiveTrackColor = Color(0xFFE5EBE5)), modifier = Modifier.height(34.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("1h", color = Muted, fontSize = 10.sp); Text("6h", color = Muted, fontSize = 10.sp); Text("12h", color = Muted, fontSize = 10.sp)
            }
            Spacer(Modifier.height(7.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("NEAREST", color = Muted, fontSize = 9.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.2.sp, modifier = Modifier.weight(1f))
                Text(if (showAll) "SHOW LESS  ↑" else "VIEW ALL  →", color = Green, fontSize = 9.sp, fontWeight = FontWeight.Bold, letterSpacing = .7.sp,
                    modifier = Modifier.clickable { showAll = !showAll })
            }
            Spacer(Modifier.height(6.dp))
            if (filtered.isEmpty()) {
                Text(if (mode == TravelMode.NIGHT) "No bundled night service from ${origin.name} in this time window." else "No destinations in range. Try a longer journey.", color = Muted, fontSize = 12.sp, modifier = Modifier.padding(vertical = 10.dp))
            } else {
                LazyColumn(Modifier.heightIn(max = 148.dp)) {
                    items(if (showAll) results else filtered) { item ->
                        Row(Modifier.fillMaxWidth().clickable { }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(29.dp).clip(CircleShape).background(if (item.minutes < 120) Color(0xFFE1F1E4) else Color(0xFFF0F3ED)), Alignment.Center) {
                                Text(item.station.name.take(1), color = Green, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            }
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(item.station.name, color = Ink, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                                Text(if (item.changes == 0) "Direct service" else "${item.changes} change${if (item.changes == 1) "" else "s"} · estimated", color = Muted, fontSize = 10.sp)
                            }
                            Text(formatTime(item.minutes), color = Ink, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                            Spacer(Modifier.width(5.dp)); Text("↗", color = Green, fontSize = 14.sp)
                        }
                    }
                }
            }
            Spacer(Modifier.height(3.dp))
            Text("Offline estimates · check operators for current timetables", color = Color(0xFF929C95), fontSize = 9.sp)
        }
    }
}

private data class BasePolygon(val name: String, val points: List<Pair<Double, Double>>)

@OptIn(ExperimentalResourceApi::class)
private suspend fun loadBaseMap(): List<BasePolygon> = withContext(Dispatchers.Default) {
    Res.readBytes("files/base_map.csv").decodeToString().lineSequence().mapNotNull { line ->
        val parts = line.split('|', limit = 2)
        if (parts.size != 2) return@mapNotNull null
        val points = parts[1].split(';').mapNotNull { token ->
            val xy = token.split(',', limit = 2)
            if (xy.size != 2) null else xy[0].toDoubleOrNull()?.let { x -> xy[1].toDoubleOrNull()?.let { y -> x to y } }
        }
        if (points.size < 4) null else BasePolygon(parts[0], points)
    }.toList()
}

private fun formatTime(minutes: Int): String {
    val minutePart = (minutes % 60).toString().padStart(2, '0')
    return "${minutes / 60}h $minutePart"
}

@Composable
private fun EuropeMap(graph: RailGraph, origin: Station, reachable: List<Reachable>, limit: Int, baseMap: List<BasePolygon>, modifier: Modifier = Modifier) {
    var precomputed by remember(origin.id) { mutableStateOf("") }
    LaunchedEffect(origin.id) {
        precomputed = withContext(Dispatchers.Default) {
            runCatching { Res.readBytes("files/isochrones/${origin.id}.json").decodeToString() }.getOrDefault("")
        }
    }
    val html = remember(origin.id, reachable, precomputed, limit) { mapLibreHtml(origin, reachable, precomputed, limit) }
    Box(modifier.clip(RoundedCornerShape(22.dp)).background(Color(0xFFE8EFE9))) {
        // Always keep the bundled renderer underneath as an offline fallback;
        // a failed tile network must never turn the map into a blank panel.
        EuropeMapCanvas(graph, origin, reachable, limit, baseMap, Modifier.fillMaxSize())
        EmbeddedMap(html)
    }
}

private fun mapJsonString(value: String): String = "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", " ") + "\""

/** Coarse travel-time raster used for equal-time (isochrone) lines. The graph
 * already gives us a travel time at every reached stop; rasterising the minimum
 * time per geographic cell and running marching-squares produces real level
 * lines without asking the device to draw tens of thousands of markers. */
private fun isochroneGeoJson(reachable: List<Reachable>): String {
    if (reachable.size < 3) return ""
    val cols = 72; val rows = 48
    val unknown = 13 * 60.0
    val grid = Array(rows + 1) { DoubleArray(cols + 1) { unknown } }
    val buckets = mutableMapOf<Pair<Int, Int>, MutableList<Triple<Int, Int, Int>>>()
    reachable.take(9000).forEach { item ->
        val x = (((item.station.lon - MAP_MIN_LON) / (MAP_MAX_LON - MAP_MIN_LON)) * cols).roundToInt().coerceIn(0, cols)
        val y = (((MAP_MAX_LAT - item.station.lat) / (MAP_MAX_LAT - MAP_MIN_LAT)) * rows).roundToInt().coerceIn(0, rows)
        buckets.getOrPut(x to y) { mutableListOf() }.add(Triple(x, y, item.minutes))
    }
    // Interpolate each raster node from nearby reached stops. IDW avoids the
    // artificial straight boundaries produced by filling empty cells with one
    // copied value, while the bucket search keeps this bounded on-device.
    for (y in 0..rows) for (x in 0..cols) {
        val candidates = buildList {
            for (dy in -4..4) for (dx in -4..4) buckets[x + dx to y + dy]?.let { addAll(it) }
        }.sortedBy { (sx, sy, _) -> (sx - x) * (sx - x) + (sy - y) * (sy - y) }.take(10)
        val nearestDistance = candidates.firstOrNull()?.let { (sx, sy, _) -> hypot((sx - x).toDouble(), (sy - y).toDouble()) } ?: Double.POSITIVE_INFINITY
        if (candidates.size >= 3 && nearestDistance <= 2.25) {
            var weighted = 0.0; var total = 0.0
            candidates.forEach { (sx, sy, minutes) ->
                val d = ((sx - x) * (sx - x) + (sy - y) * (sy - y)).toDouble()
                val w = 1.0 / (d + 0.35)
                weighted += minutes * w; total += w
            }
            grid[y][x] = weighted / total
        }
    }
    fun xy(x: Double, y: Double) = "[${MAP_MIN_LON + x / cols * (MAP_MAX_LON - MAP_MIN_LON)},${MAP_MAX_LAT - y / rows * (MAP_MAX_LAT - MAP_MIN_LAT)}]"
    fun crossing(a: Pair<Double, Double>, av: Double, b: Pair<Double, Double>, bv: Double, level: Double): String {
        val t = if (bv == av) .5 else ((level - av) / (bv - av)).coerceIn(0.0, 1.0)
        return xy(a.first + (b.first - a.first) * t, a.second + (b.second - a.second) * t)
    }
    val features = buildList {
        for (hour in 1..12) {
            val level = hour * 60.0
            for (y in 0 until rows) for (x in 0 until cols) {
                val v0 = grid[y][x]; val v1 = grid[y][x + 1]; val v2 = grid[y + 1][x + 1]; val v3 = grid[y + 1][x]
                if (v0 >= unknown || v1 >= unknown || v2 >= unknown || v3 >= unknown) continue
                val edges = mutableListOf<String>()
                if ((v0 < level) != (v1 < level)) edges += crossing(x.toDouble() to y.toDouble(), v0, (x + 1).toDouble() to y.toDouble(), v1, level)
                if ((v1 < level) != (v2 < level)) edges += crossing((x + 1).toDouble() to y.toDouble(), v1, (x + 1).toDouble() to (y + 1).toDouble(), v2, level)
                if ((v2 < level) != (v3 < level)) edges += crossing((x + 1).toDouble() to (y + 1).toDouble(), v2, x.toDouble() to (y + 1).toDouble(), v3, level)
                if ((v3 < level) != (v0 < level)) edges += crossing(x.toDouble() to (y + 1).toDouble(), v3, x.toDouble() to y.toDouble(), v0, level)
                if (edges.size >= 2) add("{\"type\":\"Feature\",\"properties\":{\"hour\":$hour},\"geometry\":{\"type\":\"LineString\",\"coordinates\":[${edges.take(2).joinToString(",")} ]}}")
            }
        }
    }
    return features.joinToString(",")
}

/** ChronoTrains-style station buffers rasterised into one compact contour per
 * hour. The raster is deliberately bounded so generation stays cheap on a
 * phone; marching squares gives a continuous boundary instead of thousands of
 * station circles. */
private fun bufferedIsochroneGeoJson(reachable: List<Reachable>): String {
    if (reachable.isEmpty()) return ""
    val cols = 180; val rows = 108; val kmPerDegreeLat = 111.0; val kmPerDegreeLon = 71.0
    fun coordinate(x: Double, y: Double) = "[${MAP_MIN_LON + x / cols * (MAP_MAX_LON - MAP_MIN_LON)},${MAP_MAX_LAT - y / rows * (MAP_MAX_LAT - MAP_MIN_LAT)}]"
    val features = buildList {
        for (hour in 1..12) {
            val level = hour * 60
            val covered = Array(rows + 1) { BooleanArray(cols + 1) }
            reachable.take(9000).forEach { item ->
                val remaining = level - item.minutes
                if (remaining < 0) return@forEach
                val radiusKm = maxOf(remaining * 0.15, 3.0)
                val cx = ((item.station.lon - MAP_MIN_LON) / (MAP_MAX_LON - MAP_MIN_LON) * cols).roundToInt()
                val cy = ((MAP_MAX_LAT - item.station.lat) / (MAP_MAX_LAT - MAP_MIN_LAT) * rows).roundToInt()
                val rx = maxOf(1, (radiusKm / kmPerDegreeLon / (MAP_MAX_LON - MAP_MIN_LON) * cols).roundToInt())
                val ry = maxOf(1, (radiusKm / kmPerDegreeLat / (MAP_MAX_LAT - MAP_MIN_LAT) * rows).roundToInt())
                for (y in (cy - ry).coerceAtLeast(0)..(cy + ry).coerceAtMost(rows)) {
                    for (x in (cx - rx).coerceAtLeast(0)..(cx + rx).coerceAtMost(cols)) {
                        val dx = (x - cx).toDouble() / rx; val dy = (y - cy).toDouble() / ry
                        if (dx * dx + dy * dy <= 1.0) covered[y][x] = true
                    }
                }
            }
            val segments = mutableListOf<String>()
            for (y in 0 until rows) for (x in 0 until cols) {
                val a = covered[y][x]; val b = covered[y][x + 1]; val c = covered[y + 1][x + 1]; val d = covered[y + 1][x]
                val edges = mutableListOf<String>()
                if (a != b) edges += coordinate(x + .5, y.toDouble())
                if (b != c) edges += coordinate(x + 1.0, y + .5)
                if (c != d) edges += coordinate(x + .5, y + 1.0)
                if (d != a) edges += coordinate(x.toDouble(), y + .5)
                if (edges.size >= 2) segments += "[${edges.take(2).joinToString(",")}]"
                if (edges.size == 4) segments += "[${edges.drop(2).joinToString(",")}]"
            }
            if (segments.isNotEmpty()) add("{\"type\":\"Feature\",\"properties\":{\"hour\":$hour},\"geometry\":{\"type\":\"MultiLineString\",\"coordinates\":[${segments.joinToString(",")}]}}")
        }
    }
    return features.joinToString(",")
}

/** MapLibre's native heatmap layer performs kernel accumulation on the GPU.
 * We send at most 8k reachable stops; the map engine clusters/tiles the visual
 * layer, so the UI never draws one Compose node per station. */
private fun mapLibreHtml(origin: Station, reachable: List<Reachable>, precomputedIsochrones: String, cutoffMinutes: Int): String {
    val features = reachable.take(8000).joinToString(",") { item ->
        "{\"type\":\"Feature\",\"geometry\":{\"type\":\"Point\",\"coordinates\":[${item.station.lon},${item.station.lat}]},\"properties\":{\"minutes\":${item.minutes}}}"
    }
    val originFeature = "{\"type\":\"Feature\",\"geometry\":{\"type\":\"Point\",\"coordinates\":[${origin.lon},${origin.lat}]},\"properties\":{\"name\":${mapJsonString(origin.name)}}}"
    return """<!doctype html><html><head><meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=1,user-scalable=no">
<link href="https://unpkg.com/maplibre-gl@4.7.1/dist/maplibre-gl.css" rel="stylesheet">
<style>html,body,#map{width:100%;height:100%;margin:0;overflow:hidden;background:transparent;touch-action:none}#status{position:absolute;left:50%;top:12px;transform:translateX(-50%);font:13px sans-serif;color:#315447;background:rgba(255,255,255,.82);padding:7px 10px;border-radius:9px;pointer-events:none}#status.ok{display:none}.maplibregl-ctrl-group{border-radius:12px;overflow:hidden}</style></head><body><div id="map"></div><div id="status">Loading map…</div><script>
const heat={"type":"FeatureCollection","features":[$features]};
const origin={"type":"FeatureCollection","features":[$originFeature]};
const isochronesRaw=${precomputedIsochrones.ifBlank { "{\"type\":\"FeatureCollection\",\"features\":[]}" }};
const cutoffHour=Math.floor(${cutoffMinutes}/60);const isochrones={type:'FeatureCollection',features:isochronesRaw.features.filter(f=>f.properties.hour<=cutoffHour)};
function sizeMap(){const el=document.getElementById('map');el.style.width=window.innerWidth+'px';el.style.height=window.innerHeight+'px';}
sizeMap();window.addEventListener('resize',sizeMap);
function start(){sizeMap();const map=new maplibregl.Map({container:'map',style:'https://tiles.openfreemap.org/styles/liberty',center:[${origin.lon},${origin.lat}],zoom:5.7,attributionControl:true});map.addControl(new maplibregl.NavigationControl({showCompass:true}),'top-right');map.on('load',()=>{
const hourColors=['#4b9bd1','#4b9bd1','#38b7ae','#38b7ae','#77c65b','#77c65b','#f1d14b','#f1d14b','#ed793b','#ed793b','#c92d38','#c92d38'];
const heatColors=['rgba(0,0,0,0)',hourColors[0],hourColors[2],hourColors[4],hourColors[6],hourColors[8],hourColors[10]];
map.addSource('reach',{type:'geojson',data:heat});map.addLayer({id:'reach-heat',type:'heatmap',source:'reach',paint:{'heatmap-weight':['interpolate',['linear'],['get','minutes'],0,1,360,0.55,720,0.1],'heatmap-intensity':['interpolate',['linear'],['zoom'],3,0.35,6,0.75,10,1.2],'heatmap-radius':['interpolate',['linear'],['zoom'],3,28,6,38,10,52,14,64],'heatmap-opacity':0.42,'heatmap-color':['interpolate',['linear'],['heatmap-density'],0,heatColors[0],0.16,heatColors[1],0.33,heatColors[2],0.5,heatColors[3],0.67,heatColors[4],0.84,heatColors[5],1,heatColors[6]]}});
if(isochrones.features.length){const hourColor=['match',['get','hour'],1,hourColors[0],2,hourColors[1],3,hourColors[2],4,hourColors[3],5,hourColors[4],6,hourColors[5],7,hourColors[6],8,hourColors[7],9,hourColors[8],10,hourColors[9],11,hourColors[10],12,hourColors[11],hourColors[11]];map.addSource('isochrones',{type:'geojson',data:isochrones});map.addLayer({id:'isochrones-fill',type:'fill',source:'isochrones',paint:{'fill-color':hourColor,'fill-opacity':0.025}});map.addLayer({id:'isochrones',type:'line',source:'isochrones',paint:{'line-color':hourColor,'line-width':['interpolate',['linear'],['zoom'],4,1,8,1.6,12,2.2],'line-opacity':0.78}});}
map.addSource('origin',{type:'geojson',data:origin});map.addLayer({id:'origin-halo',type:'circle',source:'origin',paint:{'circle-radius':18,'circle-color':'#226b52','circle-opacity':0.22}});map.addLayer({id:'origin-dot',type:'circle',source:'origin',paint:{'circle-radius':7,'circle-color':'#226b52','circle-stroke-width':3,'circle-stroke-color':'#fff'}});map.addLayer({id:'origin-label',type:'symbol',source:'origin',layout:{'text-field':['get','name'],'text-size':13,'text-offset':[1.4,0],'text-anchor':'left','text-font':['Noto Sans Bold']},paint:{'text-color':'#15251f','text-halo-color':'#fff','text-halo-width':2}});document.getElementById('status').className='ok';});map.on('error',()=>document.getElementById('status').textContent='Map tiles unavailable — reconnect to load the basemap.');}
const script=document.createElement('script');script.src='https://unpkg.com/maplibre-gl@4.7.1/dist/maplibre-gl.js';script.onload=start;script.onerror=()=>document.getElementById('status').textContent='Map engine unavailable — reconnect to load the basemap.';document.head.appendChild(script);setTimeout(()=>{const s=document.getElementById('status');if(!s.classList.contains('ok'))s.textContent='Basemap unavailable — check your connection.';},10000);
</script></body></html>"""
}

@Composable
private fun EuropeMapCanvas(graph: RailGraph, origin: Station, reachable: List<Reachable>, limit: Int, baseMap: List<BasePolygon>, modifier: Modifier = Modifier) {
    val reachIds = remember(reachable) { reachable.map { it.station.id }.toSet() }
    // Aggregate stops into a fixed geographic grid once per route calculation.
    // The Canvas then draws ~1,500 translucent cells instead of tens of thousands
    // of stop markers, keeping pan/recomposition smooth on low-end phones.
    val heat = remember(reachable) { buildHeatmap(reachable) }
    var mapScale by remember { mutableFloatStateOf(1f) }
    var mapTranslation by remember { mutableStateOf(Offset.Zero) }
    BoxWithConstraints(
        modifier
            .pointerInput(Unit) {
                detectTransformGestures { _, pan, zoomChange, _ ->
                    mapScale = (mapScale * zoomChange).coerceIn(1f, 5f)
                    mapTranslation += pan
                }
            }
            .graphicsLayer {
                scaleX = mapScale
                scaleY = mapScale
                translationX = mapTranslation.x
                translationY = mapTranslation.y
                transformOrigin = TransformOrigin.Center
            }
    ) {
      Canvas(Modifier.fillMaxSize()) {
        // Preserve geographic proportions when the map is resized by portrait
        // fullscreen or the software keyboard. Longitude degrees shrink by
        // cos(latitude), so fit a letterboxed Europe viewport instead of
        // stretching the country geometry to the whole Compose bounds.
        val geographicAspect = ((MAP_MAX_LON - MAP_MIN_LON) * cos(53.0 * PI / 180.0) / (MAP_MAX_LAT - MAP_MIN_LAT)).toFloat()
        val mapWidth = minOf(size.width * .96f, size.height * .88f * geographicAspect)
        val mapHeight = mapWidth / geographicAspect
        val left = (size.width - mapWidth) / 2f; val right = left + mapWidth
        val top = (size.height - mapHeight) / 2f; val bottom = top + mapHeight
        fun point(station: Station): Offset {
            val x = left + ((station.lon - MAP_MIN_LON) / (MAP_MAX_LON - MAP_MIN_LON)).toFloat() * (right - left)
            val y = top + ((MAP_MAX_LAT - station.lat) / (MAP_MAX_LAT - MAP_MIN_LAT)).toFloat() * (bottom - top)
            return Offset(x, y)
        }
        // Soft graticule and quiet coastline hints give the offline plot geographic context.
        for (i in 1..5) {
            val x = left + (right - left) * i / 6f
            drawLine(Color(0xFFDDE6DC), Offset(x, top), Offset(x, bottom), 1.dp.toPx())
        }
        for (i in 1..4) {
            val y = top + (bottom - top) * i / 5f
            drawLine(Color(0xFFDDE6DC), Offset(left, y), Offset(right, y), 1.dp.toPx())
        }
        // Offline Natural Earth country geometry; no network tiles are needed.
        baseMap.forEach { polygon ->
            val p = Path().apply {
                polygon.points.forEachIndexed { index, pair ->
                    val x = left + ((pair.first - MAP_MIN_LON) / (MAP_MAX_LON - MAP_MIN_LON)).toFloat() * (right - left)
                    val y = top + ((MAP_MAX_LAT - pair.second) / (MAP_MAX_LAT - MAP_MIN_LAT)).toFloat() * (bottom - top)
                    if (index == 0) moveTo(x, y) else lineTo(x, y)
                }
                close()
            }
            drawPath(p, Color(0xFFE1EADF))
            drawPath(p, Color(0xFFB9C9BA), style = Stroke(width = .65.dp.toPx()))
        }
        // Reachable footprint: convex envelope over reached stations.
        val reachablePoints = reachable.take(6000).map { point(it.station) }
        val hull = convexHull(reachablePoints)
        if (hull.size > 2) {
            val p = Path().apply { moveTo(hull.first().x, hull.first().y); hull.drop(1).forEach { lineTo(it.x, it.y) }; close() }
            drawPath(p, Color(0xFF88C99B).copy(alpha = .22f))
            drawPath(p, Color(0xFF4B9D6B).copy(alpha = .55f), style = Stroke(width = 1.2.dp.toPx()))
        }
        // Heatmap-style reachability footprint. Cell intensity combines the
        // number of reachable stops and their travel-time proximity to origin.
        val cellWidth = (right - left) / HEAT_COLUMNS
        val cellHeight = (bottom - top) / HEAT_ROWS
        heat.forEach { cell ->
            // A rasterized grid is a true continuous heat surface at this scale,
            // and caps drawing at 2,052 rectangles regardless of station count.
            drawRect(heatColor(cell.intensity), Offset(left + cell.x * cellWidth, top + cell.y * cellHeight), Size(cellWidth + 1f, cellHeight + 1f))
        }
        val originPoint = point(origin)
        drawCircle(Color(0xFF277B59).copy(alpha = .18f), 13.dp.toPx(), originPoint)
        drawCircle(Green, 6.dp.toPx(), originPoint)
        drawCircle(Color.White, 2.5.dp.toPx(), originPoint)
      }
      val labelStations = remember(graph) {
          listOf("london", "paris", "amsterdam", "berlin", "milan", "madrid", "vienna", "prague", "copenhagen", "rome", "lisbon", "zurich", "stockholm")
              .mapNotNull { graph.findStation(it) }
      }
      labelStations.filter { it.id == origin.id || it.id in reachIds }.forEach { station ->
          val x = maxWidth * (.055f + ((station.lon - MAP_MIN_LON) / (MAP_MAX_LON - MAP_MIN_LON)).toFloat() * .91f)
          val y = maxHeight * (.07f + ((MAP_MAX_LAT - station.lat) / (MAP_MAX_LAT - MAP_MIN_LAT)).toFloat() * .84f)
          Text(station.name, Modifier.offset(x = x + 5.dp, y = y - 8.dp).clip(RoundedCornerShape(4.dp)).background(Color.White.copy(alpha = .8f)).padding(horizontal = 3.dp, vertical = 1.dp),
              color = if (station.id == origin.id) Green else Color(0xFF415348), fontSize = 8.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Clip)
      }
    }
}

private const val HEAT_COLUMNS = 54
private const val HEAT_ROWS = 38

private data class HeatCell(val x: Int, val y: Int, val intensity: Float)

private fun buildHeatmap(reachable: List<Reachable>): List<HeatCell> {
    if (reachable.isEmpty()) return emptyList()
    val maxMinutes = reachable.maxOf { it.minutes }.coerceAtLeast(1)
    val buckets = mutableMapOf<Pair<Int, Int>, Float>()
    reachable.forEach { item ->
        val x = (((item.station.lon - MAP_MIN_LON) / (MAP_MAX_LON - MAP_MIN_LON)) * HEAT_COLUMNS).toInt().coerceIn(0, HEAT_COLUMNS - 1)
        val y = (((MAP_MAX_LAT - item.station.lat) / (MAP_MAX_LAT - MAP_MIN_LAT)) * HEAT_ROWS).toInt().coerceIn(0, HEAT_ROWS - 1)
        val timeWeight = 0.35f + 0.65f * (1f - item.minutes.toFloat() / maxMinutes)
        val key = x to y
        buckets[key] = (buckets[key] ?: 0f) + timeWeight
    }
    val maxWeight = buckets.values.maxOrNull()?.coerceAtLeast(1f) ?: 1f
    return buckets.map { (key, weight) -> HeatCell(key.first, key.second, (weight / maxWeight).coerceIn(0f, 1f)) }
}

private fun heatColor(intensity: Float): Color {
    val t = intensity.coerceIn(0f, 1f)
    // Mint/amber ramp reads like density without the visual noise of point clouds.
    val red = (42f + 205f * t).toInt()
    val green = (150f + 55f * (1f - t)).toInt()
    val blue = (104f - 75f * t).toInt()
    return Color(red / 255f, green / 255f, blue / 255f, alpha = .16f + .40f * t)
}

private fun convexHull(points: List<Offset>): List<Offset> {
    if (points.size < 3) return points
    val sorted = points.distinct().sortedWith(compareBy<Offset> { it.x }.thenBy { it.y })
    fun cross(o: Offset, a: Offset, b: Offset) = (a.x - o.x) * (b.y - o.y) - (a.y - o.y) * (b.x - o.x)
    val lower = mutableListOf<Offset>()
    sorted.forEach { p -> while (lower.size >= 2 && cross(lower[lower.lastIndex - 1], lower.last(), p) <= 0) lower.removeAt(lower.lastIndex); lower += p }
    val upper = mutableListOf<Offset>()
    sorted.asReversed().forEach { p -> while (upper.size >= 2 && cross(upper[upper.lastIndex - 1], upper.last(), p) <= 0) upper.removeAt(upper.lastIndex); upper += p }
    return lower.dropLast(1) + upper.dropLast(1)
}
