using System.Net;
using System.Net.Http.Json;
using Distribution.Api;
using Microsoft.EntityFrameworkCore;
using Microsoft.Extensions.DependencyInjection;
using Xunit;

namespace Distribution.IntegrationTests;

[Collection("postgres")]
public sealed class AllocationTests(ApiFixture fixture)
{
    [Fact]
    public async Task Price_override_persists_without_changing_default_and_snapshot_survives_price_change()
    {
        var product = await TestData.Product(fixture, 20, 100m);
        var store = await TestData.Store(fixture);
        var allocation = await TestData.Allocation(fixture, product, (store, 3, 85m, true));
        await using var scope = fixture.Services.CreateAsyncScope();
        var db = scope.ServiceProvider.GetRequiredService<DistributionDb>();
        var item = await db.AllocationItems.SingleAsync(x => x.ProductId == product);
        Assert.Equal(100m, item.DefaultPriceSnapshot);
        Assert.Equal(85m, item.UnitPrice);
        Assert.True(item.IsPriceOverridden);
        Assert.Equal(100m, (await db.Products.SingleAsync(x => x.Id == product)).DefaultPrice);
        Assert.Equal(85m, (await db.StoreProductPrices.SingleAsync(x => x.ProductId == product && x.StoreId == store)).Price);

        using var update = await fixture.Manager.PutAsJsonAsync($"/api/v1/products/{product}", new { name = "Test product", unitOfMeasure = "pcs", defaultPrice = 120m });
        Assert.Equal(HttpStatusCode.OK, update.StatusCode);
        using var preview = await fixture.Manager.GetAsync($"/api/v1/allocations/pricing-preview?storeId={store}&productId={product}");
        preview.EnsureSuccessStatusCode();
        Assert.Equal(85m, (await ApiFixture.Json(preview))["effectivePrice"]!.GetValue<decimal>());
        var next = await TestData.Allocation(fixture, product, (store, 1, null, false));
        var lines = await db.AllocationItems.AsNoTracking().Where(x => x.StopId == db.AllocationStops.Single(s => s.AllocationId == next).Id).ToListAsync();
        Assert.Single(lines);
        Assert.Equal(120m, lines[0].DefaultPriceSnapshot);
        Assert.Equal(85m, lines[0].UnitPrice);
        await db.Entry(item).ReloadAsync();
        Assert.Equal(100m, item.DefaultPriceSnapshot);
        Assert.Equal(85m, item.UnitPrice);
        Assert.NotEqual(allocation, next);
    }

    [Fact]
    public async Task Assign_and_cancel_write_balanced_stock_history()
    {
        var product = await TestData.Product(fixture, 10, 50m);
        var first = await TestData.Store(fixture);
        var second = await TestData.Store(fixture);
        var allocation = await TestData.Allocation(fixture, product, (first, 2, null, false), (second, 3, null, false));
        using var assign = await fixture.Manager.PostAsync($"/api/v1/allocations/{allocation}/assign", null);
        Assert.Equal(HttpStatusCode.OK, assign.StatusCode);
        await CheckStock(product, 5, StockChangeType.Allocation, -5, allocation);
        using var cancel = await fixture.Manager.PostAsync($"/api/v1/allocations/{allocation}/cancel", null);
        Assert.Equal(HttpStatusCode.OK, cancel.StatusCode);
        await CheckStock(product, 10, StockChangeType.AllocationReversal, 5, allocation);
    }

    [Fact]
    public async Task Shortfall_across_stops_rejects_without_stock_change()
    {
        var product = await TestData.Product(fixture, 5, 50m);
        var allocation = await TestData.Allocation(fixture, product, (await TestData.Store(fixture), 3, null, false), (await TestData.Store(fixture), 3, null, false));
        using var response = await fixture.Manager.PostAsync($"/api/v1/allocations/{allocation}/assign", null);
        Assert.Equal(HttpStatusCode.Conflict, response.StatusCode);
        var shortfall = (await ApiFixture.Json(response))["shortfalls"]!.AsArray();
        Assert.Single(shortfall);
        Assert.Equal(6, shortfall[0]!["requested"]!.GetValue<int>());
        Assert.Equal(5, shortfall[0]!["available"]!.GetValue<int>());
        await using var scope = fixture.Services.CreateAsyncScope();
        var db = scope.ServiceProvider.GetRequiredService<DistributionDb>();
        Assert.Equal(5, (await db.Products.SingleAsync(p => p.Id == product)).QuantityOnHand);
        Assert.Empty(await db.ProductStockHistory.Where(h => h.ProductId == product && h.ChangeType == StockChangeType.Allocation).ToListAsync());
    }

    [Fact]
    public async Task Competing_assignments_cannot_oversell()
    {
        var product = await TestData.Product(fixture, 5, 50m);
        var store = await TestData.Store(fixture);
        var first = await TestData.Allocation(fixture, product, (store, 4, null, false));
        var second = await TestData.Allocation(fixture, product, (store, 4, null, false));
        var responses = await Task.WhenAll(
            fixture.Manager.PostAsync($"/api/v1/allocations/{first}/assign", null),
            fixture.Manager.PostAsync($"/api/v1/allocations/{second}/assign", null));
        try
        {
            Assert.Single(responses, r => r.StatusCode == HttpStatusCode.OK);
            Assert.Single(responses, r => r.StatusCode == HttpStatusCode.Conflict);
            await using var scope = fixture.Services.CreateAsyncScope();
            var db = scope.ServiceProvider.GetRequiredService<DistributionDb>();
            Assert.Equal(1, (await db.Products.SingleAsync(p => p.Id == product)).QuantityOnHand);
            Assert.Single(await db.ProductStockHistory.Where(h => h.ProductId == product && h.ChangeType == StockChangeType.Allocation).ToListAsync());
        }
        finally { foreach (var response in responses) response.Dispose(); }
    }

    [Fact]
    public async Task Executive_sees_only_assigned_allocations_for_self()
    {
        var product = await TestData.Product(fixture, 10, 20m);
        var store = await TestData.Store(fixture);
        var own = await TestData.Allocation(fixture, product, (store, 1, null, false));
        var draft = await TestData.Allocation(fixture, product, (store, 1, null, false));
        using var assign = await fixture.Manager.PostAsync($"/api/v1/allocations/{own}/assign", null);
        Assert.Equal(HttpStatusCode.OK, assign.StatusCode);
        using var list = await fixture.Executive.GetAsync("/api/v1/me/allocations");
        list.EnsureSuccessStatusCode();
        var ids = (await ApiFixture.Json(list))["items"]!.AsArray().Select(x => x!["id"]!.GetValue<Guid>()).ToArray();
        Assert.Contains(own, ids);
        Assert.DoesNotContain(draft, ids);
        using var hidden = await fixture.Executive.GetAsync($"/api/v1/me/allocations/{draft}");
        Assert.Equal(HttpStatusCode.NotFound, hidden.StatusCode);
    }

    private async Task CheckStock(Guid productId, int expectedQuantity, StockChangeType type, int delta, Guid allocationId)
    {
        await using var scope = fixture.Services.CreateAsyncScope();
        var db = scope.ServiceProvider.GetRequiredService<DistributionDb>();
        Assert.Equal(expectedQuantity, (await db.Products.SingleAsync(p => p.Id == productId)).QuantityOnHand);
        var history = await db.ProductStockHistory.SingleAsync(h => h.ProductId == productId && h.ChangeType == type);
        Assert.Equal(delta, history.QuantityDelta);
        Assert.Equal(expectedQuantity, history.QuantityAfter);
        Assert.Equal(allocationId, history.ReferenceId);
    }
}
