# Decisions

1. Target .NET 10, matching the reference's modern ASP.NET code and an LTS release. A workspace-local .NET 10 SDK is available for compilation.
2. Use minimal APIs consistently, as in the reference, with endpoint authorization by permission policy.
3. Use native PostgreSQL 16 or newer with EF Core/Npgsql migrations, Identity with Guid keys, and JWT access tokens. The reference schema is not reused because its accounting and route model differs from the workflow.
4. Use the workflow defaults: Small/Medium/Large stores; required GPS and optional address; whole-unit stock; INR; India phone normalization; executives create/read stores and read only own allocations; managers create accounts; prices are per-line with optional standing store price; stock is deducted on assignment; stores/products are deactivated rather than deleted; Android only.
5. The host initially lacked build toolchains. A .NET 10.0.100 SDK, JDK 17, Android SDK 35, and Gradle 8.10.2 were downloaded to ignored `.tools/` for verification; global installations remain unchanged. The initial .NET solution and Android debug APK built. No emulator or device test was run.
6. The API is a single pragmatic project with entity, EF, and endpoint files rather than separate Domain/Application/Infrastructure assemblies. Domain rules such as price precedence are pure functions and have unit tests. This keeps the initial implementation small but leaves a layering refactor for growth.
7. The initial Android client uses Compose screen state and Hilt-injected services. Full MVVM coverage, offline caching, and the requested third-party chart library are deferred until the device build and core flows can be verified.
8. The previous container-based local setup was removed. Native PostgreSQL and `dotnet run` are the supported development workflow. Bootstrap scripts create the database and user-secrets; integration tests create isolated native databases.

9. Bundle Leaflet 1.9.4 and the MIT-licensed leaflet-rotate 0.2.4 plugin with the Android app. Public OpenStreetMap raster tiles are for development and light use. For production volume, configure a hosted or self-hosted provider with Gradle properties `mapTileUrl`, `mapAttribution`, and `mapContact`. The WebView identifies the app on requests, uses normal HTTP caching and requests only visible map tiles. [OpenStreetMap tile usage policy](https://operations.osmfoundation.org/policies/tiles/)

10. Home shows My Deliveries to users with `allocations.read_own` who lack `allocations.read`. Users with all-allocation access open Allocations. Both APIs enforce their original authorization policies. Support sharing and clearing are available through Profile → Support.
