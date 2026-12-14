# Decisions

1. Target .NET 10, matching the reference's modern ASP.NET code and an LTS release. No SDK is installed locally; compilation requires .NET 10 SDK.
2. Use minimal APIs consistently, as in the reference, with endpoint authorization by permission policy.
3. Use PostgreSQL 17 in Compose, EF Core/Npgsql migrations, Identity with Guid keys, and JWT access tokens. The reference schema is not reused because its accounting and route model differs from the workflow.
4. Use the workflow defaults: Small/Medium/Large stores; required GPS and optional address; whole-unit stock; INR; India phone normalization; executives create/read stores and read only own allocations; managers create accounts; prices are per-line with optional standing store price; stock is deducted on assignment; stores/products are deactivated rather than deleted; Android only.
5. The local host lacks .NET SDK, Docker, and Java/Gradle, so acceptance tests requiring those tools cannot be run until they are installed.
