# Android map fixes

## A. Opening and leaving the map

Home already targeted the three list routes. Inspection found no automatic click or navigation event. The previous full-map route could be restored by Navigation while its process-global marker snapshot was empty. The new full-screen map opens from two explicit click handlers using transient Compose state. Back dismisses it in place and recreation starts on the list. The independent layout issue that could make the list look like a full-screen map is covered below.

## B. Blank tiles and markers

The renderer is Leaflet 1.9.4 in a WebView. The APK previously required an external CDN for its stylesheet, JavaScript and default marker images. The failure handler lived in the same page and list layouts could obscure its message. Leaflet and its license now ship in the APK. Only tile images use the network. A bounded loading indicator, tile callbacks, a timeout and an in-card retry cover missing tiles or startup failure. Marker shapes and numbers render locally. Emulator WebView inspection reproduced the blank card even after a successful OpenStreetMap tile response. The Leaflet container measured 379 × 0 CSS pixels inside a 379 × 827 viewport. Anchoring the map directly to all four viewport edges gives the tiles and pins a visible surface. The exact conditions on the reporting phone remain unverified.

## C. Map placement

A full-width square reserved space before the weighted list was measured. Detail screens also put that square inside scrolling content. All list and detail screens now give the map a fixed share of the body beside the scrolling information. The scaffold supplies system insets. Search temporarily uses the map area while the keyboard is visible. A bordered card replaces the heading and text expand button.

## D. Error above a loaded or empty list

Allocation summaries and Dispatch Point used separate HTTP requests, but the UI displayed both failures in the list. The API also treated an unconfigured Dispatch Point as a missing resource. It now returns HTTP 204. The client accepts the older explicit missing-point problem as a setup state and scopes an unknown endpoint failure to the map. List and map retries are independent. The allocation and store page responses already carry marker coordinates, so no additional map collection endpoint is needed.

## E. List summaries and Home

Allocation list queries originally omitted executive names and item totals. The API now enriches the current page with both, and includes stop phone numbers for map selections. Store and allocation cards show their available summaries. Home uses permission-filtered tiles, a Dispatch Point status and diagnostics under Profile → Support. Pagination reports the range and total.

## Verification

- Baseline and updated APKs ran on an Android 37 emulator with synthetic map records. The baseline opened the list and showed the oversized blank map. The updated build renders live OpenStreetMap tiles, the Dispatch Point pin and the store pin.
- All 51 backend tests and all 10 Android unit tests passed. The four Compose navigation, state restoration, layout and error-scoping tests passed on 1080 × 2340 and 720 × 1280 emulator configurations. The small-screen capture uses dark theme and 130% font scaling.
- Emulator screenshots for comparison. [Before, Stores](map-verification/before-stores.png) · [Before, Allocations](map-verification/before-allocations.png) · [Stores preview](map-verification/after-stores.png) · [Expanded map](map-verification/after-expanded.png) · [Small-screen dark preview](map-verification/after-stores-small-dark.png)
- Physical-device verification remains open. The APK is configured for the existing VPS address. The server changes were tested against local PostgreSQL and remain to be deployed to the VPS.
