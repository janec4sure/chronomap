#!/usr/bin/env python3
"""Compile approved local GTFS Schedule archives into ChronoMap's offline graph.

Feed archives are deliberately not downloaded by this script. Each source must be
reviewed for redistribution rights and recorded in tools/feeds.json first.
"""

from __future__ import annotations

import csv
import datetime as dt
import hashlib
import io
import json
import math
import re
import sqlite3
import struct
import sys
import tempfile
import zipfile
from collections import defaultdict
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
MANIFEST = ROOT / "tools" / "feeds.json"
OUTPUT = ROOT / "composeApp/src/commonMain/composeResources/files"
ALLOWED_LICENSES = {
    "CC0-1.0", "CC-BY-1.0", "CC-BY-4.0", "CC-BY-SA-4.0", "CC-BY-SA-3.0", "ODbL-1.0",
    # The UK national rail feed is redistributed by gb-transit under the
    # upstream RSP/DfT/National Rail terms documented in its manifest.
    "RSP-DATA-LICENCE+OGL-3.0",
    "AT-MOBILITAETSVERBUENDE-TERMS",
    "CH-OPENTRANSPORTDATA-TERMS",
    "BUSONE-TERMS",
    "ENTUR-TERMS",
    "REJSEPLANEN-TERMS",
    "SRBIJAVOZ-TERMS",
    "OGL-ROU-1.0",
}


def clean(value: str) -> str:
    return (value or "").replace("|", " ").replace("\r", " ").replace("\n", " ").strip()


def seconds(value: str) -> int:
    parts = value.strip().split(":")
    if len(parts) != 3:
        raise ValueError(f"invalid GTFS time: {value!r}")
    return int(parts[0]) * 3600 + int(parts[1]) * 60 + int(parts[2])


def normalized_name(value: str) -> str:
    return re.sub(r"[^a-z0-9]+", " ", value.casefold()).strip()


def distance_km(a: tuple[float, float], b: tuple[float, float]) -> float:
    lat1, lon1 = map(math.radians, (a[0], a[1]))
    lat2, lon2 = map(math.radians, (b[0], b[1]))
    dlat, dlon = lat2 - lat1, lon2 - lon1
    h = math.sin(dlat / 2) ** 2 + math.cos(lat1) * math.cos(lat2) * math.sin(dlon / 2) ** 2
    return 6371 * 2 * math.asin(min(1, math.sqrt(h)))


def route_mode(route_type: str) -> str | None:
    try:
        kind = int(route_type)
    except ValueError:
        return None
    if kind in (0, 1, 2, 5, 6, 7, 12) or 100 <= kind <= 103 or 105 <= kind <= 109 or kind in (116, 117) or 400 <= kind <= 405 or 900 <= kind <= 906:
        return "rail"
    if kind in (3, 11, 800) or 200 <= kind <= 204 or 700 <= kind <= 715:
        return "bus"
    if kind in (4, 1000, 1200):
        return "ferry"
    if 1300 <= kind <= 1307 or kind == 1400:
        return "cable"
    return None  # Exclude air, taxi, rental, and unknown modes.


class StationIndex:
    def __init__(self) -> None:
        self.rows: list[dict[str, object]] = []
        self.by_name: dict[str, list[int]] = defaultdict(list)

    def add(self, name: str, country: str, lat: float, lon: float) -> str:
        name = clean(name) or "Unnamed stop"
        normalized = normalized_name(name)
        coordinate = (lat, lon)
        for idx in self.by_name[normalized]:
            row = self.rows[idx]
            if distance_km(coordinate, (float(row["lat"]), float(row["lon"]))) < 1.0:
                if row["country"] == "Europe" and country:
                    row["country"] = country
                return str(row["id"])
        digest = hashlib.sha1(f"{normalized}|{lat:.4f}|{lon:.4f}".encode()).hexdigest()[:10]
        station_id = f"s_{digest}"
        idx = len(self.rows)
        self.rows.append({"id": station_id, "name": name, "country": country or "Europe", "lon": lon, "lat": lat})
        self.by_name[normalized].append(idx)
        return station_id


def read_csv(zf: zipfile.ZipFile, name: str):
    member = next((item for item in zf.namelist() if item.lower().endswith("/" + name.lower()) or item.lower() == name.lower()), None)
    if member is None:
        return []
    with zf.open(member) as raw:
        stream = io.TextIOWrapper(raw, encoding="utf-8-sig", newline="")
        yield from csv.DictReader(stream)


