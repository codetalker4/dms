# API summary

Base path: `/api/v1`. JSON uses camelCase. Protected routes take `Authorization: Bearer <accessToken>`. Errors use `ProblemDetails` (`application/problem+json` where supported). List routes accept `page` and `pageSize` and return `{ items, page, pageSize, totalCount }`.

| Area | Routes | Permission |
|---|---|---|
| Auth | `POST /auth/login`, `POST /auth/refresh` | Public |
| Auth | `POST /auth/logout`, `GET /auth/me` | Authenticated |
| Users | `POST /users`, `GET /users`, `PATCH /users/{id}/status`, `POST /users/{id}/reset-password` | `users.create`, `.read`, or `.update` |
| Stores | `POST /stores`, `GET /stores`, `GET /stores/{id}`, `PUT /stores/{id}`, `PATCH /stores/{id}/status` | `stores.create`, `.read`, or `.update` |
| Factory and Dispatch Points | `GET /dispatch-points`, `GET /dispatch-points/{id}`, `PUT /factory`, `POST /dispatch-points`, `PUT /dispatch-points/{id}`, `POST /dispatch-points/{id}/archive` | Allocation planners can read; `allocations.update` for changes |
| Products | `POST /products`, `GET /products`, `GET /products/{id}`, `PUT /products/{id}`, `POST /products/{id}/stock-adjustments`, `PATCH /products/{id}/status` | `products.create`, `.read`, or `.update` |
| Reports | `GET /reports/inventory-summary`, `GET /reports/products/{id}/quantity-history`, `GET /reports/products/{id}/price-history`, `GET /reports/products/{id}/export?type=quantity\|price&format=csv` | `reports.read` |
| Allocations | `POST /allocations`, `GET /allocations`, `GET /allocations/{id}`, `PUT /allocations/{id}`, `POST /allocations/{id}/assign`, `POST /allocations/{id}/cancel`, `GET /allocations/pricing-preview` | `allocations.create`, `.read`, or `.update` |
| My deliveries | `GET /me/allocations`, `GET /me/allocations/{id}` | `allocations.read_own`; filtered by current user |
| Android diagnostics | `POST /diagnostics/events` | Anonymous, with a separate rate limit |

## Entity photos

Use `PUT /products/{id}/image`, `PUT /stores/{id}/image`, `PUT /users/{id}/image`, or `PUT /me/image` with a multipart `file` part. The response returns `imageId`. Matching `DELETE` routes remove the photo and return 204. Photo IDs on entity reads are nullable. Any authenticated caller can fetch an image by ID with `GET /images/{id}`. The response is private and immutable for that ID and supports ETag revalidation.

Managers can update any entity photo. Delivery executives can update their own profile photo and photos for stores they created. Image writes enforce the corresponding `products.image.update`, `stores.image.update`, `stores.image.update_own`, `users.image.update`, and `profile.image.update_own` claims. The server decodes JPEG, PNG, or WebP, applies orientation, crops, strips metadata, and stores compressed WebP by default. Image configuration is under `Images`. The defaults are 192 px square, 10 KiB target, 20 KiB hard cap, 5 MiB upload, and 16 million source pixels.

## Direct store deliveries

- `GET /deliveries/catalog?storeId=&search=&page=` returns the active products a caller with `deliveries.create` can sell, including available stock, the default and suggested prices, and the allowed price band. Executive access to `/products` still requires `products.read`.
- `POST /stores/{id}/deliveries` accepts `idempotencyKey`, `items` with `productId`, `quantity`, and optional `unitPrice`, and optional notes and GPS. It returns 201 and a delivery. Retrying with the same key and caller returns the original delivery ID. Short stock returns 409 with `shortfalls`; price outside the band returns 422 with allowed bounds. Configurable defaults are 20% discount and 10% markup relative to the SKU default. The `deliveries.price_unrestricted` claim removes that band. Direct sales never write standing prices.
- `GET /deliveries` lists all deliveries for `deliveries.read`. `GET /me/store-deliveries` lists the caller’s deliveries for `deliveries.read_own` and accepts `storeId` and `recent=true`. Store history and detail at `GET /stores/{id}/deliveries` and `GET /deliveries/{id}` enforce the same all-or-own distinction.
- `POST /deliveries/{id}/void` accepts a required `reason` and requires `deliveries.void`. Creation and void update central stock and audit history together. The existing assigned delivery and warehouse workflows keep their own routes and ledger events.

