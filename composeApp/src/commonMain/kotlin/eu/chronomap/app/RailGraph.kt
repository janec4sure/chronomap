package eu.chronomap.app

import eu.chronomap.app.generated.resources.Res
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.jetbrains.compose.resources.ExperimentalResourceApi

data class Station(val id: String, val name: String, val country: String, val lon: Double, val lat: Double)
data class RailEdge(
    val from: String,
    val to: String,
    val minutes: Int,
    val night: Boolean,
    val mode: String = "rail",
    val bidirectional: Boolean = true,
)
data class Reachable(val station: Station, val minutes: Int, val changes: Int)

private val cityAliases = mapOf(
    "vienna" to "wien", "brussels" to "bruxelles", "frankfurt" to "frankfurt",
    "munich" to "munchen", "hamburg" to "hamburg", "cologne" to "koln",
    "warsaw" to "warszawa", "budapest" to "budapest", "lyon" to "lyon",
    "marseille" to "marseille", "barcelona" to "barcelona",
)

private data class QueueEntry(val stationId: String, val minutes: Int)

private data class CountryPolygon(
    val name: String,
    val points: List<Pair<Double, Double>>,
    val minLon: Double,
    val maxLon: Double,
    val minLat: Double,
    val maxLat: Double,
)

private fun loadCountryPolygons(csv: String): List<CountryPolygon> = csv.lineSequence().mapNotNull { line ->
    val parts = line.split('|', limit = 2)
    if (parts.size != 2) return@mapNotNull null
    val points = parts[1].split(';').mapNotNull { token ->
        val xy = token.split(',', limit = 2)
        if (xy.size != 2) null else xy[0].toDoubleOrNull()?.let { lon -> xy[1].toDoubleOrNull()?.let { lat -> lon to lat } }
    }
    if (points.size < 3) return@mapNotNull null
    CountryPolygon(parts[0], points, points.minOf { it.first }, points.maxOf { it.first }, points.minOf { it.second }, points.maxOf { it.second })
}.toList()

private fun contains(polygon: CountryPolygon, lon: Double, lat: Double): Boolean {
    if (lon !in polygon.minLon..polygon.maxLon || lat !in polygon.minLat..polygon.maxLat) return false
    var inside = false
    var previous = polygon.points.last()
    polygon.points.forEach { current ->
        val intersects = ((current.second > lat) != (previous.second > lat)) &&
            (lon < (previous.first - current.first) * (lat - current.second) / (previous.second - current.second) + current.first)
        if (intersects) inside = !inside
        previous = current
    }
    return inside
}

/** GTFS feeds often disagree on country metadata for duplicate stops. Use the
 * bundled geographic polygons as the authoritative offline source instead of
 * trusting any single provider's country field. */
private fun canonicalCountry(country: String, lat: Double, lon: Double, polygons: List<CountryPolygon>): String {
    // The bundled Natural Earth outline is intentionally low resolution and
    // places Geneva just outside Switzerland's simplified southern edge. Keep
    // these border-city corrections ahead of the general polygon lookup.
    if (lat in 46.17..46.27 && lon in 6.05..6.18) return "Switzerland"
    if (lat in 52.40..52.70 && lon in 13.20..13.60) return "Germany"
    return polygons.asSequence()
        .filter { contains(it, lon, lat) }
        // Coarse Natural Earth borders can overlap at small border regions;
        // prefer the smallest containing country polygon over a neighboring
        // country's broad outline.
        .minByOrNull { (it.maxLon - it.minLon) * (it.maxLat - it.minLat) }
        ?.name ?: country
}

/** Small common-code binary heap, so route search stays O((V + E) log V) on mobile. */
private class MinuteQueue {
    private val values = mutableListOf<QueueEntry>()

    fun isEmpty() = values.isEmpty()

    fun add(entry: QueueEntry) {
        values += entry
        var child = values.lastIndex
        while (child > 0) {
            val parent = (child - 1) / 2
            if (values[parent].minutes <= values[child].minutes) break
            val swap = values[parent]
            values[parent] = values[child]
            values[child] = swap
            child = parent
        }
    }

