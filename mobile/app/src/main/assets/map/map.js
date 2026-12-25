let map, tiles, markers, data, selected;
const stores = new Map();
const isFacility = id => id === "factory" || id === "dispatch" || id.startsWith("dispatch:");
function fitAll() {
  if (data.rotatable) map.setBearing(0);
  const bounds = data.points.map(p => [p.lat, p.lon]);
  if (bounds.length === 1) map.setView(bounds[0], data.editablePin ? 18 : 15);
  else if (bounds.length > 1) {
    const size = map.getSize();
    const padding = Math.min(48, size.x / 4, size.y / 4);
    map.fitBounds(bounds, {padding: [padding, padding], maxZoom: 15});
  } else map.setView(data.center, 4);
}
function pinIcon(id, index) {
  const dispatch = isFacility(id);
  const editable = id === data.editablePin;
  const size = editable ? 40 : id === selected ? 32 : 24;
  return L.divIcon({className: "pin" + (dispatch ? " dispatch" : "") + (id === selected ? " selected" : "") +
      (editable ? " editable" : ""),
    html: editable ? "&#8982;" : id === "factory" ? "F" : dispatch ? "&#8962;" : data.numbered ? String(index) : "&#9679;",
    iconSize: [size, size], iconAnchor: [size / 2, size / 2]});
}
function selectPin(id) {
  selected = id;
  stores.forEach(({marker, index}, key) => marker.setIcon(pinIcon(key, index)));
  if (!data.interactive && stores.has(id)) map.panTo(stores.get(id).marker.getLatLng());
}
function render(next) {
  // The store form requests an explicit fit after a GPS capture. Repainting an
  // adjusted pin must leave the user's zoom and pan alone.
  const keepViewport = next.editablePin && data?.editablePin === next.editablePin;
  data = next;
  if (!map) {
    const active = data.interactive;
    map = L.map("map", {zoomControl: false, attributionControl: false, dragging: active,
      touchZoom: active, doubleClickZoom: active, scrollWheelZoom: active, boxZoom: active, keyboard: active,
      rotate: data.rotatable, touchRotate: data.rotatable, rotateControl: false}).setView(data.center, 4);
    tiles = L.tileLayer(data.tileUrl, {maxZoom: 19, referrerPolicy: "no-referrer"});
    let loaded = 0, failed = 0;
    tiles.on("loading", () => { loaded = 0; failed = 0; });
    tiles.on("tileload", () => { loaded++; MapEvents.tileState(true); });
    tiles.on("tileerror", () => { failed++; });
    tiles.on("load", () => { if (!loaded && failed) MapEvents.tileState(false); });
    map.on("click", e => MapEvents.background(e.latlng.lat, e.latlng.lng));
    markers = L.layerGroup().addTo(map);
    new ResizeObserver(() => {
      map.invalidateSize();
      if (!map.hasLayer(tiles)) showTiles();
    }).observe(document.getElementById("map"));
  }
  markers.clearLayers();
  stores.clear();
  let index = 0;
  data.points.forEach(p => {
    if (!isFacility(p.id)) index++;
    const draggable = p.id === data.editablePin && data.canMovePin;
    const marker = L.marker([p.lat, p.lon], {title: p.label, keyboard: data.interactive, draggable,
      icon: pinIcon(p.id, index)}).addTo(markers);
    marker.on("click", () => MapEvents.pin(p.id));
    if (draggable) marker.on("dragend", () => {
      const point = map.wrapLatLng(marker.getLatLng());
      if (point.lat === 0 && point.lng === 0) {
        marker.setLatLng([p.lat, p.lon]);
        return;
      }
      MapEvents.movePin(p.id, point.lat, point.lng);
    });
    stores.set(p.id, {marker, index});
  });
  if (data.line && data.points.length > 1)
    L.polyline(data.points.map(p => [p.lat, p.lon]), {color: "#265d3e", dashArray: "6,6", weight: 3}).addTo(markers);
  if (map.hasLayer(tiles)) { if (!keepViewport) fitAll(); }
  else showTiles();
}
function showTiles() {
  const size = map.getSize();
  if (size.x <= 0 || size.y <= 0) return;
  fitAll();
  tiles.addTo(map);
}
