#!/usr/bin/env python3
"""Precompute ChronoTrains-style hourly polygons for graph hubs.

The mobile app keeps the full station/edge graph, but only bundles geometry for
major hubs. Each origin is solved once offline; the app then loads one small
GeoJSON file when that origin is selected instead of doing polygon unions on a
phone.
"""
from __future__ import annotations

import heapq
import json
import math
from collections import Counter, defaultdict
from pathlib import Path

from shapely.affinity import scale
from shapely.geometry import Point, mapping
from shapely.ops import unary_union

ROOT = Path(__file__).resolve().parents[1]
FILES = ROOT / "composeApp/src/commonMain/composeResources/files"
OUT = FILES / "isochrones"
MAX_MINUTES = 12 * 60
SPEED_KM_PER_MINUTE = 0.15
INTERCHANGE = 20
LAT_KM = 111.0
HINTS = {
    "london", "paris", "berlin", "madrid", "amsterdam", "brussels", "vienna", "rome", "milan",
    "lisbon", "prague", "zurich", "copenhagen", "stockholm", "oslo", "helsinki", "warsaw",
    "munich", "hamburg", "frankfurt", "stuttgart", "lyon", "marseille", "bordeaux", "toulouse",
    "barcelona", "valencia", "seville", "porto", "edinburgh", "manchester", "birmingham",
    "rotterdam", "antwerp", "ghent", "geneva", "basel", "salzburg", "budapest", "krakow",
    "bucharest", "sofia", "zagreb", "ljubljana", "bratislava", "belgrade", "athens", "dublin",
}


def read_graph():
    stations = {}
    for line in (FILES / "stations.csv").open(encoding="utf-8"):
        if not line.strip() or line.startswith("#"):
            continue
        station_id, name, country, lon, lat = line.rstrip().split("|")
        stations[station_id] = (name, float(lon), float(lat))
    links = defaultdict(list)
    degree = Counter()
    for line in (FILES / "rail_edges.csv").open(encoding="utf-8"):
        if not line.strip() or line.startswith("#"):
            continue
        source, target, minutes, _night, _mode, bidirectional = line.rstrip().split("|")
        minutes = int(minutes)
        links[source].append((target, minutes))
        degree[source] += 1
        # Keep the offline solver identical to RailGraph: bidirectional rail
        # edges are traversable in both directions.
        if bidirectional == "1":
            links[target].append((source, minutes))
            degree[target] += 1
    return stations, links, degree


def reachable(origin, links):
    best = {origin: 0}
    queue = [(0, origin)]
    while queue:
        minutes, station = heapq.heappop(queue)
        if best.get(station) != minutes or minutes > MAX_MINUTES:
            continue
        for target, edge_minutes in links.get(station, ()):
            candidate = minutes + edge_minutes + (0 if station == origin else INTERCHANGE)
            if candidate < best.get(target, 10**9):
                best[target] = candidate
                heapq.heappush(queue, (candidate, target))
    return best


def circle(lon, lat, km):
    # Build the buffer in a local, latitude-corrected equirectangular frame.
    # A constant longitude scale (the old implementation) stretched circles
    # north/south and made the contours look radial and detached from the map.
    cos_lat = max(0.55, math.cos(math.radians(lat)))
    local = Point(lon * cos_lat, lat).buffer(km / LAT_KM, resolution=16)
    # Scale around the global origin so the local point (lon*cos(lat), lat)
    # maps back to the original geographic coordinate (lon, lat).
    return scale(local, xfact=1.0 / cos_lat, yfact=1.0, origin=(0.0, 0.0))


def compute(origin, stations, links, hub_ids):
    times = reachable(origin, links)
    origin_point = Point(stations[origin][1], stations[origin][2])
    geometry = circle(stations[origin][1], stations[origin][2], 3.0)
    features = []
    for hour in range(1, 13):
        # Matches ChronoTrains: expand the prior envelope, then union the
        # station buffers that enter this hour band.
        # ChronoTrains' hourly frontier includes a small transfer/walking
        # expansion. Keep it in latitude units; station buffers below carry
        # the latitude-corrected longitude scale.
        geometry = geometry.buffer(9.0 / LAT_KM, resolution=16)
        pieces = [geometry]
        lower = (hour - 1) * 60
        upper = hour * 60
        for station_id, minutes in times.items():
            if not lower < minutes <= upper:
                continue
            _, lon, lat = stations[station_id]
            pieces.append(circle(lon, lat, max(upper - minutes, INTERCHANGE) * SPEED_KM_PER_MINUTE))
        geometry = unary_union(pieces).simplify(0.02, preserve_topology=True)
        # Keep the main reachable regions, including disconnected countries
        # reached through ferries/tunnels, but omit tiny single-station islands
        # that turn the contour layer into hundreds of polygon sprites. The
        # threshold is ~60 km² at European latitudes and preserves the Paris
        # component in the London–Paris example.
        if geometry.geom_type == "MultiPolygon":
            hub_points = [Point(stations[hub_id][1], stations[hub_id][2]) for hub_id in hub_ids if hub_id in stations and hub_id in times and times[hub_id] <= upper]
            meaningful = [part for part in geometry.geoms if part.area >= 0.015 or any(part.contains(point) for point in hub_points)]
            if meaningful:
                geometry = unary_union(meaningful)
        features.append({"type": "Feature", "properties": {"hour": hour}, "geometry": mapping(geometry)})
    return {"type": "FeatureCollection", "features": features}


def main():
    stations, links, degree = read_graph()
    selected = [station_id for station_id in stations if degree[station_id] >= 50]
    # Add one best-connected station for each named major city. This avoids
    # bundling every suburban stop whose name happens to mention “London” while
    # still covering cities that do not have a high-degree national hub.
    for city in HINTS:
        candidates = [station_id for station_id, (name, *_coords) in stations.items() if name.casefold().split(" ", 1)[0] == city]
        selected.extend(sorted(candidates, key=lambda station_id: degree[station_id], reverse=True)[:5])
    selected = sorted(set(selected))
    OUT.mkdir(parents=True, exist_ok=True)
    manifest = []
    print(f"precomputing {len(selected)} major origins")
    for index, station_id in enumerate(selected, 1):
        target = OUT / f"{station_id}.json"
        if not target.exists():
            target.write_text(json.dumps(compute(station_id, stations, links, selected), separators=(",", ":")), encoding="utf-8")
        manifest.append(station_id)
        if index % 10 == 0:
            print(f"{index}/{len(selected)}")
    (OUT / "index.json").write_text(json.dumps(manifest, separators=(",", ":")), encoding="utf-8")
    print(f"wrote {len(manifest)} origins to {OUT}")


if __name__ == "__main__":
    main()
