using System.Net.Http.Headers;
using System.Net.Http.Json;
using System.Text.Json;
using System.Text.Json.Nodes;
using Distribution.Api;
using Microsoft.AspNetCore.DataProtection;
using Microsoft.AspNetCore.Builder;
using Microsoft.AspNetCore.Hosting;
using Microsoft.AspNetCore.Mvc.Testing;
using Microsoft.Extensions.Configuration;
using Microsoft.Extensions.DependencyInjection;
using Npgsql;
using Xunit;

namespace Distribution.IntegrationTests;

[CollectionDefinition("postgres")]
public sealed class PostgresCollection : ICollectionFixture<ApiFixture>;

public sealed class ApiFixture : IAsyncLifetime
{
    private string? _databaseName;
    private string? _serverConnection;
    private TestApp? _app;
    public HttpClient Manager { get; private set; } = null!;
    public HttpClient Executive { get; private set; } = null!;
    public HttpClient Anonymous { get; private set; } = null!;
    public Guid ExecutiveId { get; private set; }
    private int _testClientNumber;
    public HttpClient CreateClient()
    {
        var client = _app!.CreateClient();
        var number = Interlocked.Increment(ref _testClientNumber);
        client.DefaultRequestHeaders.Add("X-Integration-Test-IP", $"192.0.2.{number}");
        return client;
    }
    public IServiceProvider Services => _app!.Services;

    public async Task InitializeAsync()
    {
        _serverConnection = Environment.GetEnvironmentVariable("TEST_DB_CONNECTION")
            ?? new ConfigurationBuilder().AddUserSecrets<Program>().Build().GetConnectionString("Test");
        if(string.IsNullOrWhiteSpace(_serverConnection))
            throw new InvalidOperationException("TEST_DB_CONNECTION is not set. Set it to Host=localhost;Port=5432;Username=distribution_app;Password=... without a Database value, or set ConnectionStrings:Test in API user-secrets.");
        try {
        var builder = new NpgsqlConnectionStringBuilder(_serverConnection);
        builder.Database = "postgres";
        await using (var admin = new NpgsqlConnection(builder.ConnectionString)) {
            await admin.OpenAsync();
            _databaseName = "distribution_test_" + Guid.NewGuid().ToString("N");
            await using var create = new NpgsqlCommand($"CREATE DATABASE {_databaseName}",admin);
            await create.ExecuteNonQueryAsync();
        }
        builder.Database = _databaseName;
        _app = new TestApp(builder.ConnectionString);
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
        } catch {
            await DisposeAsync();
            throw;
        }
    }

    public async Task DisposeAsync()
    {
        Manager?.Dispose(); Executive?.Dispose(); Anonymous?.Dispose(); _app?.Dispose();
        if(_databaseName is not null && _serverConnection is not null) {
            var builder = new NpgsqlConnectionStringBuilder(_serverConnection) { Database = "postgres" };
            await using var admin = new NpgsqlConnection(builder.ConnectionString);
            await admin.OpenAsync();
            await using var drop = new NpgsqlCommand($"DROP DATABASE IF EXISTS {_databaseName} WITH (FORCE)",admin);
            await drop.ExecuteNonQueryAsync();
            _databaseName = null;
        }
    }

    public static async Task<JsonNode> Json(HttpResponseMessage response)
        => (await response.Content.ReadFromJsonAsync<JsonNode>())!;

    private sealed class TestApp(string connectionString) : WebApplicationFactory<Program>
    {
        protected override void ConfigureWebHost(IWebHostBuilder builder)
        {
            builder.UseEnvironment("Development");
            builder.ConfigureServices(services =>
            {
                services.AddDataProtection().UseEphemeralDataProtectionProvider();
                services.AddSingleton<IStartupFilter, TestClientAddress>();
            });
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

    private sealed class TestClientAddress : IStartupFilter
    {
        public Action<IApplicationBuilder> Configure(Action<IApplicationBuilder> next) => app =>
        {
            app.Use(async (context, continuation) =>
            {
                if (System.Net.IPAddress.TryParse(context.Request.Headers["X-Integration-Test-IP"], out var address))
                    context.Connection.RemoteIpAddress = address;
                await continuation();
            });
            next(app);
        };
    }
}
