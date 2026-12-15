# Distribution API (.NET 10)

Install local PostgreSQL, then run `scripts/dev-setup` from the repository root to create the database, configure user-secrets, migrate, and seed. Start with `scripts/run-api`. Swagger is available in Development at `/swagger`; health is at `/health`. See the root README for platform-specific commands and test database setup.

The project targets .NET 10. Run `dotnet test backend/Distribution.sln` with `TEST_DB_CONNECTION` set for integration tests.
