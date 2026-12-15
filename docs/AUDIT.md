# Reference repository audit

Inspected `../nutreat-dotnet` on 2026-12-14. It is read-only reference material.

## Existing implementation

- `api/Nutreat.Api.csproj` targets .NET 10 and uses Npgsql 10.0.0 and Dapper 2.1.66. `api/Program.cs` is a single-file minimal API with cookie authentication, role checks, store registration, products, visits, routes, and reports.
- `db/001_init.sql` creates a `nutreat` schema with accounts, products, stores, visits, ledger, routes, and audit tables. It includes append-only triggers for posted visits and a posting guard.
- `web/` is an Angular 21 application. There is no Kotlin or Android project.
- The reference runs PostgreSQL 17 alongside its API and web application. Its README and TEST_STATUS state that .NET compilation and database integration were not run.

## Reuse

- Reuse the minimal API style and the concept of database-enforced immutability.
- Reuse the idea of atomic stock/accounting writes, but implement the workflow's separate inventory and allocation model.
- PostgreSQL 17 is a sound baseline for local development.

## Rewrite or missing

- Cookie sessions and direct `owner`/`employee` checks must become Identity, JWT/rotating refresh tokens, and permission policies.
- Dapper and handwritten schema must become EF Core with Npgsql and code-first migrations.
- Products have no stock quantity/history, price history, immutable SKU trigger, or per-store price. The reference stores prices in integer paise; this workflow requires `numeric(12,2)`.
- Store address is required in the reference, GPS accuracy is absent, and executives cannot create stores. These conflict with this workflow.
- Routes and visits are a different product model from draft/assigned/cancelled allocations with stock reservation and per-stop prices.
- The reference has no native Android app, GPS capture flow, permission-driven navigation, or mobile tests.
- Its database and API are not compatible with the specified schema or endpoint contract; copying them would preserve incorrect behavior.

## Local tool audit

At the initial audit, the host lacked the .NET SDK, Java, and Gradle on PATH. Workspace-local build tools were installed later.
