# API summary

Base path: `/api/v1`. JSON uses camelCase. Protected routes take `Authorization: Bearer <accessToken>`. Errors use `ProblemDetails` (`application/problem+json` where supported). List routes accept `page` and `pageSize` and return `{ items, page, pageSize, totalCount }`.

| Area | Routes | Permission |
|---|---|---|
| Auth | `POST /auth/login`, `POST /auth/refresh` | Public |
| Auth | `POST /auth/logout`, `GET /auth/me` | Authenticated |
| Users | `POST /users`, `GET /users`, `PATCH /users/{id}/status`, `POST /users/{id}/reset-password` | `users.create`, `.read`, or `.update` |
| Stores | `POST /stores`, `GET /stores`, `GET /stores/{id}`, `PUT /stores/{id}`, `PATCH /stores/{id}/status` | `stores.create`, `.read`, or `.update` |
| Dispatch Point | `GET /dispatch-point`, `PUT /dispatch-point` | Allocation readers can read; `allocations.update` can update |
| Products | `POST /products`, `GET /products`, `GET /products/{id}`, `PUT /products/{id}`, `POST /products/{id}/stock-adjustments`, `PATCH /products/{id}/status` | `products.create`, `.read`, or `.update` |
| Reports | `GET /reports/inventory-summary`, `GET /reports/products/{id}/quantity-history`, `GET /reports/products/{id}/price-history`, `GET /reports/products/{id}/export?type=quantity\|price&format=csv` | `reports.read` |
| Allocations | `POST /allocations`, `GET /allocations`, `GET /allocations/{id}`, `PUT /allocations/{id}`, `POST /allocations/{id}/assign`, `POST /allocations/{id}/cancel`, `GET /allocations/pricing-preview` | `allocations.create`, `.read`, or `.update` |
| My deliveries | `GET /me/allocations`, `GET /me/allocations/{id}` | `allocations.read_own`; filtered by current user |

`GET /health` is public. Swagger is available at `/swagger` in Development.

`GET /dispatch-point` returns 404 until a manager sets it. `PUT /dispatch-point` takes `{ latitude, longitude }`. Allocation responses include each stop's current store name and coordinates for maps; writes still use `storeId` and `sequence`.

Store creation may return 409 with `duplicates` in `ProblemDetails.extensions`; retry with `?confirmDuplicate=true` after user confirmation. Allocation assignment may return 409 with `shortfalls` in the extensions. Product SKU is immutable; including `sku` in an update returns 400.
