using System.Net;
using System.Net.Http.Json;
using Xunit;

namespace Distribution.IntegrationTests;

[Collection("postgres")]
public class MapTests(ApiFixture fixture)
{
    [Fact]
    public async Task Unset_point_is_a_normal_state_and_executives_cannot_change_it()
    {
        foreach (var client in new[] { fixture.Executive, fixture.Manager })
            Assert.Equal(HttpStatusCode.NoContent, (await client.GetAsync("/api/v1/dispatch-point")).StatusCode);
        var point = new { latitude = 12.96, longitude = 77.58 };
        Assert.Equal(HttpStatusCode.Forbidden, (await fixture.Executive.PutAsJsonAsync("/api/v1/dispatch-point", point)).StatusCode);
        Assert.Equal(HttpStatusCode.OK, (await fixture.Manager.PutAsJsonAsync("/api/v1/dispatch-point", point)).StatusCode);
        var saved = await ApiFixture.Json(await fixture.Executive.GetAsync("/api/v1/dispatch-point"));
        Assert.Equal(point.latitude, saved["latitude"]!.GetValue<double>());
    }

    [Fact]
    public async Task Assigned_page_contains_map_coordinates_and_other_executives_get_an_empty_page()
    {
        var store = await TestData.Store(fixture);
        var product = await TestData.Product(fixture, 4, 10);
        var id = await TestData.Allocation(fixture, product, (store, 1, null, false));
        (await fixture.Manager.PostAsync($"/api/v1/allocations/{id}/assign", null)).EnsureSuccessStatusCode();
        foreach (var (client, path) in new[] { (fixture.Executive, "/api/v1/me/allocations"), (fixture.Manager, "/api/v1/allocations") })
        {
            var page = await ApiFixture.Json(await client.GetAsync(path + "?pageSize=100"));
            var row = Assert.Single(page["items"]!.AsArray(), a => a!["id"]!.GetValue<Guid>() == id);
            Assert.Equal(1, row!["totalQuantity"]!.GetValue<long>());
            Assert.Equal("Test Executive", row["executiveName"]!.GetValue<string>());
            var pin = Assert.Single(row!["stops"]!.AsArray());
            Assert.False(string.IsNullOrEmpty(pin!["phoneNumber"]!.GetValue<string>()));
            Assert.Equal(12.9716, pin!["latitude"]!.GetValue<double>());
            Assert.Equal(77.5946, pin["longitude"]!.GetValue<double>());
        }
        var own = await fixture.Manager.GetAsync("/api/v1/me/allocations");
        Assert.Equal(HttpStatusCode.OK, own.StatusCode);
        Assert.Empty((await ApiFixture.Json(own))["items"]!.AsArray());
        var empty = await fixture.Manager.GetAsync("/api/v1/allocations?date=2000-01-01");
        Assert.Equal(HttpStatusCode.OK, empty.StatusCode);
        Assert.Empty((await ApiFixture.Json(empty))["items"]!.AsArray());
    }
}
