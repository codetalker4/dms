using System.Net;
using System.Net.Http.Json;
using Distribution.Api;
using Microsoft.EntityFrameworkCore;
using Microsoft.Extensions.DependencyInjection;
using Npgsql;
using Xunit;

namespace Distribution.IntegrationTests;

[Collection("postgres")]
public sealed class MigrationAndAuthorizationTests(ApiFixture fixture)
{
    [Fact]
    public async Task Empty_database_is_migrated_and_roles_and_permissions_are_seeded()
    {
        await using var scope = fixture.Services.CreateAsyncScope();
        var db = scope.ServiceProvider.GetRequiredService<DistributionDb>();
        Assert.Contains("202612140001_Initial", await db.Database.GetAppliedMigrationsAsync());
        Assert.Equal(2, await db.Roles.CountAsync());
        Assert.Equal(Permissions.All.Length, await db.Permissions.CountAsync());
        var managerId = (await db.Roles.SingleAsync(r => r.Name == "Manager")).Id;
        var executiveId = (await db.Roles.SingleAsync(r => r.Name == "DeliveryExecutive")).Id;
        Assert.Equal(Permissions.All.Length, await db.RolePermissions.CountAsync(x => x.RoleId == managerId));
        Assert.Equal(Permissions.Executive.Length, await db.RolePermissions.CountAsync(x => x.RoleId == executiveId));
    }

    public static IEnumerable<object[]> Routes()
    {
        const string id = "00000000-0000-0000-0000-000000000001";
        string[] managerOnly =
        [
            "POST /api/v1/users", "GET /api/v1/users", $"PATCH /api/v1/users/{id}/status", $"POST /api/v1/users/{id}/reset-password",
            $"PUT /api/v1/stores/{id}", $"PATCH /api/v1/stores/{id}/status",
            "POST /api/v1/products", "GET /api/v1/products", $"GET /api/v1/products/{id}", $"PUT /api/v1/products/{id}",
            $"POST /api/v1/products/{id}/stock-adjustments", $"PATCH /api/v1/products/{id}/status",
            "GET /api/v1/reports/inventory-summary", $"GET /api/v1/reports/products/{id}/quantity-history",
            $"GET /api/v1/reports/products/{id}/price-history", $"GET /api/v1/reports/products/{id}/export?type=quantity&format=csv",
            "POST /api/v1/allocations", "GET /api/v1/allocations", $"GET /api/v1/allocations/{id}",
            $"PUT /api/v1/allocations/{id}", $"POST /api/v1/allocations/{id}/assign", $"POST /api/v1/allocations/{id}/cancel",
            $"PUT /api/v1/products/{id}/image", $"DELETE /api/v1/products/{id}/image",
            $"PUT /api/v1/users/{id}/image", $"DELETE /api/v1/users/{id}/image",
            "GET /api/v1/deliveries", $"POST /api/v1/deliveries/{id}/void",
            "GET /api/v1/reports/deliveries", "GET /api/v1/reports/deliveries/options", "GET /api/v1/reports/deliveries/export",
            $"GET /api/v1/allocations/pricing-preview?storeId={id}&productId={id}"
        ];
        foreach (var route in managerOnly) yield return [route, true];
        foreach (var route in new[] { "POST /api/v1/stores", "GET /api/v1/stores", $"GET /api/v1/stores/{id}",
            $"PUT /api/v1/stores/{id}/image", $"DELETE /api/v1/stores/{id}/image", "PUT /api/v1/me/image",
            "DELETE /api/v1/me/image", $"GET /api/v1/images/{id}", $"GET /api/v1/deliveries/catalog?storeId={id}",
            $"POST /api/v1/stores/{id}/deliveries", $"GET /api/v1/stores/{id}/deliveries",
            "GET /api/v1/me/store-deliveries", $"GET /api/v1/deliveries/{id}",
            "GET /api/v1/me/allocations", $"GET /api/v1/me/allocations/{id}", "GET /api/v1/auth/me", "POST /api/v1/auth/logout" })
            yield return [route, false];
    }