def date_key(value: str) -> dt.date:
    return dt.datetime.strptime(value, "%Y%m%d").date()


def active_services(zf: zipfile.ZipFile, start_value: str, end_value: str) -> set[str] | None:
    start, end = dt.date.fromisoformat(start_value), dt.date.fromisoformat(end_value)
    if end < start:
        raise ValueError(f"invalid feed validity range: {start_value} to {end_value}")
    calendars = {row["service_id"]: row for row in read_csv(zf, "calendar.txt")}
    exceptions: dict[str, dict[dt.date, int]] = defaultdict(dict)
    for row in read_csv(zf, "calendar_dates.txt"):
        service_id = clean(row.get("service_id", ""))
        try:
            date = date_key(row.get("date", ""))
        except ValueError:
            continue
        if start <= date <= end:
            exceptions[service_id][date] = int(row.get("exception_type", "0"))

    active: set[str] = set()
    day = start
    while day <= end:
        weekday = ("monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday")[day.weekday()]
        for service_id, row in calendars.items():
            try:
                in_range = date_key(row["start_date"]) <= day <= date_key(row["end_date"])
            except (ValueError, KeyError):
                in_range = False
            if in_range and row.get(weekday) == "1" and exceptions.get(service_id, {}).get(day) != 2:
                active.add(service_id)
        day += dt.timedelta(days=1)
    active.update(service_id for service_id, values in exceptions.items() if 1 in values.values())
    if not calendars and not exceptions:
        return None
    return active


def process_feed(feed: dict, station_index: StationIndex, edge_minutes: dict, bundle_modes: set[str]) -> tuple[int, int]:
    archive_path = (ROOT / feed["path"]).resolve()
    if not archive_path.is_file():
        raise FileNotFoundError(f"{feed['provider']}: GTFS archive not found: {archive_path}")
    country = clean(feed.get("country", "Europe"))
    with zipfile.ZipFile(archive_path) as zf:
        stop_rows = list(read_csv(zf, "stops.txt"))
        if not stop_rows:
            raise ValueError(f"{feed['provider']}: GTFS archive has no stops.txt rows")

        row_by_stop = {clean(row.get("stop_id", "")): row for row in stop_rows if clean(row.get("stop_id", ""))}
        stops: dict[str, str] = {}
        coordinates: dict[str, tuple[str, float, float]] = {}
        for row in stop_rows:
            stop_id = clean(row.get("stop_id", ""))
            if not stop_id:
                continue
            try:
                lat, lon = float(row.get("stop_lat", "")), float(row.get("stop_lon", ""))
            except ValueError:
                continue
            if not (-90 <= lat <= 90 and -180 <= lon <= 180) or (lat == 0 and lon == 0):
                continue
            coordinates[stop_id] = (clean(row.get("stop_name", "")), lat, lon)
        root_by_stop: dict[str, str] = {}
        for stop_id in coordinates:
            root, seen = stop_id, set()
            while root not in seen:
                seen.add(root)
                parent = clean(row_by_stop[root].get("parent_station", ""))
                if not parent or parent not in coordinates:
                    break
                root = parent
            root_by_stop[stop_id] = root
        for stop_id, root in root_by_stop.items():
            if root not in stops:
                name, lat, lon = coordinates[root]
                stops[root] = station_index.add(name, country, lat, lon)
            stops[stop_id] = stops[root]

        valid_services = active_services(zf, feed["valid_from"], feed["valid_to"])
        routes = {clean(row.get("route_id", "")): route_mode(clean(row.get("route_type", ""))) for row in read_csv(zf, "routes.txt")}
        trip_modes = {
            clean(row.get("trip_id", "")): routes.get(clean(row.get("route_id", "")))
            for row in read_csv(zf, "trips.txt")
            if (valid_services is None or clean(row.get("service_id", "")) in valid_services)
            and routes.get(clean(row.get("route_id", ""))) in bundle_modes
        }
        edge_count = 0
        # Stage stop_times in a temporary indexed database so a continent-scale
        # feed does not require holding every schedule row in Python memory.
        with tempfile.TemporaryDirectory(prefix="chronomap-gtfs-") as temporary:
            database = sqlite3.connect(str(Path(temporary) / "stop_times.sqlite"))
            database.execute("CREATE TABLE stop_times (trip_id TEXT, sequence INTEGER, stop_id TEXT, arrival TEXT, departure TEXT)")
            pending = []
            for row in read_csv(zf, "stop_times.txt"):
                trip_id = clean(row.get("trip_id", ""))
                if trip_id not in trip_modes or not trip_modes[trip_id]:
                    continue
                try:
                    sequence = int(row.get("stop_sequence", "0") or 0)
                except ValueError:
                    continue
                pending.append((trip_id, sequence, clean(row.get("stop_id", "")), clean(row.get("arrival_time", "")), clean(row.get("departure_time", ""))))
                if len(pending) >= 20000:
                    database.executemany("INSERT INTO stop_times VALUES (?, ?, ?, ?, ?)", pending)
                    pending.clear()
            if pending:
                database.executemany("INSERT INTO stop_times VALUES (?, ?, ?, ?, ?)", pending)
            database.commit()
            database.execute("CREATE INDEX stop_times_trip_sequence ON stop_times (trip_id, sequence)")
            previous_trip, previous = None, None
            cursor = database.execute("SELECT trip_id, stop_id, arrival, departure FROM stop_times ORDER BY trip_id, sequence")
            for trip_id, stop_id, arrival_text, departure_text in cursor:
                if trip_id != previous_trip:
                    previous_trip, previous = trip_id, None
                current = (stop_id, arrival_text, departure_text)
                if previous:
                    a = stops.get(previous[0])
                    b = stops.get(current[0])
                    if a and b and a != b:
                        try:
                            departure = seconds(previous[2] or previous[1])
                            arrival = seconds(current[1] or current[2])
                        except ValueError:
                            previous = current
                            continue
                        duration = arrival - departure
                        if 1 <= duration <= 12 * 3600:
                            mode = trip_modes[trip_id]
                            night = departure >= 20 * 3600 or departure < 6 * 3600
                            key = (a, b, mode, night)
                            old = edge_minutes.get(key)
                            edge_minutes[key] = min(duration, old) if old is not None else duration
                            edge_count += 1
                previous = current
            database.close()
        return len(stops), edge_count


