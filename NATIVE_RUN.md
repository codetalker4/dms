# Remove Docker and Run Natively: Change Instructions

> **Audience:** Codex (or any coding agent) working in the implemented Distribution Management System repo.
> **Goal:** **Remove all Docker-related code, configuration, and documentation** from the repo and replace it with a **native** setup: PostgreSQL installed on the developer machine and the .NET backend run with `dotnet run`. The Android app must keep working against the native backend.
> **Scope:** Configuration, scripts, tests infrastructure, CI, and docs. **Do not change business logic, the data model, or API contracts.**

---

## 0. Working Rules

1. **Inventory first.** Run the discovery in [Section 1](#1-discovery-inventory-every-docker-dependency) and record what you find in `docs/NATIVE_RUN_CHANGES.md` before changing anything.
2. **Docker is removed, not hidden.** Delete Docker files (use `git rm`), don't just move or comment them out. After this work, nothing in the repo (code, tests, CI, scripts, README) may require or mention Docker.
3. **Every Docker responsibility needs a native replacement.** Before deleting a file, note what it did (start DB, set env vars, run migrations, wait for DB, set ports, run tests) and confirm the native equivalent in this document covers it.
4. **No hard-coded environment values.** Hosts, ports, usernames, and passwords come from configuration (appsettings, user-secrets, environment variables), never from source constants.
5. **Cross-platform.** Provide instructions for **Windows, macOS, and Linux (Ubuntu/Debian)**. Provide scripts as `.sh` and `.ps1` pairs.
6. **Never commit secrets.** Passwords and keys live in user-secrets or `.env` (git-ignored). Commit only `.env.example` and placeholder config.
7. **Keep the build green.** Run build and tests at the end; fix only what the migration broke.
8. **Commit in small steps** with clear messages (e.g. `chore(native): add db bootstrap scripts`, `chore: remove docker files`).

---

## 1. Discovery: Inventory Every Docker Dependency

Search the whole repo (excluding `bin/`, `obj/`, `node_modules/`, `build/`, `.git/`):

```bash
# Docker artifacts
find . \( -iname "Dockerfile*" -o -iname "docker-compose*" -o -iname "compose*.y*ml" -o -iname ".dockerignore" -o -iname "docker" -o -iname ".devcontainer" \) \
  -not -path "*/bin/*" -not -path "*/obj/*" -not -path "*/node_modules/*" -not -path "./.git/*"

# Docker-specific references in code, config, scripts, CI, docs, build files
grep -rniE "docker|compose|testcontainers|host=db|host=postgres|host=database|Server=db|host\.docker\.internal|DOTNET_RUNNING_IN_CONTAINER|wait-for|entrypoint|pgdata|/app/" \
  --include="*.cs" --include="*.csproj" --include="*.props" --include="*.json" --include="*.yml" --include="*.yaml" \
  --include="*.md" --include="*.sh" --include="*.ps1" --include="*.env*" --include="*.kt" --include="*.kts" \
  --include="*.xml" --include=".gitignore" --include=".gitattributes" .
```

Check specifically for:

| Area | What to look for | Native replacement |
|---|---|---|
| **Docker files** | `Dockerfile*`, `docker-compose*.yml`, `.dockerignore`, `docker/`, `.devcontainer/` | Delete (Section 2) |
| **Connection string** | Host like `db`/`postgres`/`host.docker.internal`; a compose-mapped port such as `5433` | `localhost:5432` via config (Section 5.1) |
| **Env vars set only in compose** | `ConnectionStrings__*`, `Jwt__*`, `SEED_MANAGER_*`, `ASPNETCORE_URLS` | user-secrets / env / `.env.example` (Section 5.2) |
| **Port/binding** | `ASPNETCORE_URLS=http://+:8080` or ports that differ from `launchSettings.json` | Fixed port in `launchSettings.json` (Section 5.3) |
| **Entrypoint scripts** | Migrations or wait-for-db loops run by the container | Startup migration + scripts (Sections 6 and 7) |
| **Container paths** | `/app/...`, `/data/...` for storage, logs, data-protection keys | Relative/configurable paths (Section 5.4) |
| **Compose healthchecks / `depends_on`** | Start-order logic | Bounded retry + clear error in the app (Section 5.4) |
| **Testcontainers** | `Testcontainers*` NuGet packages, container fixtures in the integration tests | Native test database fixture (Section 9.1) |
| **CI** | Workflows using `docker compose`, `docker build`, service containers | Native Postgres on the runner (Section 9.2) |
| **Mobile config** | Base URL pointing at a Docker-mapped host/port | Configurable base URL (Section 8) |
| **Ignore files** | `.gitignore` entries like `pgdata/`, `docker-data/` | Remove |
| **Docs** | "Run `docker compose up`" in README, WORKFLOW.md, docs | Rewrite (Section 10) |

Write the findings to `docs/NATIVE_RUN_CHANGES.md` under **"Docker dependencies found"** as a checklist, and tick each item off when resolved.

---

## 2. Remove Docker from the Repo

### 2.1 (Only if existing data matters) Export data before deleting anything
If the developer has data in the old Docker database they want to keep, do this **once, before removing the compose files**. Don't automate it or commit its output.

```bash
docker exec -t <postgres_container_name> pg_dump -U <old_user> -d <old_db> -Fc -f /tmp/dist.dump
docker cp <postgres_container_name>:/tmp/dist.dump ./dist.dump
```

Restore after the native database is set up (Section 4):

```bash
pg_restore -h localhost -U distribution_app -d distribution_dev --no-owner --no-privileges --clean --if-exists ./dist.dump
```

Add `*.dump` to `.gitignore`. Warn that restoring overwrites data in the target database. If the developer has no data worth keeping, skip this step.

### 2.2 Delete Docker files
Use `git rm` for everything the discovery found, typically:

```bash
git rm -r --ignore-unmatch \
  docker-compose*.yml compose*.yml docker-compose*.yaml \
  Dockerfile* .dockerignore docker/ .devcontainer/ \
  backend/Dockerfile* backend/.dockerignore \
  mobile/Dockerfile*
```

Adjust to the real paths. Also delete container entrypoint/wait scripts (e.g. `entrypoint.sh`, `wait-for-it.sh`, `docker-entrypoint-initdb.d/`) after moving any **init SQL** they contain into `scripts/db/` (Section 4).

### 2.3 Remove Docker references from code and build files
- **Testcontainers:** remove `Testcontainers`/`Testcontainers.PostgreSql` `PackageReference`s from test projects and delete the container fixtures (replaced in Section 9.1).
- **`DOTNET_RUNNING_IN_CONTAINER` branches:** delete the branch, keep the native behavior.
- **Compose-only env handling:** delete code that existed only to read container-style env vars if the same value is available through normal configuration.
- **`.gitignore` / `.gitattributes`:** remove Docker-volume entries (`pgdata/`, etc.).
- **Scripts:** delete scripts whose only purpose was `docker compose ...`.

### 2.4 Confirm nothing was lost
For each deleted file, check the "native replacement" column in Section 1 and tick it off in `docs/NATIVE_RUN_CHANGES.md`. Run the repo-wide grep again (Section 11) at the end.

---

## 3. Target Native Setup

| Component | Native approach |
|---|---|
| **PostgreSQL** | Installed on the host (latest stable, minimum 16), listening on `localhost:5432` |
| **Database/role** | A dedicated database (`distribution_dev`) and an **app role** (`distribution_app`), created by a setup script |
| **Backend** | `dotnet run` from the API project, listening on a fixed local port (default `http://localhost:5080`) |
| **Config** | `appsettings.json` (safe defaults) → `appsettings.Development.json` (local, no secrets) → **user-secrets** or environment variables (secrets) |
| **Migrations** | Applied automatically in Development at startup and by one manual command (Section 6) |
| **Tests** | Integration tests use a native PostgreSQL (Section 9) |
| **Android app** | Emulator → `http://10.0.2.2:5080`; physical device → `adb reverse` or the host's LAN IP (Section 8) |

---

## 4. Install PostgreSQL Natively and Bootstrap the Database

### 4.1 Install (document in the README)
Keep these accurate; don't pin the exact minor version.

**macOS (Homebrew)**
```bash
brew install postgresql@17          # or the latest available major version
brew services start postgresql@17
# If needed: echo 'export PATH="/opt/homebrew/opt/postgresql@17/bin:$PATH"' >> ~/.zshrc
```

**Ubuntu / Debian**
```bash
sudo apt update
sudo apt install -y postgresql postgresql-contrib
sudo systemctl enable --now postgresql
```

**Windows**
```powershell
winget install PostgreSQL.PostgreSQL      # note the superuser password you set
```
or use the EnterpriseDB installer from postgresql.org. Make sure the PostgreSQL `bin` folder is on PATH so `psql` works and that the `postgresql-x64-*` service is running.

**Verify**
```bash
psql --version
psql -h localhost -U postgres -c "select version();"
```

### 4.2 `scripts/db/init.sql`
Idempotent (safe to run twice). If the deleted Docker init scripts contained extra SQL (extensions, schemas), fold it in here.

```sql
-- Run as a superuser. Parameters are passed by the wrapper scripts via psql -v.
-- psql -h localhost -U postgres -v app_user=distribution_app -v app_password='CHANGE_ME' -v db_name=distribution_dev -f init.sql

SELECT format('CREATE ROLE %I LOGIN PASSWORD %L', :'app_user', :'app_password')
WHERE NOT EXISTS (SELECT FROM pg_roles WHERE rolname = :'app_user')
\gexec

SELECT format('CREATE DATABASE %I OWNER %I', :'db_name', :'app_user')
WHERE NOT EXISTS (SELECT FROM pg_database WHERE datname = :'db_name')
\gexec

-- Dev machines only: lets the integration tests create/drop their own databases (Section 9.1)
ALTER ROLE :"app_user" CREATEDB;
```

> The app role **owns** the dev database so EF Core migrations can create tables and the SKU-immutability trigger. For any shared or production environment, use a separate migration role and a runtime role without DDL rights, and note that in the README.

### 4.3 Wrapper scripts: `scripts/db/setup.sh` and `scripts/db/setup.ps1`
Both must:
1. Read `DB_HOST` (default `localhost`), `DB_PORT` (default `5432`), `DB_NAME` (default `distribution_dev`), `DB_APP_USER` (default `distribution_app`), `DB_APP_PASSWORD` (**required**, with a clear error if missing), `PG_SUPERUSER` (default `postgres`).
2. Run `init.sql` through `psql` with those values (prompt for or read the superuser password; on Linux fall back to `sudo -u postgres psql`).
3. Print the connection string **without** the password and point to the user-secrets command in Section 5.1.
4. Exit non-zero on failure.

Add `scripts/db/reset.sh` / `reset.ps1` to drop and recreate the dev database. They must prompt for confirmation and **refuse to run unless the database name ends in `_dev`**.

---

## 5. Backend Configuration Changes

### 5.1 Connection string
Keep the configuration key the code already uses (find it in `Program.cs` / DbContext registration; don't rename it). Put a **non-secret default** in `appsettings.json`:

```json
{
  "ConnectionStrings": {
    "Default": "Host=localhost;Port=5432;Database=distribution_dev;Username=distribution_app"
  }
}
```

The password is **not** in the file. Supply it with user-secrets:

```bash
cd backend/src/Distribution.Api
dotnet user-secrets init       # once (adds UserSecretsId to the csproj)
dotnet user-secrets set "ConnectionStrings:Default" "Host=localhost;Port=5432;Database=distribution_dev;Username=distribution_app;Password=YOUR_PASSWORD"
```

Environment-variable equivalent (double underscore is the separator):
```bash
export ConnectionStrings__Default="Host=localhost;Port=5432;Database=distribution_dev;Username=distribution_app;Password=YOUR_PASSWORD"
```
```powershell
$env:ConnectionStrings__Default = "Host=localhost;Port=5432;Database=distribution_dev;Username=distribution_app;Password=YOUR_PASSWORD"
```

If the old compose file mapped Postgres to a non-default host port (e.g. `5433`), make sure no code or config still references that port.

### 5.2 Settings that used to live in Docker
For every environment variable the deleted compose/Dockerfile defined, provide a native source:

| Setting | Native source |
|---|---|
| JWT signing key, issuer, audience | user-secrets (`Jwt:SigningKey`, ...). Add a **startup check** that fails fast with a clear message if the key is missing or shorter than 32 bytes |
| `SEED_MANAGER_USERNAME` / `SEED_MANAGER_PASSWORD` | user-secrets or env; documented in `.env.example` |
| `ASPNETCORE_ENVIRONMENT` | `Development`, set by the `launchSettings.json` profile |
| Logging levels | `appsettings.Development.json` |

Create a complete **`.env.example`** at the repo root listing every setting and where to put it (user-secrets keys and env-var names).

### 5.3 Listening address and port
In `backend/src/Distribution.Api/Properties/launchSettings.json`, define an `http` profile with a **fixed, documented port**:

```json
{
  "profiles": {
    "http": {
      "commandName": "Project",
      "dotnetRunMessages": true,
      "launchBrowser": false,
      "applicationUrl": "http://0.0.0.0:5080",
      "environmentVariables": { "ASPNETCORE_ENVIRONMENT": "Development" }
    }
  }
}
```

- Binding to `0.0.0.0` lets a physical phone on the same Wi-Fi reach the API. State in the README that this exposes the dev API to the local network and should only be used on trusted networks; `adb reverse` (Section 8) is the safer alternative.
- Remove any leftover `ASPNETCORE_URLS=http://+:8080` convention so there is only one port convention.
- Make `UseHttpsRedirection` conditional (e.g. only when an HTTPS URL/port is configured). An active redirect with no HTTPS port breaks emulator calls silently.

### 5.4 Remove container-only assumptions in code
- Absolute paths like `/app/...` or `/data/...` → use `IWebHostEnvironment.ContentRootPath`, `AppContext.BaseDirectory`, or a configurable `Storage:RootPath` that defaults to a git-ignored folder in the project.
- Data Protection key storage in a container volume → use the default for Development, or a configurable local folder.
- Compose-style start-order handling → replace with **bounded retry** (EF Core `EnableRetryOnFailure`) plus a clear startup error: `Cannot connect to PostgreSQL at {host}:{port}. Is the service running?`

---

## 6. Migrations and Seeding (Replacing Docker Entrypoints)

### 6.1 Automatic in Development
In `Program.cs`, **only when `app.Environment.IsDevelopment()`** and the flag `Database:MigrateOnStartup` is `true` (default `true` in `appsettings.Development.json`, `false` elsewhere):
1. Apply EF Core migrations (`MigrateAsync()`).
2. Run the idempotent seeders (roles, permissions, role-permission map, Manager seed account).
3. Log a clear success or failure message.

Never auto-migrate in Production.

### 6.2 Manual command
```bash
dotnet tool install --global dotnet-ef        # once (or: dotnet tool update --global dotnet-ef)
dotnet ef database update \
  --project backend/src/Distribution.Infrastructure \
  --startup-project backend/src/Distribution.Api
```

Adjust project paths to the actual solution. If a local tool manifest exists (`.config/dotnet-tools.json`), register `dotnet-ef` there so `dotnet tool restore` is enough.

### 6.3 Verify database objects on a fresh native database
- All tables exist, including `product_stock_history`, `product_price_history`, and the `allocation_*` tables.
- The **SKU-immutability trigger** exists on `products` and rejects `UPDATE products SET sku = ...`.
- The `xmin` concurrency token works (existing concurrency test passes).

```sql
\dt
SELECT tgname FROM pg_trigger WHERE tgrelid = 'products'::regclass AND NOT tgisinternal;
```

---

## 7. Developer Scripts (One-Command Experience)

Create under `scripts/`, with `.sh` and `.ps1` variants:

| Script | Purpose |
|---|---|
| `scripts/dev-setup` | Checks prerequisites (`dotnet`, `psql`), runs `scripts/db/setup`, sets user-secrets (prompts for the DB password, generates a random JWT key), applies migrations |
| `scripts/run-api` | `dotnet run --project backend/src/Distribution.Api --launch-profile http` |
| `scripts/db/reset` | Drop/recreate dev DB, re-migrate, re-seed (guarded as in 4.3) |
| `scripts/test` | Runs backend tests with the native test DB (Section 9.1) |

Prerequisite checks must print **actionable** errors, e.g. "`psql` not found. Install PostgreSQL and add its bin directory to PATH. See README → Run natively."

Make `.sh` files executable (`chmod +x`) and add `.gitattributes` entries so `*.sh` keeps LF line endings.

---

## 8. Android App Changes

The app must reach the natively running backend. Make the base URL **build-configurable**, not a hard-coded literal.

1. In `mobile/app/build.gradle.kts`, define `buildConfigField("String", "API_BASE_URL", ...)`:
   - `debug` default: `"http://10.0.2.2:5080/"` (emulator → host loopback).
   - Allow an override from `local.properties` or a Gradle property (e.g. `api.baseUrl=http://192.168.1.50:5080/`) so a physical-device developer doesn't edit source.
   - `release`: the production HTTPS URL placeholder.
2. Set `buildFeatures { buildConfig = true }` and have Retrofit read `BuildConfig.API_BASE_URL`.
3. **Cleartext HTTP in debug only:** keep a debug-only network security config that permits cleartext to `10.0.2.2` (and `localhost` / the LAN IP when needed). Release stays HTTPS-only. Don't widen it for release.
4. Remove any Docker-era hostname or port from mobile code and test fixtures.
5. Document the three connection options in the README:

| Device | Base URL | Extra step |
|---|---|---|
| Emulator | `http://10.0.2.2:5080/` | none |
| Physical device, USB | `http://localhost:5080/` | `adb reverse tcp:5080 tcp:5080` |
| Physical device, Wi-Fi | `http://<host-LAN-IP>:5080/` | API bound to `0.0.0.0`; allow port 5080 through the host firewall; same network |

---

## 9. Tests and CI (Replacing Testcontainers and Compose)

### 9.1 Integration tests use a native PostgreSQL
Replace the Testcontainers fixture with a **native database fixture**:

1. Read the connection from the `TEST_DB_CONNECTION` environment variable (fall back to a `ConnectionStrings:Test` user-secret). It points at the native server, **without** a database name, e.g.
   `Host=localhost;Port=5432;Username=distribution_app;Password=...`
2. At the start of the test run, create a uniquely named database (`distribution_test_<guid>`), apply migrations (including the SKU trigger), and seed what the tests need.
3. Drop the database at the end of the run, even on failure.
4. For per-test isolation, either use per-class databases or reset data between tests (e.g. Respawn, or transaction rollback where it doesn't hide concurrency behavior). Keep the **concurrency/oversell test** running against real committed transactions.
5. If `TEST_DB_CONNECTION` is missing, integration tests **fail fast with an explicit message** explaining how to set it (not a cryptic connection error). Unit tests must not need a database.
6. The test role needs `CREATEDB`. `init.sql` already grants it for dev machines (Section 4.2).

Run:
```bash
TEST_DB_CONNECTION="Host=localhost;Port=5432;Username=distribution_app;Password=YOUR_PASSWORD" dotnet test
```
```powershell
$env:TEST_DB_CONNECTION = "Host=localhost;Port=5432;Username=distribution_app;Password=YOUR_PASSWORD"; dotnet test
```

Wire this into `scripts/test`.

### 9.2 CI
Remove every `docker`/`docker compose`/service-container step. Install and start PostgreSQL directly on the runner. For GitHub Actions on `ubuntu-latest`, for example:

```yaml
- name: Start PostgreSQL
  run: |
    sudo systemctl start postgresql
    sudo -u postgres psql -c "CREATE ROLE ci_user LOGIN PASSWORD 'ci_password' CREATEDB SUPERUSER;"

- name: Test
  env:
    TEST_DB_CONNECTION: Host=localhost;Port=5432;Username=ci_user;Password=ci_password
  run: dotnet test backend/Distribution.sln --configuration Release
```

Adjust to the repo's CI system and file names. The CI password is a throwaway for an ephemeral runner; don't reuse it anywhere else.

---

## 10. Documentation Updates

1. **README.md**: restructure to:
   1. Prerequisites (.NET SDK, PostgreSQL, Android Studio/JDK)
   2. Setup (Sections 4 to 7 as copy-paste steps for Windows / macOS / Linux)
   3. Running the API
   4. Connecting the Android app (table from Section 8)
   5. Running tests (Section 9.1)
   6. Troubleshooting (below)

   Remove every mention of Docker, `docker compose`, containers, and Testcontainers.
2. **`docs/DECISIONS.md`**: add an entry: "Docker removed; native PostgreSQL + `dotnet run` is the only supported local setup; what changed and why."
3. **`docs/NATIVE_RUN_CHANGES.md`**: final list of every file changed or deleted and every Docker dependency resolved.
4. **`.env.example`**: complete and accurate.
5. Update `WORKFLOW.md` (or any other planning doc) wherever it says to use Docker.

### Troubleshooting table to include in the README

| Symptom | Likely cause / fix |
|---|---|
| `Failed to connect to 127.0.0.1:5432` / connection refused | PostgreSQL isn't running or uses a different port. Start the service; check `pg_lsclusters` (Debian), `brew services list` (macOS), or Windows Services |
| `password authentication failed for user "distribution_app"` | Password in user-secrets doesn't match the role; re-run `scripts/db/setup` or `ALTER ROLE ... PASSWORD` |
| `database "distribution_dev" does not exist` | Run `scripts/db/setup` |
| `permission denied` creating tables or trigger | App role doesn't own the DB; recreate via `init.sql` |
| `psql: command not found` | Add PostgreSQL's `bin` directory to PATH |
| `peer authentication failed` (Linux) | Use `sudo -u postgres psql` for setup; connect the app with `-h localhost` so password auth is used |
| Port 5432 already in use | A leftover old container from the previous setup, or another Postgres, is bound to it. Stop the leftover container/service, or use another port and update the connection string |
| Integration tests: "TEST_DB_CONNECTION is not set" | Set the env var as in Section 9.1 |
| Integration tests: permission denied to create database | The role lacks `CREATEDB`; `ALTER ROLE distribution_app CREATEDB;` |
| Emulator can't reach the API | Use `10.0.2.2`, not `localhost`; confirm the API listens on 5080; check the debug network security config |
| Physical device can't reach the API over Wi-Fi | Bind to `0.0.0.0`, open the firewall, same network; or use `adb reverse` |
| Redirect/HTTPS errors in Development | `UseHttpsRedirection` active without an HTTPS port (see 5.3) |
| `dotnet ef` not found | `dotnet tool install --global dotnet-ef` or `dotnet tool restore` |

---

## 11. Acceptance Criteria

All must pass on a machine **that has never had Docker installed**:

- [ ] Fresh clone → README steps → API running and healthy (`GET /health` OK) in under 15 minutes.
- [ ] `scripts/db/setup` creates the role and database idempotently (running it twice succeeds).
- [ ] Migrations apply to the empty native database; the seed Manager can log in via `POST /api/v1/auth/login`.
- [ ] The SKU-immutability trigger exists and blocks `UPDATE products SET sku = ...` (automated test or documented manual check).
- [ ] Android emulator build connects via `10.0.2.2`; `adb reverse` for a physical device is verified or documented.
- [ ] `dotnet build` and `dotnet test` pass using `TEST_DB_CONNECTION` (no containers involved).
- [ ] CI workflow runs against native Postgres on the runner and passes.
- [ ] **No Docker references remain:**
  ```bash
  git ls-files | xargs grep -liE "docker|testcontainers|host\.docker\.internal|DOTNET_RUNNING_IN_CONTAINER" | grep -v "docs/NATIVE_RUN_CHANGES.md"
  ```
  returns nothing, and `git ls-files | grep -iE "dockerfile|docker-compose|\.dockerignore|\.devcontainer"` returns nothing.
- [ ] No tracked file contains a real password or JWT key.
- [ ] Business logic, schema, and API contracts are unchanged (the diff for Domain/Application layers is empty or trivially config-related).

---

## 12. Kickoff Instructions for Codex

1. Read this entire file.
2. Run the discovery in Section 1 and write `docs/NATIVE_RUN_CHANGES.md`.
3. If the developer needs to keep existing data, do Section 2.1 first; otherwise skip it.
4. Delete Docker artifacts (Section 2), then apply Sections 4 to 9 in order, committing after each logical group.
5. Update the docs (Section 10) and verify every item in Section 11.
6. Finish with a short report: files deleted, files added or changed, any Docker responsibility that had no obvious native equivalent (and what you did), and the one-time manual steps the developer must do (install PostgreSQL, run `scripts/dev-setup`).