## Enhanced reports

Pass `view=report` on inventory, stock history and price history to get report metadata and paging. Inventory supports search and status filters. Product history adds chart points, summary values and actor/reference details. Supply an IANA `tz` for local stock closing periods and UTC `from` (inclusive) and `to` (exclusive) timestamps for the period. The legacy array responses remain available without the view parameter.

`GET /reports/deliveries` returns paged rows and full-result totals, filtered by period, store, actor or status. `GET /reports/deliveries/options` returns the stores and actors that appear in recorded deliveries. CSV is available from `/reports/deliveries/export`; the product CSV endpoint returns labelled local and UTC columns when `tz` is supplied. The enhanced CSV files use UTF-8 with a BOM. All report routes require `reports.read`.

`GET /health` reports that the process is running. `GET /health/ready` also checks database connectivity and returns 503 if the database is unavailable. Both are public. Swagger is available at `/swagger` in Development.

API errors use `application/problem+json` with `status`, `title`, a stable `code`, and `requestId`. The request ID is also returned in `X-Request-ID`. Validation can include an `errors` object keyed by field name. Rate limits can include a `Retry-After` header.

Diagnostics accepts a JSON array of 1 to 20 events, up to 32 KiB total. Each event contains `id` (UUID), `occurredAt` (UTC), `appVersion`, `operation`, `code`, and optional `status` and `requestId`. The server only accepts known operation and error codes. A 204 acknowledges the entire batch, including duplicate event IDs. The server deletes events after 30 days.

`GET /users?deliveryEligible=true` lists active users with `allocations.read_own`, including managers and delivery executives. It can be combined with the existing `role` filter and paging. Allocation and cluster writes continue to use `deliveryExecutiveId` and `defaultExecutiveId`. Deploy the API update before the Android build that uses this filter.

`GET /dispatch-point` returns 204 No Content until a manager sets it. `PUT /dispatch-point` takes `{ latitude, longitude }`. Allocation responses include the executive name, total quantity, and each stop's current store name, phone number, and coordinates; writes still use `storeId` and `sequence`.

Store creation may return 409 with `duplicates` in `ProblemDetails.extensions`; retry with `?confirmDuplicate=true` after user confirmation. Allocation assignment may return 409 with `shortfalls` in the extensions. Product SKU is immutable; including `sku` in an update returns 400.

## Factory and Dispatch Points

