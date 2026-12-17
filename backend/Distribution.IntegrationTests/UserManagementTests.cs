using System.Net;
using System.Net.Http.Json;
using System.Text.Json.Nodes;
using Xunit;

namespace Distribution.IntegrationTests;

[Collection("postgres")]
public sealed class UserManagementTests(ApiFixture fixture)
{
    [Fact]
    public async Task Missing_role_is_rejected_and_managers_can_be_created_and_deactivated()
    {
        using var initialList = await fixture.Manager.GetAsync("/api/v1/users?role=Manager");
        initialList.EnsureSuccessStatusCode();
        var seedId = (await ApiFixture.Json(initialList))["items"]!.AsArray().Single()!["id"]!.GetValue<Guid>();
        using var lastManager = await fixture.Manager.PatchAsJsonAsync($"/api/v1/users/{seedId}/status", new { isActive = false });
        Assert.Equal(HttpStatusCode.Conflict, lastManager.StatusCode);

        var username = "manager_" + Guid.NewGuid().ToString("N")[..12];
        var user = new { fullName = "New Manager", userName = username, phoneNumber = "+919876543210", password = "ManagerPass123!" };

        using var missingRole = await fixture.Manager.PostAsJsonAsync("/api/v1/users", user);
        Assert.Equal(HttpStatusCode.BadRequest, missingRole.StatusCode);

        using var created = await fixture.Manager.PostAsJsonAsync("/api/v1/users", new { user.fullName, user.userName, user.phoneNumber, user.password, role = "Manager" });
        Assert.Equal(HttpStatusCode.Created, created.StatusCode);
        var id = (await ApiFixture.Json(created))["id"]!.GetValue<Guid>();

        using var listed = await fixture.Manager.GetAsync("/api/v1/users?role=Manager");
        listed.EnsureSuccessStatusCode();
        var rows = (await ApiFixture.Json(listed))["items"]!.AsArray();
        var row = Assert.Single(rows, item => item!["id"]!.GetValue<Guid>() == id);
        Assert.Contains("Manager", row!["roles"]!.AsArray().Select(x => x!.GetValue<string>()));

        using var login = await fixture.Anonymous.PostAsJsonAsync("/api/v1/auth/login", new { userName = username, password = user.password });
        Assert.Equal(HttpStatusCode.OK, login.StatusCode);

        using var deactivated = await fixture.Manager.PatchAsJsonAsync($"/api/v1/users/{id}/status", new { isActive = false });
        Assert.Equal(HttpStatusCode.NoContent, deactivated.StatusCode);
        using var blocked = await fixture.Anonymous.PostAsJsonAsync("/api/v1/auth/login", new { userName = username, password = user.password });
        Assert.Equal(HttpStatusCode.Unauthorized, blocked.StatusCode);
    }
}