def main() -> int:
    config = json.loads(MANIFEST.read_text(encoding="utf-8"))
    feeds = config.get("feeds", [])
    if not feeds:
        print("No approved feeds configured. Add licensed GTFS archives and their metadata to tools/feeds.json.", file=sys.stderr)
        return 2
    station_index, edge_minutes = StationIndex(), {}
    bundle_modes = set(config.get("bundle_modes", ["rail", "ferry", "cable"]))
    used_feeds = []
    for feed in feeds:
        for field in ("provider", "path", "source_url", "license", "redistribution", "valid_from", "valid_to"):
            if not feed.get(field):
                raise ValueError(f"feed record is missing required field: {field}")
        if feed["license"] not in ALLOWED_LICENSES:
            raise ValueError(f"{feed['provider']}: license {feed['license']} is not approved by this generator")
        if feed["redistribution"] is not True:
            raise ValueError(f"{feed['provider']}: redistribution must be explicitly true")
        stops, segments = process_feed(feed, station_index, edge_minutes, bundle_modes)
        used_feeds.append((feed, stops, segments))
        print(f"{feed['provider']}: read {stops} stops and {segments} scheduled segments")

    # The mobile bundle follows Chronotrains' rail-first use case. Keeping the
    # long-distance rail network plus ferries and cable transit avoids loading
    # hundreds of thousands of urban bus stops into a phone's heap. The source
    # archives remain available for producing separate regional bus bundles.
    edge_minutes = {key: value for key, value in edge_minutes.items() if key[2] in bundle_modes}

    used_station_ids = {endpoint for a, b, _, _ in edge_minutes for endpoint in (a, b)}
    station_index.rows = [row for row in station_index.rows if row["id"] in used_station_ids]

    # Timetable feeds use different IDs for the same interchange and often do
    # not model the short urban transfer between operators. Add a sparse,
    # bidirectional walking transfer graph only after unused raw stops have
    # been discarded. Each stop gets at most three nearby partners within 5 km.
    transfer_grid: dict[tuple[int, int], list[dict[str, object]]] = defaultdict(list)
    for station in station_index.rows:
        lat, lon = float(station["lat"]), float(station["lon"])
        transfer_grid[(int(lat * 20), int(lon * 20))].append(station)
    for station in station_index.rows:
        lat, lon = float(station["lat"]), float(station["lon"])
        candidates: list[tuple[float, dict[str, object]]] = []
        gx, gy = int(lat * 20), int(lon * 20)
        for dx in range(-2, 3):
            for dy in range(-2, 3):
                for other in transfer_grid.get((gx + dx, gy + dy), []):
                    if other["id"] == station["id"]: continue
                    distance = distance_km((lat, lon), (float(other["lat"]), float(other["lon"])))
                    if 0.02 <= distance <= 5.0: candidates.append((distance, other))
        for distance, other in sorted(candidates, key=lambda item: item[0])[:3]:
            minutes = max(5, min(30, round(distance * 12)))
            a, b = str(station["id"]), str(other["id"])
            edge_minutes[(a, b, "rail", False)] = min(minutes * 60, edge_minutes.get((a, b, "rail", False), 10**9))
            edge_minutes[(b, a, "rail", False)] = min(minutes * 60, edge_minutes.get((b, a, "rail", False), 10**9))
    used_station_ids = {endpoint for a, b, _, _ in edge_minutes for endpoint in (a, b)}
    station_index.rows = [row for row in station_index.rows if row["id"] in used_station_ids]

    OUTPUT.mkdir(parents=True, exist_ok=True)
    with (OUTPUT / "stations.csv").open("w", encoding="utf-8", newline="") as file:
        file.write("# id|name|country|longitude|latitude\n")
        for station in station_index.rows:
            file.write("|".join((str(station["id"]), str(station["name"]), str(station["country"]), f"{station['lon']:.6f}", f"{station['lat']:.6f}")) + "\n")
    with (OUTPUT / "rail_edges.csv").open("w", encoding="utf-8", newline="") as file:
        file.write("# from|to|minimum scheduled minutes|night service|mode|bidirectional\n")
        for (a, b, mode, night), duration in sorted(edge_minutes.items()):
            file.write(f"{a}|{b}|{max(1, round(duration / 60))}|{1 if night else 0}|{mode}|0\n")

    # Compact indexed resources are what the mobile app reads at startup. The
    # CSV files remain human-readable attribution/debug artifacts, while these
    # binaries avoid repeated split()/toInt()/string allocation for 190k edges.
    station_rows = station_index.rows
    station_number = {str(row["id"]): index for index, row in enumerate(station_rows)}

    def write_string(stream, value: object) -> None:
        encoded = str(value).encode("utf-8")
        if len(encoded) > 65535:
            raise ValueError("station text exceeds binary string limit")
        stream.write(struct.pack("<H", len(encoded)))
        stream.write(encoded)

    with (OUTPUT / "stations.bin").open("wb") as file:
        file.write(b"CMST1\0")
        file.write(struct.pack("<I", len(station_rows)))
        for station in station_rows:
            write_string(file, station["id"])
            write_string(file, station["name"])
            write_string(file, station["country"])
            file.write(struct.pack("<ff", float(station["lon"]), float(station["lat"])))

    mode_number = {"rail": 0, "ferry": 1, "cable": 2, "bus": 3}
    sorted_edges = sorted(edge_minutes.items())
    with (OUTPUT / "edges.bin").open("wb") as file:
        file.write(b"CMEG1\0")
        file.write(struct.pack("<I", len(sorted_edges)))
        for (source, target, mode, night), duration in sorted_edges:
            file.write(struct.pack(
                "<IIHBBB",
                station_number[source], station_number[target],
                min(65535, max(1, round(duration / 60))),
                1 if night else 0, mode_number.get(mode, 0), 0,
            ))
    credits = [
        "# Bundled timetable graph at a glance",
        "",
        f"Snapshot date: {config.get('snapshot_date', 'not recorded')}",
        f"Bundled modes: {', '.join(sorted(bundle_modes))}",
        "",
        "Sources and redistribution terms:",
    ]
    for feed, stops, segments in used_feeds:
        attribution = feed.get("attribution", "")
        suffix = f"; {attribution}" if attribution else ""
        credits.append(f"- {feed['provider']} — [{feed['source_url']}]({feed['source_url']}), {feed['license']}, valid {feed['valid_from']} to {feed['valid_to']}; imported {stops} stops and {segments} segments{suffix}.")
    (OUTPUT / "DATA_SOURCES.md").write_text("\n".join(credits) + "\n", encoding="utf-8")
    print(f"Wrote {len(station_index.rows)} stations and {len(edge_minutes)} deduplicated graph edges to {OUTPUT}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
