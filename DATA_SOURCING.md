# Europe timetable data sourcing

## Recommended source strategy

There is no single, complete, Europe-wide timetable archive with a blanket redistribution license. Build the bundled graph from the underlying national and operator feeds, and record the exact feed URL, snapshot date, license, attribution, and coverage in the app's generated `DATA_SOURCES.md`.

Use the [European transport feeds registry](https://github.com/public-transport/european-transport-feeds/blob/main/feeds.toml) as the starting index. The registry is public-domain metadata, but each downloaded feed keeps the terms of its own publisher.

The current compiler is designed for GTFS ZIP files. The first bundle should use feeds with an explicit, permissive license:

| Area | Feed | License shown by registry | Notes |
|---|---|---|---|
| Germany | [DELFI](https://scraped.data.public-transport.earth/de/gtfs.zip) | CC-BY 4.0 | Registry says the mirror covers about 75% and has no official SLA; use the linked DELFI information page for attribution. |
| Finland | [Traficom / Matka](https://traffic.navici.com/tiedostot/gtfs.zip) | CC-BY 4.0 | National feed. |
| Ireland | [Transport for Ireland](https://www.transportforireland.ie/transitData/google_transit_combined.zip) | CC-BY 4.0 | National combined feed. |
| Netherlands | [NDW](http://gtfs.openov.nl/gtfs-rt/gtfs-openov-nl.zip) | CC0 | National feed listed by the registry. |
| Sweden | [Trafiklab](https://scraped.data.public-transport.earth/se/gtfs.zip) | CC0 1.0 | Registry notes the mirror does not have an official SLA. |
| FlixBus network | [FlixBus GTFS](https://gtfs.gis.flix.tech/) | ODbL 1.0 plus special terms, as published by [France's national transport data portal](https://transport.data.gouv.fr/datasets/flixbus-horaires-theoriques-du-reseau-europeen-1?locale=en) | Europe-wide coach and FlixTrain coverage; include ODbL attribution and check the portal's special terms before release. |
| Czechia | CZPTT | CC0 1.0 | National timetable snapshot from Transitous' public processed-feed directory. |
| Belgium | STIB, De Lijn, TEC | CC-BY 4.0 | Three operator feeds from Transitous' public manifests. |
| Poland | Polish national trains | CC-BY 4.0 | National train feed from Transitous' public manifest. |
| Spain | RENFE long-distance/AVE and Cercanías | CC-BY 4.0 | National rail feeds from Spain's transport data portal, listed in Transitous. |

These feeds are a legally auditable starting set, not complete European coverage. Add another country only after its feed page states a license compatible with redistribution and the license is recorded in `tools/feeds.json`.

The current bundled expansion also uses the Transitous manifests for GB National Rail (upstream RSP/DfT/National Rail terms, with attribution recorded in the generated resource), SNCF France (ODbL), Austria Railway Reference Data (publisher terms), opentransportdataswiss (publisher terms), Trenitalia (BusOne terms), Entur Norway (publisher terms), Rejseplanen Denmark (publisher terms), CFR Romania (OGL-ROU), Slovenian NAP (CC-BY-SA-4.0), Slovak ZSR (CC-BY-1.0), Srbijavoz, Montenegro Railways, HŽ Passenger Transport Croatia, Bulgarian State Railways, and Athens Metro. The compiler intentionally rejects unlicensed or ambiguous entries; Albania's current Transitous export is bus-only and several feeds for Hungary, Iceland, Malta, Liechtenstein, Bosnia and North Macedonia still need a suitable rail/static source before inclusion. This keeps the shipped database auditable while leaving a clear path to add those countries.

## Useful catalogs, not blanket data licenses

* [Mobility Database catalogs](https://github.com/MobilityData/mobility-database-catalogs) provide CC0 metadata and stable feed discovery. The individual feeds remain subject to each provider's terms.
* [Transitous](https://transitous.org/doc/) aggregates open GTFS/NeTEx sources and publishes processed files. Its documentation says the processed files can be downloaded, but the source-feed license and attribution still apply. Its [API policy](https://transitous.org/api/) is for open-source, non-commercial clients and is not a general commercial redistribution grant.
* [Chronotrains' source description](https://www.chronotrains.com/en/about) identifies Deutsche Bahn/Direct Bahn Guru data and states that its data is not licensed for redistribution. Do not scrape or ship that dataset without a written license.

## Build and release procedure

1. Pin each feed URL and download date in `tools/feeds.json`.
2. Download the ZIPs outside the mobile build and run `tools/build_time_graph.py`.
3. Preserve the generated attribution and license text in the app's bundled resources.
4. Ship the resulting graph only when every input feed has a recorded redistribution permission.
5. Refresh the graph as a new app data snapshot; timetable feeds are time-dependent and are not a one-time permanent dataset.

Feeds with missing or unclear license metadata (for example the registry's Switzerland, Denmark, Estonia, Lithuania, Luxembourg, and Portugal entries) should remain excluded until the publisher confirms redistribution terms.
