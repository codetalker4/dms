# Distribution Management System

Native Android client and ASP.NET Core API for stores, inventory, reports, and delivery allocation. PostgreSQL is the system of record.

## Prerequisites

- .NET 10 SDK
- Docker Desktop with Compose
- Android Studio with Android SDK 35 and JDK 17

## Local setup

1. Copy `.env.example` to `.env`. Replace the database password, JWT signing key, and manager password with unique local values. Use a JWT key of at least 32 characters. Keep `.env` private.
2. In a shell that loads `.env` into environment variables, run `docker compose up -d`.
3. Run `dotnet restore backend/Distribution.sln`, then `dotnet run --project backend/Distribution.Api --urls http://localhost:8080`. The API applies its committed EF migration and seeds roles and permissions at startup.
4. Open `mobile/` in Android Studio, sync Gradle, and run the debug app in an emulator. The emulator reaches the host API at `http://10.0.2.2:8080`.
5. Sign in with the manager credentials from `.env`.

PowerShell can load `.env` for this local session with `Get-Content .env | Where-Object { $_ -match '^[^#=]+=' } | ForEach-Object { $parts = $_ -split '=',2; [Environment]::SetEnvironmentVariable($parts[0],$parts[1]) }`.

## Tests

Run `dotnet test backend/Distribution.sln`. In `mobile/`, run `./gradlew test assembleDebug` (or `gradlew.bat` on Windows).

## Secrets and connectors

Local development requires no third-party connector or API key. The JWT signing key, database password, and initial manager password are private local secrets configured through `.env`. Android's fused location provider does not need a Google Maps key for capture. Production needs a hosted PostgreSQL instance and HTTPS endpoint, with their credentials supplied through deployment configuration.

See [the audit](docs/AUDIT.md), [decisions](docs/DECISIONS.md), and [API summary](docs/API.md) for implementation details.
