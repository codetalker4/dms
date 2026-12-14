# Distribution API (.NET 10)

Start PostgreSQL 17 with `docker compose up -d` from the repository root. Export the variables listed in the root `.env.example` with private values (`.env` files are not loaded automatically). From `backend/`, run `dotnet restore Distribution.sln`, `dotnet test Distribution.sln`, then `dotnet run --project Distribution.Api --urls http://localhost:8080`. The API applies its EF migration and seeds permissions, roles, and the optional Manager account at startup. Swagger is available in Development at `/swagger`; health is at `/health`.

The project targets .NET 10. Build and six unit tests passed using a locally installed .NET 10 SDK. Migration application and API integration tests remain unverified because Docker/PostgreSQL are unavailable in this workspace.