    fun removeMin(): QueueEntry {
        check(values.isNotEmpty())
        val minimum = values[0]
        val last = values.removeAt(values.lastIndex)
        if (values.isNotEmpty()) {
            values[0] = last
            var parent = 0
            while (true) {
                val left = parent * 2 + 1
                val right = left + 1
                if (left >= values.size) break
                val child = if (right < values.size && values[right].minutes < values[left].minutes) right else left
                if (values[parent].minutes <= values[child].minutes) break
                val swap = values[parent]
                values[parent] = values[child]
                values[child] = swap
                parent = child
            }
        }
        return minimum
    }
}

/** Tiny little-endian reader for the compact indexed graph resources. */
private class GraphBinaryReader(private val bytes: ByteArray) {
    private var position = 0

    fun skip(count: Int) { position += count }

    fun uint16(): Int {
        val value = (bytes[position].toInt() and 0xFF) or ((bytes[position + 1].toInt() and 0xFF) shl 8)
        position += 2
        return value
    }

    fun uint32(): Int {
        val value = (bytes[position].toInt() and 0xFF) or
            ((bytes[position + 1].toInt() and 0xFF) shl 8) or
            ((bytes[position + 2].toInt() and 0xFF) shl 16) or
            ((bytes[position + 3].toInt() and 0xFF) shl 24)
        position += 4
        return value
    }

    fun byte(): Int = bytes[position++].toInt() and 0xFF

    fun float32(): Float = Float.fromBits(uint32())

    fun text(): String {
        val length = uint16()
        val value = bytes.copyOfRange(position, position + length).decodeToString()
        position += length
        return value
    }
}

