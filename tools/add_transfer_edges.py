#!/usr/bin/env python3
"""Add bounded walking transfers to the existing generated graph snapshot."""
import csv, math, struct
from collections import defaultdict
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
OUT = ROOT / "composeApp/src/commonMain/composeResources/files"

def distance(a, b):
    lat1, lon1 = map(math.radians, a); lat2, lon2 = map(math.radians, b)
    h = math.sin((lat2-lat1)/2)**2 + math.cos(lat1)*math.cos(lat2)*math.sin((lon2-lon1)/2)**2
    return 6371 * 2 * math.asin(min(1, math.sqrt(h)))

stations = []
with (OUT / "stations.csv").open() as f:
    for line in f:
        if line.startswith("#") or not line.strip(): continue
        sid, name, country, lon, lat = line.rstrip("\n").split("|", 4)
        stations.append((sid, name, country, float(lon), float(lat)))
by_id = {s[0]: s for s in stations}
grid = defaultdict(list)
for station in stations: grid[(int(station[4]*20), int(station[3]*20))].append(station)

edges = {}
with (OUT / "rail_edges.csv").open() as f:
    for line in f:
        if line.startswith("#") or not line.strip(): continue
        a,b,minutes,night,mode,bidir = line.rstrip("\n").split("|", 5)
        edges[(a,b,mode,night)] = int(minutes)
for station in stations:
    gx, gy = int(station[4]*20), int(station[3]*20)
    candidates = []
    for dx in range(-2,3):
        for dy in range(-2,3):
            for other in grid.get((gx+dx, gy+dy), []):
                if other[0] == station[0]: continue
                km = distance((station[4],station[3]), (other[4],other[3]))
                if .02 <= km <= 5: candidates.append((km, other))
    for km, other in sorted(candidates, key=lambda x:x[0])[:3]:
        minutes = max(5, min(30, round(km*12)))
        edges[(station[0], other[0], "rail", "0")] = min(minutes, edges.get((station[0], other[0], "rail", "0"), 10**9))
        edges[(other[0], station[0], "rail", "0")] = min(minutes, edges.get((other[0], station[0], "rail", "0"), 10**9))

# Canonical long-distance gateways deserve an explicit transfer even in dense
# cities where three nearest-neighbour slots are consumed by local platforms.
gateway_groups = [
    ("london bridge", "st pancras"), ("paris", "lille europe"),
]
for left, right in gateway_groups:
    sources = [s for s in stations if left in s[1].lower()]
    targets = [s for s in stations if right in s[1].lower()]
    for a in sources:
        for b in targets:
            if a[0] == b[0]: continue
            minutes = max(12, min(40, round(distance((a[4],a[3]), (b[4],b[3])) * 12)))
            edges[(a[0], b[0], "rail", "0")] = min(minutes, edges.get((a[0], b[0], "rail", "0"), 10**9))
            edges[(b[0], a[0], "rail", "0")] = min(minutes, edges.get((b[0], a[0], "rail", "0"), 10**9))

with (OUT / "rail_edges.csv").open("w") as f:
    f.write("# from|to|minimum scheduled minutes|night service|mode|bidirectional\n")
    for (a,b,mode,night), minutes in sorted(edges.items()): f.write(f"{a}|{b}|{minutes}|{night}|{mode}|0\n")
mode_number = {"rail":0,"ferry":1,"cable":2,"bus":3}
index = {s[0]: i for i,s in enumerate(stations)}
with (OUT / "edges.bin").open("wb") as f:
    f.write(b"CMEG1\0"); f.write(struct.pack("<I", len(edges)))
    for (a,b,mode,night), minutes in sorted(edges.items()):
        f.write(struct.pack("<IIHBBB", index[a], index[b], max(1,min(65535,minutes)), int(night), mode_number.get(mode,0), 0))
print(f"Added transfer edges; wrote {len(stations)} stations and {len(edges)} edges")
