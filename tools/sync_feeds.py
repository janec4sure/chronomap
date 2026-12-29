#!/usr/bin/env python3
"""Download the GTFS archives approved in tools/feeds.json.

Archives are kept outside git (data/feeds is ignored). Review the source
manifest and its redistribution field before adding a new feed to the app.
"""

from __future__ import annotations

import argparse
import json
import sys
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
MANIFEST = ROOT / "tools" / "feeds.json"


def download(url: str, destination: Path, force: bool) -> None:
    if destination.exists() and not force:
        print(f"skip {destination} (already exists; use --force to refresh)")
        return
    destination.parent.mkdir(parents=True, exist_ok=True)
    temporary = destination.with_suffix(destination.suffix + ".part")
    request = urllib.request.Request(
        url,
        headers={"User-Agent": "ChronoMap-feed-sync/1.0 (+https://github.com/janec4sure/chronomap)"},
    )
    print(f"download {url} -> {destination}")
    try:
        with urllib.request.urlopen(request, timeout=180) as response, temporary.open("wb") as output:
            while chunk := response.read(1024 * 1024):
                output.write(chunk)
        temporary.replace(destination)
    finally:
        temporary.unlink(missing_ok=True)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--country", action="append", help="only sync this country (repeatable)")
    parser.add_argument("--provider", action="append", help="only sync providers containing this text")
    parser.add_argument("--force", action="store_true", help="replace existing archives")
    args = parser.parse_args()

    config = json.loads(MANIFEST.read_text(encoding="utf-8"))
    countries = {value.casefold() for value in args.country or []}
    providers = [value.casefold() for value in args.provider or []]
    selected = []
    for feed in config.get("feeds", []):
        country = str(feed.get("country", "")).casefold()
        provider = str(feed.get("provider", "")).casefold()
        if countries and country not in countries:
            continue
        if providers and not any(value in provider for value in providers):
            continue
        if not feed.get("redistribution"):
            raise ValueError(f"refusing non-redistributable feed: {feed.get('provider')}")
        selected.append(feed)

    if not selected:
        print("No feeds matched the requested filters.", file=sys.stderr)
        return 2
    for feed in selected:
        download(str(feed["source_url"]), ROOT / str(feed["path"]), args.force)
    print(f"Synced {len(selected)} feed archive(s). Run python3 tools/build_time_graph.py next.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