- `GET /dispatch-points` returns `factory`, active `points` (with cluster counts), and `multiPointEnabled`. The Factory accepts latitude and longitude. Dispatch points also require a name. Managers can archive unused points; points with clusters, drafts, or assigned deliveries must be cleared first.
- Use `PUT /dispatch-points/{id}/clusters` to move clusters to a point and `POST /dispatch-points/{id}/clusters/remove` to unassign them. Both accept `{"clusters":[{"clusterId":"…","expectedDispatchPointId":null}]}`. Use the currently assigned ID instead of `null` when moving an assigned cluster. Stale bulk requests fail without applying any of the moves.
- `GET /store-clusters/options?dispatchPointId={id}` filters the picker. Include the same query parameter on `GET /store-clusters/{id}/allocation-stores` to catch moves between picking and loading. Store and cluster reads expose `dispatchOrigin` when assigned.
- Once enabled, allocation writes require `dispatchPointId`. The API checks store coverage at draft save and assignment. Unclustered stores may be added individually. Draft reads show the point's current location; assigned and completed deliveries show the saved `dispatchOrigin` (ID, name, latitude and longitude). A historical delivery without an origin still supports individual store navigation.
- During rollout, the legacy `GET/PUT /dispatch-point` remains available while `Dispatch:MultiPointEnabled` is false. After cutover GET returns 204 and PUT returns `dispatch_upgrade_required`. See the [VPS rollout steps](VPS_DEPLOY.md#enable-multiple-dispatch-points).

## Delivery confirmation and warehouse reconciliation

- `GET /me/allocations/{id}/fulfillment` and `GET /allocations/{id}/fulfillment` return the current revision, planned and actual stop quantities, available vehicle stock by SKU, expected or recorded warehouse receipts, and activity. The driver list accepts `includeCompleted=true` to include closed allocations.
- Drivers use `PUT /me/allocations/{id}/fulfillment/stops/{stopId}/delivery` to confirm actual quantities, including SKUs carried for other stops. Use the price quoted by the fulfillment view. An empty items list confirms zero delivered. `POST /me/allocations/{id}/fulfillment/stops/{stopId}/returns` records catalog SKUs and their condition. `GET /me/allocations/{id}/return-catalog` accepts search and paging and exposes only SKU identity. `POST /me/allocations/{id}/fulfillment/ready` submits a fully confirmed route.
- Managers use `POST /allocations/{id}/fulfillment/enable` for a verified existing assignment, `PUT /allocations/{id}/fulfillment/stops/{stopId}/delivery` for a reasoned correction, and `POST /allocations/{id}/fulfillment/receipt` to confirm warehouse counts and close the allocation. Newly assigned allocations are enabled automatically.
- Writes accept a client-generated UUID `requestId` and the latest `revision`. Identical retries return 204. Stale edits return 409 and must be reloaded before a new submission. Receipt items use the keys from the fulfillment view and specify sellable, damaged and expired counts. Quantities can be lower than expected with a note. Stock history identifies customer return and undelivered stock credits separately. Pickup and quantity confirmation do not post warehouse stock movements.

The Android client uses the new delivery permission `deliveries.record_own`. Drivers with an existing session can sign in again to refresh permissions after the deployment. The API and migration must be deployed before distributing the Android build. After a warehouse receipt has posted, use a forward fix for production recovery. Earlier API binaries do not understand the completed allocation status or the reconciliation ledger.

Store responses include the optional store contact name `representativeName`. Store writes accept that field. On updates, omit it to retain the existing representative or send an empty string to clear it.

## Store clusters

- `GET /store-clusters/options` returns paged active cluster names and IDs to store readers. Stores can be filtered with `clusterId` or `unclustered=true`.
- Managers with `stores.update` list, create, rename, and archive clusters under `/store-clusters`. An optional default assignee must be active and have `allocations.read_own`. Archive requires an empty cluster. `GET /store-clusters/nearby` takes a reference latitude and longitude and an optional `radiusKm` (default 5). It ranks active, unclustered stores by straight-line distance.
- Managers add or move a batch via `POST /store-clusters/{id}/members` and remove a batch via `POST /store-clusters/{id}/members/remove`. Each change includes `storeId` and the current `expectedClusterId` (null for Unclustered). A stale batch returns 409 and applies no membership changes.
- A store create request can supply `cluster: {clusterId}`. Managers can change membership in an update with `cluster: {clusterId, expectedClusterId}`, where a null `clusterId` removes membership. Omit `cluster` to preserve the existing association.
- `GET /store-clusters/{id}/allocation-stores` returns the active stores in a cluster and its currently eligible default assignee. New imported allocation stops can supply `sourceClusterId`. The server validates the membership and saves a cluster name snapshot on each imported stop. Draft updates preserve previously saved snapshots. Membership changes and cluster renames do not rewrite allocation stops.
