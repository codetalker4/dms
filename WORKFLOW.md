# Distribution Management System: Build Workflow

> **Audience:** Codex (or any coding agent). Read this file fully before writing code.
> **Goal:** Build a mobile-first distribution management system for a food products manufacturing company.
> **Stack:** Kotlin (Android app) · latest .NET (ASP.NET Core Web API) · PostgreSQL · token-based authentication with role-based authorization.

---

## 0. Read This First: Working Rules

1. **Reference repository.** A basic first attempt exists in the **`nutreat-dotnet`** repository. It lives in the **same parent directory as this working repo** (i.e. `../nutreat-dotnet`). Before building anything, **explore it** and treat it as prior art:
   - Reuse ideas, naming, folder structure, and any code that is sound and fits this spec.
   - Do **not** copy blindly. Where it conflicts with this document, **this document wins**.
   - Do **not** modify `nutreat-dotnet`. It is read-only reference material.
2. **Phase 0 is mandatory.** Complete the audit in [Phase 0](#phase-0--audit-the-reference-repo) and write `docs/AUDIT.md` before starting Phase 1.
3. **Work phase by phase.** Finish each phase's acceptance criteria before moving on. Commit at the end of every phase with a clear message (e.g. `feat(stores): add store creation API and mobile screens`).
4. **Don't stop to ask unless blocked.** Where this document is ambiguous, use the stated default in [Section 14 (Assumptions and Open Questions)](#14-assumptions-and-open-questions), record the decision in `docs/DECISIONS.md`, and continue.
5. **Server is the source of truth for authorization.** Hiding a button in the app is UX, not security. Every protected endpoint must enforce its policy server-side.
6. **Everything must run locally** with one documented command sequence (Docker Compose for Postgres, `dotnet run` for the API, Android Studio / Gradle for the app).

---

## 1. Product Overview

A manufacturer of food products distributes goods to retail stores through delivery executives. Managers control inventory and plan deliveries. Delivery executives onboard stores in the field and carry out deliveries.

### 1.1 Roles (v1)

| Role | Summary |
|---|---|
| **Manager** | Full access: stores, products/inventory, reports, delivery allocation, delivery-executive accounts. |
| **DeliveryExecutive** | Can add and view stores, and view their own allocations (read-only). Nothing else. |

### 1.2 Extensibility requirement

More roles will be added later (e.g. Warehouse Staff, Accountant, Regional Manager). **Do not hard-code role names into endpoint logic.** Authorize by **permission**, and map roles to permissions in data (see [Section 5](#5-authentication-and-authorization)). Adding a role later should be a seed/migration change plus, at most, new permission constants, not a refactor.

### 1.3 Feature summary

| # | Feature | Manager | Delivery Executive |
|---|---|---|---|
| 1 | Add / view stores (with GPS capture) | ✅ | ✅ (create + read) |
| 2 | Add / manage food products (inventory) | ✅ | ❌ |
| 2a | Quantity & price history reports | ✅ | ❌ |
| 3 | Delivery allocation (stores, SKUs, qty, per-store price) | ✅ | ❌ (can view own allocations, read-only) |
| + | Supporting: login, minimal user management | ✅ | login only |

---

## 2. Tech Stack and Key Decisions

### 2.1 Backend
- **Runtime:** the **latest stable .NET SDK installed** on the machine (check `dotnet --list-sdks`; target the matching `net*` TFM, preferring the latest LTS if there's a choice). Record the choice in `docs/DECISIONS.md`.
- **Framework:** ASP.NET Core Web API (controllers or minimal APIs; pick one and be consistent. Check what `nutreat-dotnet` used and keep it unless it's clearly poor).
- **Database:** PostgreSQL (latest stable via Docker image) with **EF Core + Npgsql**. Use code-first migrations.
- **Auth:** ASP.NET Core Identity (Guid keys) for user/password storage + **JWT access tokens** + **rotating refresh tokens**.
- **Validation:** FluentValidation (or DataAnnotations if the reference repo already uses them consistently).
- **Docs:** Swagger/OpenAPI in Development.
- **Logging:** Serilog or built-in `ILogger` with structured logs.
- **Testing:** xUnit + Testcontainers (PostgreSQL) for integration tests.

### 2.2 Mobile
- **Platform:** native **Android** in **Kotlin**. (iOS is out of scope.)
- **UI:** Jetpack Compose + Material 3.
- **Architecture:** MVVM, unidirectional data flow (`UiState` + events), single-activity, Navigation Compose.
- **DI:** Hilt.
- **Networking:** Retrofit + OkHttp + kotlinx.serialization (or Moshi). An OkHttp interceptor attaches the access token; an `Authenticator` handles 401 → refresh → retry once.
- **Local storage:** DataStore + Android Keystore-backed encryption (`EncryptedSharedPreferences` or equivalent) for tokens. Room is optional and only for caching lists (see [Section 9.5](#95-offline-behaviour)).
- **Location:** Google Play Services `FusedLocationProviderClient`.
- **Min SDK:** 26 unless the reference repo dictates otherwise.
- **Testing:** JUnit5/Kotest + MockK + Turbine for ViewModels; Compose UI tests for key flows.

### 2.3 General conventions
- All IDs are **UUIDs** (use `Guid.CreateVersion7()` on .NET 9+).
- All timestamps are **`timestamptz` stored in UTC**. The app formats them to local time.
- Money is **`numeric(12,2)`** / `decimal`. Never use floating point for money. Default currency: **INR (₹)**, kept as a single configurable constant.
- JSON is `camelCase`. Enums serialize as **strings**.
- API is versioned under `/api/v1`.
- Errors use **RFC 7807 `ProblemDetails`** with field-level validation errors.

---

## 3. Repository Layout

Work in the current repo. Suggested structure (adapt to what is sensible after the Phase 0 audit):

```
/
├── WORKFLOW.md                  ← this file
├── README.md                    ← how to run everything
├── docs/
│   ├── AUDIT.md                 ← Phase 0 output
│   ├── DECISIONS.md             ← running log of assumptions/decisions
│   └── API.md                   ← endpoint summary (generated or hand-written)
├── docker-compose.yml           ← postgres (+ optional pgadmin)
├── backend/
│   ├── src/
│   │   ├── Distribution.Domain/          ← entities, enums, domain rules
│   │   ├── Distribution.Application/     ← use cases, DTOs, validators, interfaces
│   │   ├── Distribution.Infrastructure/  ← EF Core, Identity, migrations, repositories
│   │   └── Distribution.Api/             ← controllers/endpoints, auth config, middleware
│   └── tests/
│       ├── Distribution.UnitTests/
│       └── Distribution.IntegrationTests/
└── mobile/
    └── app/                     ← Android (Kotlin, Compose)
        └── src/main/java/.../
            ├── core/            ← network, auth, di, ui components, util
            ├── feature/
            │   ├── auth/
            │   ├── stores/
            │   ├── products/
            │   ├── reports/
            │   ├── allocation/
            │   └── users/
            └── navigation/
```

Keep layering pragmatic. Don't over-engineer, but keep the domain rules (SKU immutability, stock validation, price resolution) in the Domain/Application layers where they can be unit-tested without a database.

---

## 4. Data Model (PostgreSQL)

Use snake_case table and column names via `EFCore.NamingConventions` (or explicit mapping). Add `created_at`, `updated_at`, `created_by` (and `updated_by` where edits are allowed) to mutable business tables.

### 4.1 Identity and access

| Table | Key columns |
|---|---|
| `users` (Identity) | `id`, `user_name` (unique), `full_name`, `phone_number`, `password_hash`, `is_active`, timestamps |
| `roles` (Identity) | `id`, `name` (unique): seeded `Manager`, `DeliveryExecutive` |
| `user_roles` | `user_id`, `role_id` (many-to-many so a user may hold several roles later) |
| `permissions` | `id`, `code` (unique, e.g. `stores.create`), `description` |
| `role_permissions` | `role_id`, `permission_id` |
| `refresh_tokens` | `id`, `user_id`, `token_hash`, `expires_at`, `revoked_at`, `replaced_by_token_id`, `created_by_ip`, `device_info` |

### 4.2 Stores

**`stores`**

| Column | Type | Notes |
|---|---|---|
| `id` | uuid PK | |
| `name` | varchar(150) | required |
| `size_category` | smallint/enum | `Small`, `Medium`, `Large` (see assumptions) |
| `address` | varchar(500) | **optional** |
| `phone_number` | varchar(20) | required, stored normalized (E.164) |
| `latitude` | double precision | required, −90..90 |
| `longitude` | double precision | required, −180..180 |
| `gps_accuracy_meters` | real | accuracy reported by the device when captured |
| `gps_captured_at` | timestamptz | |
| `is_active` | bool | soft delete / deactivate |
| audit columns | | |

Indexes: `(phone_number)`, `(name)`, `(latitude, longitude)`. Do not enforce unique name (different chains share names), but run duplicate detection (see 6.1).

### 4.3 Products and inventory

**`products`**

| Column | Type | Notes |
|---|---|---|
| `id` | uuid PK | |
| `sku` | varchar(50) | **unique, IMMUTABLE after creation** |
| `name` | varchar(150) | required, editable |
| `description` | varchar(500) | optional |
| `unit_of_measure` | varchar(20) | e.g. `pcs`, `box`; editable |
| `quantity_on_hand` | integer | current stock, ≥ 0 |
| `default_price` | numeric(12,2) | current default price, > 0 |
| `is_active` | bool | |
| `row_version` | xmin (Npgsql concurrency token) | optimistic concurrency |
| audit columns | | |

**SKU immutability is enforced in three layers (all required):**
1. **Domain:** `Sku` has no public setter; it's set only in the constructor/factory.
2. **API/DTOs:** the update DTO and endpoint don't contain `sku`. Any attempt to send one is ignored or rejected with 400 (pick 400, documented).
3. **Database:** a `BEFORE UPDATE` trigger on `products` raises an exception if `NEW.sku IS DISTINCT FROM OLD.sku`. Add via migration. EF: `Property(p => p.Sku).Metadata.SetAfterSaveBehavior(PropertySaveBehavior.Throw)`.

SKU format: uppercase letters, digits, `-`, `_`; 3–50 chars; stored uppercase; uniqueness is case-insensitive.

**`product_stock_history`** (append-only ledger of quantity over time)

| Column | Notes |
|---|---|
| `id`, `product_id` | |
| `change_type` | `Initial`, `Adjustment`, `Allocation`, `AllocationReversal` (reserve future: `Return`, `Damage`, `Receipt`) |
| `quantity_delta` | signed int |
| `quantity_after` | int, running balance |
| `reason` | text, required for manual `Adjustment` |
| `reference_type`, `reference_id` | e.g. `DeliveryAllocation` + its id |
| `created_by`, `created_at` | |

**`product_price_history`** (append-only)

| Column | Notes |
|---|---|
| `id`, `product_id` | |
| `old_price` (nullable for initial), `new_price` | |
| `changed_by`, `changed_at` | |
| `reason` | optional |

Rules: every create/update of quantity or default price **must** write a history row **in the same DB transaction**. History tables are never updated or deleted by the app.

**`store_product_prices`** (optional standing per-store price override)

| Column | Notes |
|---|---|
| `id`, `store_id`, `product_id` | unique `(store_id, product_id)` |
| `price` | numeric(12,2), > 0 |
| `updated_by`, `updated_at` | |

This **never** changes `products.default_price`. Default stays default.

### 4.4 Delivery allocation

**`delivery_allocations`**

| Column | Notes |
|---|---|
| `id` | |
| `delivery_executive_id` | FK → users (must hold DeliveryExecutive role) |
| `delivery_date` | date |
| `status` | `Draft`, `Assigned`, `Cancelled` (reserve future: `InProgress`, `Completed`) |
| `notes` | optional |
| `assigned_at`, `cancelled_at` | |
| audit columns | |

**`allocation_stops`**: one row per store in an allocation

| Column | Notes |
|---|---|
| `id`, `allocation_id`, `store_id` | unique `(allocation_id, store_id)` |
| `sequence` | int, visit order |

**`allocation_items`**: one row per SKU line within a stop

| Column | Notes |
|---|---|
| `id`, `stop_id`, `product_id` | unique `(stop_id, product_id)` |
| `quantity` | int > 0 |
| `default_price_snapshot` | the product's default price at the time of allocation |
| `unit_price` | the **effective** price for this store (equals default unless overridden) |
| `is_price_overridden` | bool (derived: `unit_price <> default_price_snapshot`) |

Snapshotting prices keeps historical allocations accurate even if defaults change later.

---

## 5. Authentication and Authorization

### 5.1 Authentication flow
- `POST /api/v1/auth/login` → `{ accessToken, refreshToken, expiresIn, user: { id, fullName, roles[], permissions[] } }`
- `POST /api/v1/auth/refresh` → rotates the refresh token (old one revoked; reuse of a revoked token revokes the whole token family).
- `POST /api/v1/auth/logout` → revokes the current refresh token.
- `GET /api/v1/auth/me` → current user, roles, permissions.
- Access token lifetime: 15 min. Refresh token lifetime: 30 days. Both configurable.
- Passwords hashed by Identity (PBKDF2 default is fine). Enforce min length 8 and lockout after 5 failures.
- Refresh tokens are stored **hashed** (SHA-256) in the DB.
- A **Manager seed account** is created on first run from environment/config (`SEED_MANAGER_USERNAME`, `SEED_MANAGER_PASSWORD`). Never commit real credentials. `.env.example` documents the keys.

### 5.2 Permission-based authorization
Define permission constants in one place (`Permissions.cs`):

```
stores.create        stores.read         stores.update
products.create      products.read       products.update
reports.read
allocations.create   allocations.read    allocations.update    allocations.read_own
users.create         users.read          users.update
```

**Default role → permission mapping (seeded):**

| Permission | Manager | DeliveryExecutive |
|---|:-:|:-:|
| `stores.create` | ✅ | ✅ |
| `stores.read` | ✅ | ✅ |
| `stores.update` | ✅ | ❌ |
| `products.*` | ✅ | ❌ |
| `reports.read` | ✅ | ❌ |
| `allocations.create/read/update` | ✅ | ❌ |
| `allocations.read_own` | ✅ | ✅ |
| `users.*` | ✅ | ❌ |

Implementation:
- Embed the user's permissions as `permission` claims in the access token (computed at login/refresh from `role_permissions`).
- Register one authorization policy per permission (use a `PermissionRequirement` + handler, or a policy provider so you don't register each by hand).
- Controllers/endpoints use `[Authorize(Policy = Permissions.Stores.Create)]` (or the minimal-API equivalent). **No `if (role == "Manager")` checks in business code.**
- "Own" resource checks (e.g. `allocations.read_own`) are enforced in the query (`WHERE delivery_executive_id = currentUserId`).
- Mobile: navigation and buttons are driven by the `permissions[]` from `/auth/me`, not by role names. This is how future roles work without app changes.

---

## 6. API Surface (`/api/v1`)

All endpoints require authentication except login/refresh. Pagination: `?page=1&pageSize=20`, response `{ items, page, pageSize, totalCount }`.

### 6.1 Stores
| Method | Route | Permission | Notes |
|---|---|---|---|
| POST | `/stores` | `stores.create` | Body: `name`, `sizeCategory`, `address?`, `phoneNumber`, `latitude`, `longitude`, `gpsAccuracyMeters`. Returns 201. |
| GET | `/stores` | `stores.read` | `search`, `sizeCategory`, `isActive`, paging |
| GET | `/stores/{id}` | `stores.read` | |
| PUT | `/stores/{id}` | `stores.update` | |
| PATCH | `/stores/{id}/status` | `stores.update` | activate/deactivate |

**Duplicate detection on create:** if another active store has the same normalized phone number, **or** a similar name within ~50 m, return `409 Conflict` with the matching stores in `ProblemDetails.extensions.duplicates`. The client may resubmit with `?confirmDuplicate=true` to override. Keep this simple and tested.

### 6.2 Products and inventory (Manager only)
| Method | Route | Permission | Notes |
|---|---|---|---|
| POST | `/products` | `products.create` | `sku`, `name`, `description?`, `unitOfMeasure`, `quantity`, `price`. Writes initial stock and price history rows. |
| GET | `/products` | `products.read` | search by sku/name, `isActive`, paging |
| GET | `/products/{id}` | `products.read` | |
| PUT | `/products/{id}` | `products.update` | **No `sku` field.** `name`, `description`, `unitOfMeasure`, `defaultPrice`. A price change writes `product_price_history`. |
| POST | `/products/{id}/stock-adjustments` | `products.update` | `{ delta | newQuantity, reason }`. Writes `product_stock_history`. Must not produce a negative balance. |
| PATCH | `/products/{id}/status` | `products.update` | activate/deactivate |

Use the `row_version`/`xmin` token to detect concurrent edits → `409` with a clear message.

### 6.3 Reports (Manager only)
| Method | Route | Permission | Notes |
|---|---|---|---|
| GET | `/reports/products/{id}/quantity-history` | `reports.read` | `from`, `to`, `granularity=raw\|daily\|weekly\|monthly` → series of `{ timestamp, quantityAfter, delta, changeType, reason }` |
| GET | `/reports/products/{id}/price-history` | `reports.read` | `from`, `to` → series of `{ changedAt, oldPrice, newPrice, changedBy }` |
| GET | `/reports/inventory-summary` | `reports.read` | all products: current qty, current price, last change timestamps, low-stock flag |
| GET | `/reports/products/{id}/export?type=quantity\|price&format=csv` | `reports.read` | CSV export |

### 6.4 Delivery allocation (Manager only)
| Method | Route | Permission | Notes |
|---|---|---|---|
| POST | `/allocations` | `allocations.create` | Creates a **Draft** with stops and items (see body below) |
| GET | `/allocations` | `allocations.read` | filter by date, executive, status |
| GET | `/allocations/{id}` | `allocations.read` | |
| PUT | `/allocations/{id}` | `allocations.update` | Only while `Draft` |
| POST | `/allocations/{id}/assign` | `allocations.update` | Validates stock, deducts inventory, writes stock history, sets `Assigned` |
| POST | `/allocations/{id}/cancel` | `allocations.update` | If `Assigned`, restores stock and writes `AllocationReversal` history |
| GET | `/allocations/pricing-preview?storeId=&productId=` | `allocations.create` | Returns default price and any standing store price |
| GET | `/me/allocations` | `allocations.read_own` | Executive's own allocations, read-only |
| GET | `/me/allocations/{id}` | `allocations.read_own` | |

Create/update body shape:

```json
{
  "deliveryExecutiveId": "uuid",
  "deliveryDate": "2026-12-15",
  "notes": "optional",
  "stops": [
    {
      "storeId": "uuid",
      "sequence": 1,
      "items": [
        { "productId": "uuid", "quantity": 24, "unitPrice": 118.00, "saveAsStorePrice": false }
      ]
    }
  ]
}
```

**Price resolution rule** (implement in one domain service, unit-tested):
1. If the manager supplies `unitPrice` on the line → use it (it's an override when it differs from the default).
2. Else if a `store_product_prices` row exists for (store, product) → use it.
3. Else → `products.default_price`.

If `saveAsStorePrice = true`, upsert `store_product_prices`. **`products.default_price` is never modified by an allocation.**

**Stock rule on `assign`:** within a single serializable-or-row-locked transaction, for each product sum the quantities across all stops; reject with `409` listing every shortfall (`sku`, `requested`, `available`) if any exceed `quantity_on_hand`; otherwise deduct and write one `Allocation` history row per product. Two managers assigning concurrently must not oversell. Cover this in an integration test.

### 6.5 Users (minimal, Manager only)
Needed so delivery executives can exist.
| Method | Route | Permission |
|---|---|---|
| POST | `/users` | `users.create` (`fullName`, `userName`, `phoneNumber`, `password`, `role`) |
| GET | `/users` | `users.read` (filter by role) |
| PATCH | `/users/{id}/status` | `users.update` (activate/deactivate; deactivation revokes refresh tokens) |
| POST | `/users/{id}/reset-password` | `users.update` |

---

## 7. Validation Rules (server-side; mirror light versions on the client)

**Store:** name 2–150 chars; size category in enum; phone valid for the configured default region (India `IN`) or full E.164, normalized before storing; address ≤ 500 chars if present; latitude/longitude within valid ranges and **not both zero**; `gpsAccuracyMeters` ≥ 0.

**Product:** SKU per rules in 4.3 and unique case-insensitively; name required; quantity integer ≥ 0; price > 0 with ≤ 2 decimals.

**Allocation:** executive exists, is active, and holds the DeliveryExecutive role; delivery date is not in the past (allow today); at least one stop and one item per stop; no duplicate store or product within their parent; quantity > 0; unit price > 0; stores and products must be active.

---

## 8. Reports Page Requirements (Manager)

A dedicated **Reports** tab in the app:
- **Inventory summary list:** SKU, name, current quantity, current default price, low-stock badge (threshold configurable, default 10).
- **Tapping a product** opens a detail report with a **segmented control: Quantity | Price**, a **date-range picker** (7d / 30d / 90d / custom), and:
  - a **line chart** (quantity-after over time; price over time as a step chart),
  - a **table** below it listing every change (time, old → new, delta, type, reason, who).
- **Export CSV** action (uses the export endpoint; share via Android share sheet).
- Chart library: Vico (Compose-native) or MPAndroidChart. Pick one and keep it consistent.

---

## 9. Mobile App Requirements

### 9.1 Screens

| Area | Screens | Visible to |
|---|---|---|
| Auth | Login; session-expired handling | all |
| Home | Role-aware dashboard / bottom navigation built from `permissions[]` | all |
| Stores | List (search + filter), Add Store, Store Detail (+ Edit if permitted) | stores.read / stores.create |
| Products | List, Add Product, Product Detail/Edit (SKU shown **read-only**), Adjust Stock | Manager |
| Reports | Inventory summary, Product history report (qty/price) | Manager |
| Allocation | Allocations list, Create/Edit allocation wizard, Allocation detail (assign/cancel) | Manager |
| My Deliveries | Read-only list/detail of own allocations | Delivery Executive |
| Users | List, Add Delivery Executive | Manager |
| Profile | Name, role, logout | all |

### 9.2 Add Store screen (critical)
Fields: **Name\***, **Size category\*** (segmented: Small / Medium / Large), **Address** (optional, multiline), **Phone number\***, and a **"Capture GPS location"** button.

GPS capture behaviour:
1. Request `ACCESS_FINE_LOCATION` (explain why with a rationale dialog); handle denied / "don't ask again" by deep-linking to app settings. Detect if location services are off and prompt the user to enable them (Settings Resolution API).
2. On tap, request **high accuracy** updates (`Priority.PRIORITY_HIGH_ACCURACY`), **not** a cached last-known location.
3. Collect fixes for up to ~15 seconds (configurable). Keep the **best (lowest accuracy-radius) fix**. Stop early once accuracy ≤ 10 m.
4. Show live feedback: spinner, current accuracy ("±8 m"), and after capture the coordinates (6 decimals) with the accuracy.
5. If the best accuracy is worse than **25 m**, show a warning with **Retry** / **Use anyway**.
6. Reject mock locations when the platform flags them (`isMock`/`isFromMockProvider`), or warn at minimum.
7. Allow **re-capture** (overwrites the previous fix). Submit sends `latitude`, `longitude`, `gpsAccuracyMeters`.
8. Optional: "Open in Maps" preview on Store Detail.
9. The **Save** button stays disabled until required fields are valid **and** a GPS fix exists.

### 9.3 Allocation wizard (Manager)
1. **Executive & date:** pick a delivery executive and a delivery date.
2. **Stores:** multi-select active stores (search, plus size/distance hint if available); reorderable list for visit sequence.
3. **SKUs per store:** for each store, add products with quantity. Show available stock live (accounting for what's already entered across other stores in this draft).
4. **Pricing:** each line shows **Default price** (greyed) and an editable **Store price** field prefilled per the price-resolution rule. Overridden lines are visibly marked (e.g. chip "Custom price"). Toggle per line: **"Remember for this store"**. A **"Reset to default"** action is on every line.
5. **Review & assign:** summary per store and per SKU totals vs stock, with shortfalls highlighted. **Save as Draft** or **Assign**.

Handle stock-shortfall `409` responses by highlighting the affected SKUs.

### 9.4 UX/engineering standards
- Material 3, light/dark themes, large touch targets (field-use friendly), one-handed use.
- Loading, empty, and error states for every list and form. No blank screens.
- Form state survives rotation and process death (`rememberSaveable` / `SavedStateHandle`).
- Show server field-level validation errors inline.
- Confirm destructive actions (cancel allocation, deactivate).
- Don't log tokens or personal data.

### 9.5 Offline behaviour
v1 baseline: online-first with graceful failure and retry. **Stretch (only after all acceptance criteria pass):** cache store and product lists in Room for read-only offline browsing, and queue *Add Store* offline with a sync worker (WorkManager) and idempotency keys. Don't build the stretch if it risks the core scope.

---

## 10. Security Checklist

- [ ] HTTPS only outside local dev; HSTS enabled.
- [ ] JWT signing key from secrets/env (never committed); issuer/audience validated; clock skew ≤ 1 min.
- [ ] Refresh-token rotation + reuse detection.
- [ ] Rate limiting on `/auth/*` (built-in ASP.NET rate limiter).
- [ ] CORS locked down (mobile app doesn't need it; keep default-deny).
- [ ] All inputs validated; EF Core parameterization only (no string-built SQL).
- [ ] Tokens on device stored in Keystore-backed encrypted storage; `android:allowBackup="false"` or exclude auth storage.
- [ ] Release build: R8 minification on, no debug logging of HTTP bodies.
- [ ] Network security config: cleartext allowed only for the dev emulator host (`10.0.2.2`) in the debug variant.
- [ ] Authorization tests prove that a DeliveryExecutive token receives **403** on every Manager-only endpoint.

---

## 11. Workflow: Phases and Acceptance Criteria

### Phase 0: Audit the reference repo
**Tasks**
1. Open `../nutreat-dotnet` (sibling directory). Read the README, solution structure, entities, controllers, auth setup, migrations, and any mobile code.
2. Write `docs/AUDIT.md` covering: what exists, what is reusable as-is, what is reusable with changes, what is unsound or missing relative to this spec (e.g. SKU immutability, history tables, permission model), and the versions of .NET/packages used.
3. Write the initial `docs/DECISIONS.md` (target framework, API style, folder structure, anything adopted from the reference repo and why).

**Done when:** both docs exist and clearly state the plan for reuse vs rewrite.

### Phase 1: Foundation
**Tasks:** solution + projects; `docker-compose.yml` for Postgres; EF Core context, naming conventions, base entity (id, audit fields); global exception handling → ProblemDetails; Swagger; health endpoint; config/secrets via environment; Android project skeleton with Hilt, Navigation, theme, Retrofit client, base UI components; `README.md` run instructions; CI workflow (build + test) if the repo hosts on GitHub.

**Done when:** `docker compose up -d`, `dotnet run`, and the Android app launching to a placeholder login screen all work from the README alone.

### Phase 2: Authentication and RBAC
**Tasks:** Identity + JWT + refresh rotation; seeded roles, permissions, role-permission mapping, seeded Manager; permission policies; `/auth/*` and minimal `/users` endpoints; Android login, secure token storage, interceptor + authenticator, `/auth/me`, permission-driven navigation, logout; Manager can create a Delivery Executive.

**Acceptance criteria**
- Manager and Executive can log in; wrong password and locked-out cases behave correctly.
- Expired access token is transparently refreshed; revoked refresh token forces re-login.
- Automated test: Executive gets 403 on a Manager-only route; unauthenticated gets 401.
- Adding a hypothetical third role requires only seed/mapping changes (demonstrate in a test or in `docs/DECISIONS.md`).

### Phase 3: Stores
**Tasks:** `stores` table + migration; endpoints (6.1); validation; duplicate detection; Android list, add (with full GPS capture flow from 9.2), detail, edit (Manager).

**Acceptance criteria**
- Both roles can add a store; only a captured GPS fix enables Save.
- Coordinates and accuracy persist and display correctly.
- Phone normalization works; duplicate phone returns 409 and the app offers confirm-override.
- Executive cannot edit or deactivate stores (403, and no UI affordance).
- Tests: validators, duplicate logic, API integration.

### Phase 4: Products and inventory
**Tasks:** `products`, `product_stock_history`, `product_price_history` + migration including the **SKU immutability trigger**; endpoints (6.2); concurrency token; Android product list/add/detail/edit, stock adjustment.

**Acceptance criteria**
- Creating a product writes an `Initial` stock row and an initial price row.
- Attempting to change SKU via API → 400; via direct SQL `UPDATE` → DB exception (test this).
- Price change and stock adjustment each produce history rows atomically; negative stock is rejected.
- SKU is displayed read-only in the app's edit screen.
- Executive receives 403 for all `/products` routes.

### Phase 5: Reports
**Tasks:** report endpoints (6.3); aggregation/granularity logic; Android Reports tab per Section 8; CSV export.

**Acceptance criteria**
- After creating a product, adjusting stock, and changing price several times, the report charts and tables reflect exactly those events in order.
- Date-range filtering and granularity are correct (test with seeded history).
- Executive cannot access reports (403, no tab).

### Phase 6: Delivery allocation
**Tasks:** allocation tables + migration; `store_product_prices`; price-resolution domain service; endpoints (6.4); assign/cancel with transactional stock handling; Android allocation wizard (9.3), allocation list/detail, and the executive's read-only **My Deliveries**.

**Acceptance criteria**
- Manager can allocate multiple stores and SKUs with quantities to a delivery executive.
- Per-store price overrides save on the allocation line; `products.default_price` is **unchanged** (assert in a test); `saveAsStorePrice` populates `store_product_prices` and is prefilled next time.
- Assign deducts stock and writes `Allocation` history; cancel restores it and writes `AllocationReversal`.
- Over-allocation across stops is rejected with a per-SKU shortfall list; concurrent assigns cannot oversell (integration test).
- Executive sees only their own allocations; cannot create/modify any (403).
- Allocation lines keep their snapshot prices after default price later changes.

### Phase 7: Hardening and handover
**Tasks:** complete the security checklist (Section 10); fill gaps in tests; empty/error/loading states audit on every screen; accessibility pass (content descriptions, contrast, font scaling); seed script with demo data (2 users, ~10 products, ~15 stores); finalize `README.md`, `docs/API.md`, `docs/DECISIONS.md`; tag a release build.

**Done when:** all items in [Section 12](#12-definition-of-done) are checked.

---

## 12. Definition of Done

- [ ] All Phase 0–7 acceptance criteria met.
- [ ] `dotnet build` and `dotnet test` pass with zero failures; mobile `./gradlew test` and `assembleDebug` pass.
- [ ] Migrations apply cleanly on an empty database and are committed.
- [ ] No secrets in the repo; `.env.example` present.
- [ ] README lets a new developer run DB, API, and app in under 15 minutes.
- [ ] Every Manager-only endpoint is covered by a negative authorization test.
- [ ] `docs/AUDIT.md`, `docs/DECISIONS.md`, `docs/API.md` are current.
- [ ] Nothing in `../nutreat-dotnet` was modified.

---

## 13. Testing Strategy

| Layer | What to test |
|---|---|
| Domain/unit | SKU rules and immutability, price resolution, stock arithmetic, allocation validation, phone normalization |
| API integration (Testcontainers Postgres) | Auth flows, permission matrix (every endpoint × both roles), SKU trigger, history atomicity, assign/cancel stock effects, concurrency/oversell |
| Mobile unit | ViewModels (login, add store, GPS state machine, allocation pricing and stock calculation) with fakes |
| Mobile UI | Login → add store happy path; manager allocation happy path (can use fake backend) |

Generate a **permission matrix test** that enumerates all routes and asserts expected status codes per role, so future roles/endpoints can't silently open holes.

---

## 14. Assumptions and Open Questions

Use these defaults without asking, and log each in `docs/DECISIONS.md`. They are easy to change later.

| # | Question | Default |
|---|---|---|
| 1 | Store **size categories** | `Small`, `Medium`, `Large` (enum; keep it a single extension point) |
| 2 | Is GPS mandatory for a store? | **Yes.** Coordinates required; address optional |
| 3 | Quantity unit | Whole units (integer) with a free-text `unit_of_measure` label. Fractional quantities not supported in v1 |
| 4 | Currency | INR; single configurable constant |
| 5 | Phone region | India (`IN`) default, E.164 accepted |
| 6 | Can executives edit stores? | No (create + read only). Change via role-permission mapping |
| 7 | Can executives see allocations? | Yes, **read-only, own only** (otherwise allocation has no purpose in the app). Marking stops delivered is a **future** version |
| 8 | Who creates delivery executive accounts? | Manager (minimal Users feature) |
| 9 | Price overrides scope | Per allocation line, with optional "remember for this store" standing price |
| 10 | Stock deduction timing | On **Assign** (not on Draft save) |
| 11 | Deleting stores/products | Soft deactivate only; never hard delete |
| 12 | Platform | Android only |

---

## 15. Out of Scope for v1 (design so these are easy to add later)

Delivery execution (mark delivered, collect payment, proof of delivery); returns/damages; invoicing and taxes; route optimization and live tracking; push notifications; multi-warehouse inventory; iOS; web admin portal; additional roles beyond the two above (the permission model must make them easy).

---

## 16. Kickoff Instructions for Codex

1. Read this entire file.
2. Run **Phase 0** now: inspect `../nutreat-dotnet`, then produce `docs/AUDIT.md` and `docs/DECISIONS.md`.
3. Proceed through Phases 1 to 7 in order, committing at the end of each phase.
4. At the end, produce a short final report listing: what was built, what was reused from `nutreat-dotnet`, deviations from this spec (with reasons), known limitations, and suggested next steps.
