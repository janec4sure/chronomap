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

class RailGraph private constructor(val stations: List<Station>, private val edges: List<RailEdge>) {
    private val byId = stations.associateBy { it.id }
    // Normalization is relatively expensive (case folding, punctuation and
    // whitespace cleanup). Compute it once while the graph is loaded instead
    // of repeating it for every character typed into the station picker.
    private val searchRows = stations.map { station -> station to normalized(station.name) }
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

    private fun nearestCityCandidate(candidates: List<Station>, query: String): Station? {
        if (candidates.isEmpty()) return null
        val hint = cityHints[query] ?: return candidates.first()
        return candidates.minByOrNull { (it.lat - hint.first) * (it.lat - hint.first) + (it.lon - hint.second) * (it.lon - hint.second) }
    }

    fun findStation(text: String): Station? {
        val query = normalized(text)
        if (query.isBlank()) return null
        return nearestCityCandidate(stations.filter { it.id.equals(text.trim(), true) }, query)
            ?: nearestCityCandidate(stations.filter { normalized(it.name) == query }, query)
            ?: nearestCityCandidate(stations.filter { normalized(it.name).startsWith(query) }, query)
    }

    /** Bounded search keeps the picker responsive even with the complete European stop set. */
    fun searchStations(text: String, limit: Int = 8): List<Station> {
        val query = normalized(text)
        if (query.isBlank()) return emptyList()
        val hint = cityHints[query]
        return searchRows.asSequence()
            .filter { (_, name) -> name.contains(query) }
            .sortedWith(compareBy<Pair<Station, String>> { (_, name) ->
                when {
                    name == query -> 0
                    name.startsWith(query) -> 1
                    else -> 2
                }
            }.thenBy {
                val station = it.first
                if (hint == null) 0.0 else (station.lat - hint.first) * (station.lat - hint.first) + (station.lon - hint.second) * (station.lon - hint.second)
            }.thenBy { it.first.name })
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
            val stationsText = Res.readBytes("files/stations.csv").decodeToString()
            val edgesText = Res.readBytes("files/rail_edges.csv").decodeToString()
            val stations = stationsText.lineSequence().filter { it.isNotBlank() && !it.startsWith("#") }.map { row ->
                val p = row.split('|')
                Station(p[0], p[1], p[2], p[3].toDouble(), p[4].toDouble())
            }.toList()
            val edges = edgesText.lineSequence().filter { it.isNotBlank() && !it.startsWith("#") }.map { row ->
                val p = row.split('|')
                RailEdge(p[0], p[1], p[2].toInt(), p[3] == "1", p.getOrNull(4) ?: "rail", p.getOrNull(5) != "0")
            }.toList()
            return RailGraph(stations, edges)
        }
    }
}

enum class TravelMode(val label: String) { ALL("All rail"), DIRECT("Direct"), NIGHT("Night") }
