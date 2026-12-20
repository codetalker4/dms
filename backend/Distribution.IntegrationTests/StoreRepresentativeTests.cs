using System.Net;
using System.Net.Http.Json;
using Distribution.Api;
using Xunit;

namespace Distribution.IntegrationTests;

[Collection("postgres")]
public sealed class StoreRepresentativeTests(ApiFixture fixture)
{
    [Fact]
    public async Task Representative_can_be_added_edited_and_cleared_and_legacy_updates_preserve_it()
    {
        var input = new StoreEndpoints.StoreInput($"Test store {Guid.NewGuid():N}", StoreSize.Small,
            null, $"+91{Random.Shared.NextInt64(6000000000,9999999999)}", 12.97, 77.59, 5,
            RepresentativeName: "  Samira Rao  ");
        using var create = await fixture.Executive.PostAsJsonAsync("/api/v1/stores", input);
        Assert.Equal(HttpStatusCode.Created, create.StatusCode);
        var created = await ApiFixture.Json(create);
        Assert.Equal("Samira Rao", created["representativeName"]!.GetValue<string>());
        var path = $"/api/v1/stores/{created["id"]!.GetValue<Guid>()}";

        using var edit = await fixture.Manager.PutAsJsonAsync(path, input with { RepresentativeName=" Dev Mehta " });
        Assert.Equal(HttpStatusCode.OK, edit.StatusCode);
        using var oldUpdate = await fixture.Manager.PutAsJsonAsync(path, new
        {
            input.Name,input.SizeCategory,input.Address,input.PhoneNumber,input.Latitude,input.Longitude,input.GpsAccuracyMeters
        });
        Assert.Equal(HttpStatusCode.OK, oldUpdate.StatusCode);
        Assert.Equal("Dev Mehta", (await ApiFixture.Json(oldUpdate))["representativeName"]!.GetValue<string>());

        using var invalid = await fixture.Manager.PutAsJsonAsync(path, input with { RepresentativeName=new string('A',151) });
        Assert.Equal(HttpStatusCode.BadRequest, invalid.StatusCode);
        Assert.NotNull((await ApiFixture.Json(invalid))["errors"]!["representativeName"]);
        using var get = await fixture.Executive.GetAsync(path);
        Assert.Equal("Dev Mehta", (await ApiFixture.Json(get))["representativeName"]!.GetValue<string>());

        using var clear = await fixture.Manager.PutAsJsonAsync(path, input with { RepresentativeName="" });
        Assert.Equal(HttpStatusCode.OK, clear.StatusCode);
        using var afterClear = await fixture.Executive.GetAsync(path);
        Assert.Equal(HttpStatusCode.OK, afterClear.StatusCode);
        Assert.Null((await ApiFixture.Json(afterClear))["representativeName"]);
    }
}
