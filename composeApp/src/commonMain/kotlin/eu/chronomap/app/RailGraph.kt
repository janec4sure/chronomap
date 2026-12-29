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

private data class QueueEntry(val stationId: String, val minutes: Int)

/** GTFS feeds disagree on country metadata for duplicate stops. Coordinates
 * are authoritative for these known cross-feed collisions, so keep search and
 * the station picker geographically truthful even when one feed is wrong. */
private fun canonicalCountry(country: String, lat: Double, lon: Double): String = when {
    // Berlin Hauptbahnhof and nearby S/U stations.
    lat in 52.40..52.70 && lon in 13.20..13.60 -> "Germany"
    // Genève, Genève-Aéroport, and the Swiss airport precinct.
    lat in 46.17..46.27 && lon in 6.05..6.18 -> "Switzerland"
    else -> country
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

class RailGraph private constructor(val stations: List<Station>, private val edges: List<RailEdge>) {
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
    )

    private val cityCountries = mapOf(
        "paris" to "France", "london" to "United Kingdom", "berlin" to "Germany",
        "madrid" to "Spain", "amsterdam" to "Netherlands", "brussels" to "Belgium",
        "vienna" to "Austria", "rome" to "Italy", "milan" to "Italy", "lisbon" to "Portugal",
        "prague" to "Czechia", "zurich" to "Switzerland", "copenhagen" to "Denmark", "stockholm" to "Sweden",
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
        val query = normalized(text)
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
        val query = normalized(text)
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
            }.thenBy { stationScore(it.first, query, hint) }
            .thenBy { it.first.name })
            .map { it.first }
            .take(limit)
            .toList()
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
                    country = canonicalCountry(country, lat, lon),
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
            return RailGraph(stations, edges)
        }
    }
}

enum class TravelMode(val label: String) { ALL("All rail"), DIRECT("Direct"), NIGHT("Night") }
