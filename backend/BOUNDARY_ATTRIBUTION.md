# Myanmar location boundary attribution

The location-sharing restriction uses the geoBoundaries Open Myanmar ADM0 boundary,
identified by geoBoundaries as:

- Country: Myanmar (MMR)
- Boundary ID: MMR-ADM0-35516675
- Source: OpenStreetMap relation 50371
- Represented year: 2021
- geoBoundaries build date: 2026-11-02
- Boundary license reported by geoBoundaries: Creative Commons Attribution-ShareAlike 2.0

The backend downloads the simplified GeoJSON from the immutable geoBoundaries snapshot
and checks that the feature's standardized `shapeGroup` is `MMR` before caching it.
If the boundary cannot be downloaded or verified, location sharing fails closed.

Source metadata: https://www.geoboundaries.org/api/current/gbOpen/MMR/ADM0/
GeoBoundaries API documentation: https://www.geoboundaries.org/api
OpenStreetMap copyright: https://www.openstreetmap.org/copyright

This polygon is an operational geofence for the app, not a legal determination of
international borders. Attribution and the source license must be retained when
redistributing the boundary or derived data.
