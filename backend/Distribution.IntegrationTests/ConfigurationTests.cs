using Distribution.Api;
using System.Net;
using Microsoft.AspNetCore.Hosting;
using Microsoft.AspNetCore.Mvc.Testing;
using Microsoft.Extensions.Configuration;
using Xunit;

namespace Distribution.IntegrationTests;

public sealed class ConfigurationTests
{
    [Fact]
    public async Task Test_host_uses_injected_configuration_at_startup()
    {
        using var app = new WebApplicationFactory<Program>().WithWebHostBuilder(builder =>
        {
            builder.UseEnvironment("Development");
            builder.ConfigureAppConfiguration((_, config) => config.AddInMemoryCollection(new Dictionary<string, string?>
            {
                ["ConnectionStrings:Distribution"] = "Host=localhost;Database=unused",
                ["Jwt:SigningKey"] = "integration-test-signing-key-over-32-bytes-only",
                ["Jwt:Issuer"] = "configuration-test",
                ["Jwt:Audience"] = "configuration-test",
                ["Database:MigrateOnStartup"] = "false"
            }));
        });
        using var client = app.CreateClient();

        var response = await client.GetAsync("/health");

        response.EnsureSuccessStatusCode();
        var protectedResponse = await client.GetAsync("/api/v1/auth/me");
        Assert.Equal(HttpStatusCode.Unauthorized, protectedResponse.StatusCode);
    }
}
