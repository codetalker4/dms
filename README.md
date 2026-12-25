# Distribution Management System

Android client and ASP.NET Core API backed by PostgreSQL.

For an Ubuntu VPS, see [the GitHub Actions deployment guide](docs/VPS_DEPLOY.md). The API is built on a GitHub runner and copied to the server without installing the .NET SDK there.

## Prerequisites

Install the .NET 10 SDK and PostgreSQL 16 or newer. For Android, install Android Studio, JDK 17 and Android SDK 35.

On Windows, the PowerShell scripts use a .NET 10 SDK on `PATH`, or `.tools\dotnet\dotnet.exe` if the system `dotnet` has no .NET 10 SDK. The `.tools` directory is ignored by Git and may be absent on a fresh clone. Check the system SDKs with `dotnet --list-sdks`, or the local SDK with `.\.tools\dotnet\dotnet.exe --list-sdks`. A .NET runtime alone cannot run these scripts.

On macOS, run `brew install postgresql@17` and `brew services start postgresql@17` (or use the latest available major version). On Ubuntu/Debian, run `sudo apt update`, `sudo apt install -y postgresql postgresql-contrib`, and `sudo systemctl enable --now postgresql`. On Windows, run `winget install PostgreSQL.PostgreSQL` or use the EnterpriseDB installer. Add PostgreSQL's `bin` folder to PATH and ensure the `postgresql-x64-*` service is running. Verify with `psql --version` and `psql -h localhost -U postgres -c "select version();"`.

## Run natively

From the repository root, run `./scripts/dev-setup.sh` on macOS/Linux or `.\scripts\dev-setup.ps1` on Windows. It prompts for the new app database password and optional Manager credentials, creates the role and database, writes the database connection and a generated JWT key to .NET user-secrets, and applies migrations and seed data. You can override `DB_HOST`, `DB_PORT`, `DB_NAME`, `DB_APP_USER`, and `PG_SUPERUSER` before running it. `psql` prompts for the superuser password, or you can set `PGPASSWORD`.

If you create a Manager account, choose a password with at least 8 characters, including uppercase and lowercase letters, a digit, and a symbol. Setup can be rerun after a seed error; it updates the database role and retries creating the Manager account.

Start the API with `./scripts/run-api.sh` or `.\scripts\run-api.ps1`. Check `http://localhost:5080/health`; Swagger is at `/swagger`. The Development launch profile binds to `0.0.0.0:5080`, exposing the API to the LAN. Use this on trusted networks only. Migrations and seed run on Development startup when `Database:MigrateOnStartup` is true; Production never migrates automatically.

Manual configuration: `dotnet user-secrets set "ConnectionStrings:Distribution" "Host=localhost;Port=5432;Database=distribution_dev;Username=distribution_app;Password=YOUR_PASSWORD" --project backend/Distribution.Api` and `dotnet user-secrets set "Jwt:SigningKey" "YOUR_RANDOM_KEY_OF_AT_LEAST_32_BYTES" --project backend/Distribution.Api`. The equivalent connection environment variable is `ConnectionStrings__Distribution`. `Jwt:Issuer` and `Jwt:Audience` have local defaults; Manager credentials use `SEED_MANAGER_USERNAME` and `SEED_MANAGER_PASSWORD`. See [.env.example](.env.example). For a manual migration, install `dotnet-ef` with `dotnet tool install --global dotnet-ef` and run `dotnet ef database update --project backend/Distribution.Api --startup-project backend/Distribution.Api`.

After migration, use `psql -h localhost -U distribution_app -d distribution_dev` to inspect `\dt` and `SELECT tgname FROM pg_trigger WHERE tgrelid = 'products'::regclass AND NOT tgisinternal;`. The table list should include `product_stock_history`, `product_price_history`, and the allocation tables; the trigger list should include `products_immutable_sku`. The integration test `Direct_sql_cannot_change_sku` checks that the trigger rejects SKU updates, and the competing assignment test checks committed stock transactions.

To destroy and recreate the development database, use `./scripts/db/reset.sh` or `.\scripts\db\reset.ps1`. The database name must end in `_dev`; the script asks you to type its name and supply the app password.

## Android connection

Open `mobile/` in Android Studio. Debug uses `BuildConfig.API_BASE_URL`. Override it with `-Papi.baseUrl=http://localhost:5080/` or add `api.baseUrl=...` to the ignored `mobile/local.properties`. Release requires a production HTTPS URL via `-PapiBaseUrl=https://your-host/`.

| Device | Base URL | Extra step |
|---|---|---|
| Emulator | `http://10.0.2.2:5080/` | None |
| Physical device, USB | `http://localhost:5080/` | `adb reverse tcp:5080 tcp:5080` |
| Physical device, Wi-Fi | `http://<host-LAN-IP>:5080/` | Same network; allow port 5080 through the host firewall |

Cleartext is allowed in debug only. Release requires HTTPS.

## Photos, direct deliveries and reports

Run the existing database migration and seed command before updating the Android app. Refresh sessions to pick up the new permissions. Photo and price-band defaults are under `Images` and `Deliveries` in the API configuration. The demo seed adds sample photos and direct deliveries. [API contracts](docs/API.md)

## Tests

Set `TEST_DB_CONNECTION` to a server connection without a database name, for example `Host=localhost;Port=5432;Username=distribution_app;Password=YOUR_PASSWORD`. You can instead set `ConnectionStrings:Test` in API user-secrets. The role needs `CREATEDB`, granted by setup. Run `./scripts/test.sh` or `.\scripts\test.ps1`. Each integration run creates a unique database and drops it afterward. Unit tests alone: `dotnet test backend/Distribution.UnitTests`.

For Android, run `cd mobile && ./gradlew test assembleDebug` (or `gradlew.bat` on Windows). For fictional demo records on a fresh database, run `./scripts/seed-demo.ps1 -ExecutivePassword '<private-password>'` after starting the API.

## Troubleshooting

| Symptom | Fix |
|---|---|
| Connection refused on port 5432 | Start PostgreSQL; check `pg_lsclusters`, `brew services list`, or Windows Services. |
| Password authentication failed | Re-run setup or update the role password to match user-secrets. |
| `distribution_dev` does not exist | Run setup. |
| Permission denied creating tables or trigger | Ensure the app role owns the database. |
| `psql` not found | Add PostgreSQL's `bin` directory to PATH. |
| No .NET 10 SDK found | Install the .NET 10 SDK, or use a local installation at `.tools\dotnet`; then rerun setup. |
| Peer authentication failed | Use `sudo -u postgres psql` for superuser setup; use `-h localhost` for app password auth. |
| Port 5432 already in use | Stop the other service or change `DB_PORT` and the connection string. |
| `TEST_DB_CONNECTION` missing or cannot create database | Set it as above and grant the test role `CREATEDB`. |
| Emulator cannot reach API | Use `10.0.2.2:5080` and check that the API is running. |
| Phone cannot reach API | Use `adb reverse` or check LAN address and firewall. |
| HTTPS redirect errors | Run with the Development launch profile. |
| `dotnet ef` not found | Install the `dotnet-ef` global tool. |

For shared or production databases, use a separate migration role and a runtime role without DDL rights.
