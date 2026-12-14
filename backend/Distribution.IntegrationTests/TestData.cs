using System.Net.Http.Json;
using Xunit;

namespace Distribution.IntegrationTests;

internal static class TestData
{
    public static async Task<Guid> Product(ApiFixture f, int quantity, decimal price)
    {
        var sku = "SKU-" + Guid.NewGuid().ToString("N")[..12].ToUpperInvariant();
        using var response = await f.Manager.PostAsJsonAsync("/api/v1/products", new { sku, name = "Test product", unitOfMeasure = "pcs", quantity, price });
        Assert.Equal(System.Net.HttpStatusCode.Created, response.StatusCode);
        return (await ApiFixture.Json(response))["id"]!.GetValue<Guid>();
    }

    public static async Task<Guid> Store(ApiFixture f)
    {
        var phone = "+91" + Random.Shared.NextInt64(6000000000, 9999999999);
        using var response = await f.Manager.PostAsJsonAsync("/api/v1/stores", new { name = "Test store " + Guid.NewGuid().ToString("N")[..8], sizeCategory = "Small", phoneNumber = phone, latitude = 12.9716, longitude = 77.5946, gpsAccuracyMeters = 5 });
        Assert.Equal(System.Net.HttpStatusCode.Created, response.StatusCode);
        return (await ApiFixture.Json(response))["id"]!.GetValue<Guid>();
    }

    public static async Task<Guid> Allocation(ApiFixture f, Guid productId, params (Guid storeId, int quantity, decimal? price, bool remember)[] stops)
    {
        var body = new
        {
            deliveryExecutiveId = f.ExecutiveId,
            deliveryDate = DateOnly.FromDateTime(DateTime.UtcNow.AddDays(1)),
            stops = stops.Select((s, i) => new { storeId = s.storeId, sequence = i + 1,
                items = new[] { new { productId, quantity = s.quantity, unitPrice = s.price, saveAsStorePrice = s.remember } } }).ToArray()
        };
        using var response = await f.Manager.PostAsJsonAsync("/api/v1/allocations", body);
        Assert.Equal(System.Net.HttpStatusCode.Created, response.StatusCode);
        return (await ApiFixture.Json(response))["id"]!.GetValue<Guid>();
    }
}
