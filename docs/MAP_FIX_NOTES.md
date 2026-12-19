# Android map fixes

## A. Opening and leaving the map

Home already targeted the three list routes. Inspection found no automatic click or navigation event. The previous full-map route could be restored by Navigation while its process-global marker snapshot was empty. The new full-screen map opens from two explicit click handlers using transient Compose state. Back dismisses it in place and recreation starts on the list. The independent layout issue that could make the list look like a full-screen map is covered below.