class RailGraph private constructor(
    val stations: List<Station>,
    private val edges: List<RailEdge>,
    private val precomputedOrigins: Set<String>,
) {
    private val byId = stations.associateBy { it.id }
    // Normalization is relatively expensive (case folding, punctuation and
    // whitespace cleanup). Compute it once while the graph is loaded instead
    // of repeating it for every character typed into the station picker.
    private val searchRows = stations.map { station -> station to normalized(station.name) }
    private val byNormalizedName = searchRows.groupBy({ it.second }, { it.first })
    private val links = buildMap<String, MutableList<RailEdge>> {
        stations.forEach { put(it.id, mutableListOf()) }
        edges.forEach { edge ->
            getValue(edge.from).add(edge)
            if (edge.bidirectional) getValue(edge.to).add(edge.copy(from = edge.to, to = edge.from))
        }
    }

    private fun normalized(value: String): String = value.trim().lowercase()
        .replace("ä", "a").replace("ö", "o").replace("ü", "u")
        .replace("ß", "ss")
        .filter { it.isLetterOrDigit() || it.isWhitespace() }
        .replace(Regex("\\s+"), " ")

    private val cityHints = mapOf(
        "paris" to (48.8566 to 2.3522), "london" to (51.5072 to -0.1276),
        "berlin" to (52.5200 to 13.4050), "madrid" to (40.4168 to -3.7038),
        "amsterdam" to (52.3676 to 4.9041), "brussels" to (50.8503 to 4.3517),
        "vienna" to (48.2082 to 16.3738), "rome" to (41.9028 to 12.4964),
        "milan" to (45.4642 to 9.1900), "lisbon" to (38.7223 to -9.1393),
        "prague" to (50.0755 to 14.4378), "zurich" to (47.3769 to 8.5417),
        "copenhagen" to (55.6761 to 12.5683), "stockholm" to (59.3293 to 18.0686),
        "wien" to (48.2082 to 16.3738), "bruxelles" to (50.8503 to 4.3517),
        "frankfurt" to (50.1109 to 8.6821), "munchen" to (48.1351 to 11.5820),
        "hamburg" to (53.5511 to 9.9937), "koln" to (50.9375 to 6.9603),
        "warszawa" to (52.2297 to 21.0122), "budapest" to (47.4979 to 19.0402),
        "lyon" to (45.7640 to 4.8357), "marseille" to (43.2965 to 5.3698),
        "barcelona" to (41.3874 to 2.1686),
    )

    private val cityCountries = mapOf(
        "paris" to "France", "london" to "United Kingdom", "berlin" to "Germany",
        "madrid" to "Spain", "amsterdam" to "Netherlands", "brussels" to "Belgium",
        "vienna" to "Austria", "rome" to "Italy", "milan" to "Italy", "lisbon" to "Portugal",
        "prague" to "Czechia", "zurich" to "Switzerland", "copenhagen" to "Denmark", "stockholm" to "Sweden",
        "wien" to "Austria", "bruxelles" to "Belgium", "frankfurt" to "Germany", "munchen" to "Germany",
        "hamburg" to "Germany", "koln" to "Germany", "warszawa" to "Poland", "budapest" to "Hungary",
        "lyon" to "France", "marseille" to "France", "barcelona" to "Spain",
    )

    private fun stationScore(station: Station, query: String, hint: Pair<Double, Double>?): Double {
        val city = cityHintFor(query)
        val cityKey = cityCountries.keys.firstOrNull { query == it || query.startsWith("$it ") }
        val countryPenalty = if (cityKey != null && station.country.equals(cityCountries[cityKey], true)) 0.0 else 1_000_000.0
        val name = station.name.lowercase()
        val intercityBonus = when {
            cityKey == "london" && name.contains("st pancras") -> -100_000.0
            cityKey == "paris" && name.contains("gare du nord") -> -100_000.0
            else -> 0.0
        }
        val distance = hint?.let { (station.lat - it.first) * (station.lat - it.first) + (station.lon - it.second) * (station.lon - it.second) } ?: 0.0
        return countryPenalty + intercityBonus + distance
    }

    private fun nearestCityCandidate(candidates: List<Station>, query: String): Station? {
        if (candidates.isEmpty()) return null
        val hint = cityHintFor(query) ?: return candidates.first()
        return candidates.minWithOrNull(compareBy<Station> { stationScore(it, query, hint) }.thenBy { it.name })
    }

    // Queries such as "berlin h" still belong to Berlin. Matching the longest
    // city prefix prevents identically named stops in other countries winning.
    private fun cityHintFor(query: String): Pair<Double, Double>? = cityHints.entries
        .filter { query == it.key || query.startsWith("${it.key} ") }
        .maxByOrNull { it.key.length }
        ?.value

    fun findStation(text: String): Station? {
        val query = cityAliases[normalized(text)] ?: normalized(text)
        if (query.isBlank()) return null
        val idMatch = byId.entries.firstOrNull { it.key.equals(text.trim(), true) }?.value
        return idMatch
            ?: nearestCityCandidate(byNormalizedName[query].orEmpty(), query)
            ?: nearestCityCandidate(
                searchRows.asSequence()
                    .filter { it.second.startsWith(query) }
                    .map { it.first }
                    .toList(),
                query,
            )
    }

    /** Bounded search keeps the picker responsive even with the complete European stop set. */
    fun searchStations(text: String, limit: Int = 8): List<Station> {
        val query = cityAliases[normalized(text)] ?: normalized(text)
        if (query.isBlank()) return emptyList()
        val hint = cityHintFor(query)
        return searchRows.asSequence()
            .filter { (_, name) -> name.contains(query) }
            .sortedWith(compareBy<Pair<Station, String>> { (_, name) ->
                when {
                    name == query -> 0
                    name.startsWith(query) -> 1
                    else -> 2
                }
            }
            // Prefer origins with bundled hourly polygons. Selecting one of
            // these keeps the first map render instant and avoids doing the
            // expensive contour solve on the phone.
            .thenBy { if (it.first.id in precomputedOrigins) 0 else 1 }
            .thenBy { stationScore(it.first, query, hint) }
            .thenBy { if (it.first.name.lowercase().contains("hbf") || it.first.name.lowercase().contains("hauptbahnhof") || it.first.name.lowercase().contains("central") || it.first.name.lowercase().contains("gare")) 0 else 1 }
            .thenBy { it.first.name })
            .map { it.first }
            .take(limit)
            .toList()
    }

    /** Resolve any station in a city to the nearest origin with bundled
     * isochrone geometry. This keeps Waterloo/Victoria/etc. on the fast,
     * city-level geometry instead of solving a new field on the phone. */
    fun precomputedOriginId(origin: Station): String? {
        if (origin.id in precomputedOrigins) return origin.id
        val city = cityHints.values.minByOrNull { (lat, lon) ->
            (origin.lat - lat) * (origin.lat - lat) + (origin.lon - lon) * (origin.lon - lon)
        } ?: return null
        val cityDistance = (origin.lat - city.first) * (origin.lat - city.first) + (origin.lon - city.second) * (origin.lon - city.second)
        if (cityDistance > 1.5 * 1.5) return null
        return stations.asSequence()
            .filter { it.id in precomputedOrigins }
            .filter { (it.lat - city.first) * (it.lat - city.first) + (it.lon - city.second) * (it.lon - city.second) <= 1.5 * 1.5 }
            .minByOrNull { (it.lat - origin.lat) * (it.lat - origin.lat) + (it.lon - origin.lon) * (it.lon - origin.lon) }
            ?.id
    }

    suspend fun search(origin: Station, limit: Int, mode: TravelMode): List<Reachable> {
        val best = mutableMapOf(origin.id to 0)
        val changes = mutableMapOf(origin.id to 0)
        val queue = MinuteQueue().apply { add(QueueEntry(origin.id, 0)) }
        var visited = 0
        while (!queue.isEmpty()) {
            if ((visited++ and 255) == 0) currentCoroutineContext().ensureActive()
            val current = queue.removeMin()
            val id = current.stationId
            if (current.minutes != best[id]) continue
            if (current.minutes > limit) break
            val nextChangeCount = changes.getValue(id)
            links[id].orEmpty().forEach { edge ->
                if (mode == TravelMode.NIGHT && !edge.night) return@forEach
                val nextChanges = nextChangeCount + if (id == origin.id) 0 else 1
                if (mode == TravelMode.DIRECT && nextChanges > 0) return@forEach
                val candidate = current.minutes + edge.minutes + if (id == origin.id) 0 else 20
                val previous = best[edge.to]
                if (previous == null || candidate < previous || (candidate == previous && nextChanges < (changes[edge.to] ?: Int.MAX_VALUE))) {
                    best[edge.to] = candidate
                    changes[edge.to] = nextChanges
                    queue.add(QueueEntry(edge.to, candidate))
                }
            }
        }
        return best.entries.mapNotNull { (id, minutes) ->
            val station = byId[id] ?: return@mapNotNull null
            if (id == origin.id || minutes > limit) null else Reachable(station, minutes, changes[id] ?: 0)
        }.sortedBy { it.minutes }
    }

    companion object {
        @OptIn(ExperimentalResourceApi::class)
        suspend fun bundled(): RailGraph {
            val countryPolygons = loadCountryPolygons(Res.readBytes("files/base_map.csv").decodeToString())
            val stationReader = GraphBinaryReader(Res.readBytes("files/stations.bin"))
            stationReader.skip(6) // CMST1\0
            val stationCount = stationReader.uint32()
            val stations = ArrayList<Station>(stationCount)
            repeat(stationCount) {
                val id = stationReader.text()
                val name = stationReader.text()
                val country = stationReader.text()
                val lon = stationReader.float32().toDouble()
                val lat = stationReader.float32().toDouble()
                stations += Station(
                    id = id,
                    name = name,
                    country = canonicalCountry(country, lat, lon, countryPolygons),
                    lon = lon,
                    lat = lat,
                )
            }
            val edgeReader = GraphBinaryReader(Res.readBytes("files/edges.bin"))
            edgeReader.skip(6) // CMEG1\0
            val edgeCount = edgeReader.uint32()
            val edges = ArrayList<RailEdge>(edgeCount)
            repeat(edgeCount) {
                val from = stations[edgeReader.uint32()].id
                val to = stations[edgeReader.uint32()].id
                val minutes = edgeReader.uint16()
                val night = edgeReader.byte() == 1
                val mode = when (edgeReader.byte()) {
                    1 -> "ferry"
                    2 -> "cable"
                    3 -> "bus"
                    else -> "rail"
                }
                val bidirectional = edgeReader.byte() != 0
                edges += RailEdge(from, to, minutes, night, mode, bidirectional)
            }
            val precomputedOrigins = runCatching {
                Regex("\\\"(s_[a-z0-9]+)\\\"")
                    .findAll(Res.readBytes("files/isochrones/index.json").decodeToString())
                    .map { it.groupValues[1] }
                    .toSet()
            }.getOrDefault(emptySet())
            return RailGraph(stations, edges, precomputedOrigins)
        }
    }
}

enum class TravelMode(val label: String) { ALL("All rail"), DIRECT("Direct"), NIGHT("Night") }
