# Android map fixes

## A. Opening and leaving the map

Home already targeted the three list routes. Inspection found no automatic click or navigation event. The previous full-map route could be restored by Navigation while its process-global marker snapshot was empty. The new full-screen map opens from two explicit click handlers using transient Compose state. Back dismisses it in place and recreation starts on the list. The independent layout issue that could make the list look like a full-screen map is covered below.

## B. Blank tiles and markers

The renderer is Leaflet 1.9.4 in a WebView. The APK previously required an external CDN for its stylesheet, JavaScript and default marker images. The failure handler lived in the same page and list layouts could obscure its message. Leaflet and its license now ship in the APK. Only tile images use the network. A bounded loading indicator, tile callbacks, a timeout and an in-card retry cover missing tiles or startup failure. Marker shapes and numbers render locally. The exact network failure on the reporting phone could not be established from the screenshots.

## C. Map placement

A full-width square reserved space before the weighted list was measured. Detail screens also put that square inside scrolling content. All list and detail screens now give the map a fixed share of the body beside the scrolling information. The scaffold supplies system insets. Search temporarily uses the map area while the keyboard is visible. A bordered card replaces the heading and text expand button.

## D. Error above a loaded or empty list

Allocation summaries and Dispatch Point used separate HTTP requests, but the UI displayed both failures in the list. The API also treated an unconfigured Dispatch Point as a missing resource. It now returns HTTP 204. The client accepts the older explicit missing-point problem as a setup state and scopes an unknown endpoint failure to the map. List and map retries are independent. The allocation and store page responses already carry marker coordinates, so no additional map collection endpoint is needed.
