using System.Net.Http.Headers;
using System.Net.Http.Json;
using System.Text.Json;
using System.Text.Json.Nodes;
using Distribution.Api;
using Microsoft.AspNetCore.Hosting;
using Microsoft.AspNetCore.Mvc.Testing;
using Microsoft.Extensions.Configuration;
using Microsoft.Extensions.DependencyInjection;
using Testcontainers.PostgreSql;
using Xunit;

namespace Distribution.IntegrationTests;

[CollectionDefinition("postgres")]
public sealed class PostgresCollection : ICollectionFixture<ApiFixture>;

public sealed class ApiFixture : IAsyncLifetime
{
    private readonly PostgreSqlContainer _postgres = new PostgreSqlBuilder()
        .WithImage("postgres:19.0-alpine3.25")
        .WithDatabase("distribution_tests")
        .WithUsername("test")
        .WithPassword("test")
        .Build();
    private TestApp? _app;
    public HttpClient Manager { get; private set; } = null!;
    public HttpClient Executive { get; private set; } = null!;
    public HttpClient Anonymous { get; private set; } = null!;
    public Guid ExecutiveId { get; private set; }
    public IServiceProvider Services => _app!.Services;

    public async Task InitializeAsync()
    {
        await _postgres.StartAsync();
        _app = new TestApp(_postgres.GetConnectionString());
        Anonymous = _app.CreateClient();
        Manager = _app.CreateClient();
        var login = await Anonymous.PostAsJsonAsync("/api/v1/auth/login", new { userName = "testmanager", password = "ManagerPass123!" });
        login.EnsureSuccessStatusCode();
        Manager.DefaultRequestHeaders.Authorization = new AuthenticationHeaderValue("Bearer", (await Json(login))["accessToken"]!.GetValue<string>());
        var username = "executive_" + Guid.NewGuid().ToString("N")[..12];
        var created = await Manager.PostAsJsonAsync("/api/v1/users", new { fullName = "Test Executive", userName = username, phoneNumber = "+919876543210", password = "ExecutivePass123!", role = "DeliveryExecutive" });
        created.EnsureSuccessStatusCode();
        ExecutiveId = (await Json(created))["id"]!.GetValue<Guid>();
        login = await Anonymous.PostAsJsonAsync("/api/v1/auth/login", new { userName = username, password = "ExecutivePass123!" });
        login.EnsureSuccessStatusCode();
        Executive = _app.CreateClient();
        Executive.DefaultRequestHeaders.Authorization = new AuthenticationHeaderValue("Bearer", (await Json(login))["accessToken"]!.GetValue<string>());
    }

    public async Task DisposeAsync()
    {
        Manager?.Dispose(); Executive?.Dispose(); Anonymous?.Dispose(); _app?.Dispose();
        await _postgres.DisposeAsync();
    }

    public static async Task<JsonNode> Json(HttpResponseMessage response)
        => (await response.Content.ReadFromJsonAsync<JsonNode>())!;

    private sealed class TestApp(string connectionString) : WebApplicationFactory<Program>
    {
        protected override void ConfigureWebHost(IWebHostBuilder builder)
        {
            builder.UseEnvironment("Development");
            builder.ConfigureAppConfiguration((_, config) => config.AddInMemoryCollection(new Dictionary<string, string?>
            {
                ["ConnectionStrings:Distribution"] = connectionString,
                ["Jwt:SigningKey"] = "integration-test-signing-key-over-32-bytes-only",
                ["Jwt:Issuer"] = "distribution-tests",
                ["Jwt:Audience"] = "distribution-tests",
                ["SEED_MANAGER_USERNAME"] = "testmanager",
                ["SEED_MANAGER_PASSWORD"] = "ManagerPass123!"
            }));
        }
    }
}
