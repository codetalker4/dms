using System.Net;
using System.Net.Http.Json;
using System.Text;
using Distribution.Api;
using Microsoft.EntityFrameworkCore;
using Microsoft.Extensions.DependencyInjection;
using Xunit;

namespace Distribution.IntegrationTests;

[Collection("postgres")]
public sealed class DiagnosticsTests(ApiFixture fixture)
{
    [Fact]
    public async Task Authentication_rejection_has_a_safe_problem_and_matching_request_reference()
    {
        using var client = fixture.CreateClient();
        using var response = await client.PostAsJsonAsync("/api/v1/auth/login",
            new {userName = "missing_test_account", password = "example-invalid-password"});
        Assert.Equal(HttpStatusCode.Unauthorized, response.StatusCode);
        Assert.Equal("application/problem+json", response.Content.Headers.ContentType?.MediaType);
        var problem = await ApiFixture.Json(response);
        var requestId = response.Headers.GetValues("X-Request-ID").Single();
        Assert.True(Guid.TryParseExact(requestId, "N", out _));
        Assert.Equal(requestId, problem["requestId"]!.GetValue<string>());
        Assert.Equal("credentials_rejected", problem["code"]!.GetValue<string>());
        Assert.DoesNotContain("example-invalid-password", problem.ToJsonString());
    }

    [Fact]
    public async Task Diagnostic_retries_are_deduplicated_and_invalid_events_are_rejected()
    {
        var id = Guid.NewGuid();
        var valid = new ApiDiagnostics.ClientDiagnostic(id, DateTimeOffset.UtcNow, "0.1",
            "sign_in", "unreachable", null, null);
        foreach (var attempt in Enumerable.Range(0, 2))
        {
            using var response = await fixture.Anonymous.PostAsJsonAsync("/api/v1/diagnostics/events", new[] {valid});
            Assert.Equal(HttpStatusCode.NoContent, response.StatusCode);
        }
        using var scope = fixture.Services.CreateScope();
        var db = scope.ServiceProvider.GetRequiredService<DistributionDb>();
        var counts = await db.Database.SqlQuery<long>($"SELECT count(*) AS \"Value\" FROM client_diagnostics WHERE id={id}").ToListAsync();
        Assert.Equal(1L, counts.Single());

        using var invalid = await fixture.Anonymous.PostAsJsonAsync("/api/v1/diagnostics/events",
            new[] {valid with {Code = "raw error containing sensitive information"}});
        Assert.Equal(HttpStatusCode.BadRequest, invalid.StatusCode);
        using var oversized = await fixture.Anonymous.PostAsync("/api/v1/diagnostics/events",
            new StringContent(new string('x', 32769), Encoding.UTF8, "application/json"));
        Assert.Equal(HttpStatusCode.RequestEntityTooLarge, oversized.StatusCode);
    }

    [Fact]
    public async Task Validation_fields_and_readiness_have_distinct_responses()
    {
        using var response = await fixture.Manager.PostAsJsonAsync("/api/v1/stores",
            new {name = "", sizeCategory = "Small", phoneNumber = "invalid", latitude = 0, longitude = 0, gpsAccuracyMeters = 1});
        Assert.Equal(HttpStatusCode.BadRequest, response.StatusCode);
        var problem = await ApiFixture.Json(response);
        Assert.Equal("validation_failed", problem["code"]!.GetValue<string>());
        Assert.NotNull(problem["errors"]?["location"]);

        using var ready = await fixture.Anonymous.GetAsync("/health/ready");
        Assert.Equal(HttpStatusCode.OK, ready.StatusCode);
        Assert.Equal("ready", (await ApiFixture.Json(ready))["status"]!.GetValue<string>());
    }
}
