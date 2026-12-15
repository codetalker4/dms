# Native run changes

## Docker dependencies found

- [x] `docker-compose.yml` started PostgreSQL and supplied database credentials. It was deleted; `scripts/db/` now bootstraps a native instance.
- [x] The API had no checked-in appsettings or launch profile. Both now exist, with private values in user-secrets.
- [x] `Program.cs` migrated and seeded on every startup. It now does so only in Development with the configuration flag enabled.
- [x] Android debug, `mobile/README.md`, and `scripts/seed-demo.ps1` used port 8080. They now use 5080; debug accepts configured device addresses.
- [x] Integration tests required Testcontainers. They now create a unique database on native PostgreSQL; CI starts PostgreSQL directly.
- [x] `WORKFLOW.md`, the READMEs, and historical docs described a container-based setup. They now describe native setup.

Discovery found no Dockerfile, container entrypoint, container-only filesystem path, or Docker-specific hostname in the API source. The existing API key is `ConnectionStrings:Distribution`; it will be kept.

## Files changed

- Deleted: `docker-compose.yml`.
- Added: `scripts/db/{init,drop}.sql`, `scripts/db/{setup,reset}.{sh,ps1}`, `scripts/{dev-setup,run-api,test}.{sh,ps1}`, API appsettings and launch profile, `.gitattributes`.
- Changed: `.env.example`, `.gitignore`, API project and startup, integration fixture and project, CI workflow, Android Gradle and debug network config, seed demo port, `README.md`, `backend/README.md`, `mobile/README.md`, `WORKFLOW.md`, `docs/AUDIT.md`, `docs/DECISIONS.md`.
- Native replacement for startup order: bounded Npgsql retry and clear connection error. Startup migration and seed are gated to Development.
- Native replacement for test isolation: a unique database per integration fixture, dropped in disposal.
- The old database held in an existing developer environment is not transferred automatically. Export and restore it manually if needed; restoring over the target destroys its data.