    [Theory]
    [MemberData(nameof(Routes))]
    public async Task Permission_matrix(string route, bool managerOnly)
    {
        var split = route.Split(' ', 2);
        async Task<HttpResponseMessage> Send(HttpClient client)
        {
            using var request = new HttpRequestMessage(new HttpMethod(split[0]), split[1]);
            if (split[0] is "POST" or "PUT" or "PATCH") request.Content = JsonContent.Create(new { });
            return await client.SendAsync(request);
        }
        using var anonymous = await Send(fixture.Anonymous);
        Assert.Equal(HttpStatusCode.Unauthorized, anonymous.StatusCode);
        using var executive = await Send(fixture.Executive);
        if (managerOnly) Assert.Equal(HttpStatusCode.Forbidden, executive.StatusCode);
        else { Assert.NotEqual(HttpStatusCode.Unauthorized, executive.StatusCode); Assert.NotEqual(HttpStatusCode.Forbidden, executive.StatusCode); }
        using var manager = await Send(fixture.Manager);
        Assert.NotEqual(HttpStatusCode.Unauthorized, manager.StatusCode);
        Assert.NotEqual(HttpStatusCode.Forbidden, manager.StatusCode);
    }

    [Fact]
    public async Task Direct_sql_cannot_change_sku()
    {
        var product = await TestData.Product(fixture, 5, 12.50m);
        await using var scope = fixture.Services.CreateAsyncScope();
        var db = scope.ServiceProvider.GetRequiredService<DistributionDb>();
        await using var connection = new NpgsqlConnection(db.Database.GetConnectionString());
        await connection.OpenAsync();
        await using var command = new NpgsqlCommand("UPDATE products SET sku = @sku WHERE id = @id", connection);
        command.Parameters.AddWithValue("sku", "CHANGED-SKU");
        command.Parameters.AddWithValue("id", product);
        var error = await Assert.ThrowsAsync<PostgresException>(() => command.ExecuteNonQueryAsync());
        Assert.Equal("P0001", error.SqlState);
        Assert.Contains("SKU is immutable", error.MessageText);
    }

    [Fact]
    public async Task Product_api_rejects_sku_edits_and_history_tracks_successful_changes()
    {
        var product = await TestData.Product(fixture, 10, 25m);
        using var rejected = await fixture.Manager.PutAsJsonAsync($"/api/v1/products/{product}", new { sku = "OTHER", name = "Test product", unitOfMeasure = "pcs", defaultPrice = 30m });
        Assert.Equal(HttpStatusCode.BadRequest, rejected.StatusCode);
        using var update = await fixture.Manager.PutAsJsonAsync($"/api/v1/products/{product}", new { name = "Test product", unitOfMeasure = "pcs", defaultPrice = 30m });
        Assert.Equal(HttpStatusCode.OK, update.StatusCode);
        using var adjustment = await fixture.Manager.PostAsJsonAsync($"/api/v1/products/{product}/stock-adjustments", new { delta = -3, reason = "Test adjustment" });
        Assert.Equal(HttpStatusCode.OK, adjustment.StatusCode);
        using var negative = await fixture.Manager.PostAsJsonAsync($"/api/v1/products/{product}/stock-adjustments", new { delta = -100, reason = "Too much" });
        Assert.Equal(HttpStatusCode.Conflict, negative.StatusCode);
        await using var scope = fixture.Services.CreateAsyncScope();
        var db = scope.ServiceProvider.GetRequiredService<DistributionDb>();
        Assert.Equal(7, (await db.Products.SingleAsync(p => p.Id == product)).QuantityOnHand);
        var stock = await db.ProductStockHistory.Where(h => h.ProductId == product).OrderBy(h => h.CreatedAt).ToListAsync();
        Assert.Equal(2, stock.Count);
        Assert.Contains(stock, h => h.ChangeType == StockChangeType.Initial && h.QuantityAfter == 10);
        Assert.Contains(stock, h => h.ChangeType == StockChangeType.Adjustment && h.QuantityDelta == -3 && h.QuantityAfter == 7);
        var prices = await db.ProductPriceHistory.Where(h => h.ProductId == product).ToListAsync();
        Assert.Equal(2, prices.Count);
        Assert.Contains(prices, h => h.OldPrice is null && h.NewPrice == 25m);
        Assert.Contains(prices, h => h.OldPrice == 25m && h.NewPrice == 30m);
    }
}
