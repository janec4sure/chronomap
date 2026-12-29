# Travel-time isochron visualization

Replace the current density-based station heatmap with a true travel-time
surface. The map should show smooth, readable bands and hourly isochron lines
whose geometry and colors are derived from the same travel-time field.

## In scope

- Keep MapLibre for the interactive basemap, camera, pan, and zoom behavior.
- Build a bounded regular grid from the reachable station results. Each cell
  stores the minimum reachable travel time for that location, using nearby
  stations and the existing route results.
- Generate filled isochron bands and hourly boundary lines from the grid with a
  marching-squares implementation in shared Kotlin code.
- Render the generated GeoJSON as MapLibre fill and line layers. Remove the
  native point-density heatmap layer from the primary map.
- Apply one shared travel-time color ramp to both bands and lines, clipped to
  the slider's selected cutoff hour.
- Keep the rendering budget bounded so the device processes a fixed grid rather
  than one visual element per station.
- Validate every visual and gesture change on the Android emulator, following
  the repository procedure in `README.md`.

## Proposed design

```text
reachable stations + minutes
          |
          v
bounded regular scalar grid (minimum minutes per cell)
          |
          v
marching squares at 60, 120, 180 ... cutoff minutes
          |
          v
GeoJSON isochrone bands + boundary lines
          |
          v
MapLibre fill/line layers over the basemap
```

The first implementation will use a fixed grid resolution chosen to balance
continental detail and mobile cost. Cells with no reachable station influence
remain undefined so the surface does not invent connectivity across large
gaps. The grid will be recomputed only when the origin, reachable results, or
cutoff changes, never during camera gestures.

## Decisions

- The travel-time field, rather than point density, is the source of truth for
  colors and contours.
- The current MapLibre basemap and native camera remain in place.
- The algorithm lives in `commonMain` so Android and iOS receive identical
  geometry and color semantics.
- The slider cutoff controls both the generated bands and visible hourly lines.

## Implementation steps

1. Add a shared grid builder that projects station coordinates into a bounded
   lon/lat grid and writes minimum minutes per cell. Verify it with unit tests
   for origin, empty cells, and stations on cell boundaries.
2. Add shared marching-squares geometry generation for hourly thresholds. Verify
   closed bands, line continuity, cutoff filtering, and dateline-safe bounds.
3. Replace the MapLibre heatmap source/layer with the generated band and line
   GeoJSON, keeping the origin marker and basemap unchanged.
4. Tune opacity, line width, resolution, and recomputation so map gestures stay
   responsive on the emulator.
5. Test Berlin, Paris, and London at several slider cutoffs, capture emulator
   screenshots, and publish a new APK only after the visual checks pass.

## Acceptance criteria

- No station-circle or density heatmap layer is used for the primary
  visualization.
- A 1-hour boundary encloses locations whose grid travel time is at most one
  hour; later boundaries expand according to the same scalar field.
- Filled bands and boundary lines use the same hour-to-color mapping.
- No bands or lines beyond the selected cutoff are visible.
- The basemap remains readable through the overlay and remains pannable with a
  single finger.
- Emulator screenshots show the live basemap, correct overlays, edge-to-edge
  controls, and no ANR during route calculation or camera gestures.

## Resolved implementation choice

- The grid is 180×108. Emulator validation showed that 128×84 produced overly
  angular boundaries, while the larger grid remained responsive during a
  single-finger pan.

## Research notes

MapLibre's native heatmap colors `heatmap-density`, so it cannot directly make a
color mean “three hours of travel.” Turf's `isolines` accepts a regular grid of
points with z-values, and D3's contour module uses marching squares over a
rectangular numeric grid. Those algorithms support the proposed scalar-field
approach, but a shared Kotlin implementation avoids a JavaScript/WebView
dependency in the KMP app.

- [MapLibre layer specification](https://maplibre.org/maplibre-style-spec/layers/)
- [Turf isolines](https://turfjs.org/docs/api/isolines)
- [D3 contour](https://github.com/d3/d3/blob/main/docs/d3-contour.md)
- [MapLibre Compose](https://maplibre.org/maplibre-compose/)
