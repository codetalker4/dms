# Reference repository audit

Inspected `../nutreat-dotnet` on 2026-12-14. It is read-only reference material.

## Existing implementation

- `api/Nutreat.Api.csproj` targets .NET 10 and uses Npgsql 10.0.0 and Dapper 2.1.66. `api/Program.cs` is a single-file minimal API with cookie authentication, role checks, store registration, products, visits, routes, and reports.
- `db/001_init.sql` creates a `nutreat` schema with accounts, products, stores, visits, ledger, routes, and audit tables. It includes append-only triggers for posted visits and a posting guard.
- `web/` is an Angular 21 application. There is no Kotlin or Android project.
- `compose.yaml` runs PostgreSQL 17 and the API/web container. The README and TEST_STATUS explicitly state that .NET compilation and database integration were not run.

## Reuse

- Reuse the minimal API style, local PostgreSQL Compose pattern, and the concept of database-enforced immutability.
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

`dotnet --info` reports no installed SDK (only .NET 3.1/6 runtimes). `docker`, `java`, and `gradle` were not found on PATH. The reference's .NET 10 target is therefore a source target until tooling is installed.
