using System.Net;
using System.Net.Http.Json;
using System.Text.Json.Nodes;
using Xunit;

namespace Distribution.IntegrationTests;

[Collection("postgres")]
public sealed class StoreClusterTests(ApiFixture fixture)
{
    [Fact]
    public async Task Executives_can_select_an_active_cluster_on_create_and_managers_control_membership()
    {
        var id = await Cluster("Central",fixture.ExecutiveId);
        Assert.Equal(HttpStatusCode.Conflict,(await fixture.Manager.PostAsJsonAsync("/api/v1/store-clusters",
            new {name=" central "})).StatusCode);
        var options = (await View(fixture.Executive,"/api/v1/store-clusters/options?search=central"))["items"]!.AsArray();
        var option = Assert.Single(options);
        Assert.Equal(id,option!["id"]!.GetValue<Guid>());
        Assert.Null(option["defaultExecutiveId"]);
        Assert.Equal(HttpStatusCode.Forbidden,(await fixture.Executive.GetAsync($"/api/v1/store-clusters/{id}")).StatusCode);
        Assert.Equal(HttpStatusCode.Forbidden,(await fixture.Executive.GetAsync(Import(id))).StatusCode);
        Assert.Equal(HttpStatusCode.Forbidden,(await fixture.Executive.PostAsJsonAsync("/api/v1/store-clusters",
            new {name="Driver created"})).StatusCode);

        var store = await Store(fixture.Executive,12.91,77.61,id);
        var path = $"/api/v1/stores/{store}";
        var body = StoreBody(12.91,77.61);
        Assert.Equal(HttpStatusCode.Forbidden,(await fixture.Executive.PutAsJsonAsync(path,
            new {body.name,body.sizeCategory,body.phoneNumber,body.latitude,body.longitude,body.gpsAccuracyMeters,
                cluster=new {clusterId=(Guid?)null,expectedClusterId=id}})).StatusCode);
        Assert.Equal(HttpStatusCode.OK,(await fixture.Manager.PutAsJsonAsync(path,new {body.name,body.sizeCategory,body.phoneNumber,body.latitude,body.longitude,body.gpsAccuracyMeters})).StatusCode);
        Assert.Equal(id,(await View(fixture.Executive,path))["clusterId"]!.GetValue<Guid>());
        Assert.Equal("Central",(await View(fixture.Executive,path))["clusterName"]!.ToString());
        Assert.Equal(HttpStatusCode.Conflict,(await fixture.Manager.PostAsync($"/api/v1/store-clusters/{id}/archive",null)).StatusCode);
        Assert.Equal(HttpStatusCode.NoContent,(await fixture.Manager.PostAsJsonAsync(Members(id,true),
            new {stores=new[]{new {storeId=store,expectedClusterId=id}}})).StatusCode);
        Assert.Null((await View(fixture.Manager,path))["clusterId"]);
        Assert.Equal(HttpStatusCode.NoContent,(await fixture.Manager.PostAsync($"/api/v1/store-clusters/{id}/archive",null)).StatusCode);
        Assert.Empty((await View(fixture.Executive,"/api/v1/store-clusters/options?search=central"))["items"]!.AsArray());
        using var archived=await fixture.Executive.PostAsJsonAsync("/api/v1/stores?confirmDuplicate=true",
            new {body.name,body.sizeCategory,body.phoneNumber,body.latitude,body.longitude,body.gpsAccuracyMeters,
                cluster=new {clusterId=id}});
        Assert.Equal(HttpStatusCode.Conflict,archived.StatusCode);
        Assert.Equal("cluster_unavailable",(await ApiFixture.Json(archived))["code"]!.ToString());
    }

    [Fact]
    public async Task Suggestions_rank_unclustered_active_stores_and_a_stale_bulk_move_changes_nothing()
    {
        var cluster = await Cluster("Coastal");
        var other = await Cluster("Harbour");
        var closest = await Store(fixture.Manager,13.001,74.81);
        var farther = await Store(fixture.Manager,13.015,74.81);
        await Store(fixture.Manager,13.002,74.81,cluster);
        var inactive = await Store(fixture.Manager,13.003,74.81);
        (await fixture.Manager.PatchAsJsonAsync($"/api/v1/stores/{inactive}/status",new {isActive=false})).EnsureSuccessStatusCode();
        await Store(fixture.Manager,14.1,74.81);

        var suggestions = await View(fixture.Manager,
            "/api/v1/store-clusters/nearby?latitude=13&longitude=74.81&radiusKm=3");
        Assert.Equal(new[]{closest,farther}, suggestions["items"]!.AsArray().Select(s=>s!["store"]!["id"]!.GetValue<Guid>()));
        Assert.Null((await View(fixture.Manager,$"/api/v1/stores/{closest}"))["clusterId"]);
        var body = new {stores=new[]
        {
            new {storeId=closest,expectedClusterId=(Guid?)null},
            new {storeId=farther,expectedClusterId=(Guid?)null}
        }};
        (await fixture.Manager.PostAsJsonAsync(Members(other),new {stores=new[]{new {storeId=farther}}})).EnsureSuccessStatusCode();
        Assert.Equal(HttpStatusCode.Conflict,(await fixture.Manager.PostAsJsonAsync(Members(cluster),body)).StatusCode);
        Assert.Null((await View(fixture.Manager,$"/api/v1/stores/{closest}"))["clusterId"]);
        Assert.Equal(other,(await View(fixture.Manager,$"/api/v1/stores/{farther}"))["clusterId"]!.GetValue<Guid>());
        var move = new {stores=new[]
        {
            new {storeId=closest,expectedClusterId=(Guid?)null},
            new {storeId=farther,expectedClusterId=(Guid?)other}
        }};
        Assert.Equal(HttpStatusCode.NoContent,(await fixture.Manager.PostAsJsonAsync(Members(cluster),move)).StatusCode);
        var grouped = (await View(fixture.Manager,$"/api/v1/stores?clusterId={cluster}"))["items"]!.AsArray();
        Assert.Contains(grouped,s=>s!["id"]!.GetValue<Guid>()==farther);
        var unclustered = (await View(fixture.Manager,"/api/v1/stores?unclustered=true&pageSize=100"))["items"]!.AsArray();
        Assert.DoesNotContain(unclustered,s=>s!["id"]!.GetValue<Guid>()==closest);
    }

    [Fact]
    public async Task Allocation_snapshots_keep_the_reviewed_cluster_labels_after_moves_renames_and_default_changes()
    {
        var north = await Cluster("North",fixture.ExecutiveId);
        var south = await Cluster("South",fixture.ExecutiveId);
        var first = await Store(fixture.Manager,12.92,77.64,north);
        var second = await Store(fixture.Manager,12.95,77.62,south);
        var inactive = await Store(fixture.Manager,12.87,77.62,south);
        (await fixture.Manager.PatchAsJsonAsync($"/api/v1/stores/{inactive}/status",new {isActive=false})).EnsureSuccessStatusCode();
        var preview = await View(fixture.Manager,Import(south));
        Assert.Equal(fixture.ExecutiveId,preview["defaultExecutiveId"]!.GetValue<Guid>());
        Assert.Equal(second,Assert.Single(preview["stores"]!.AsArray())!["id"]!.GetValue<Guid>());

        var product = await TestData.Product(fixture,18,25);
        var body = new
        {
            deliveryExecutiveId=fixture.ExecutiveId, deliveryDate=DateOnly.FromDateTime(DateTime.UtcNow.AddDays(1)),
            stops=new[] {
                new {storeId=first,sourceClusterId=north,sequence=1,items=new[]{new {productId=product,quantity=2}}},
                new {storeId=second,sourceClusterId=south,sequence=2,items=new[]{new {productId=product,quantity=3}}}
            }
        };
        using var created = await fixture.Manager.PostAsJsonAsync("/api/v1/allocations",body);
        Assert.Equal(HttpStatusCode.Created,created.StatusCode);
        var id = (await ApiFixture.Json(created))["id"]!.GetValue<Guid>();
        (await fixture.Manager.PostAsJsonAsync(Members(south),new {stores=new[]{new {storeId=first,expectedClusterId=north}}}))
            .EnsureSuccessStatusCode();
        (await fixture.Manager.PutAsJsonAsync($"/api/v1/store-clusters/{north}",new {name="New North"}))
            .EnsureSuccessStatusCode();
        Assert.Equal(HttpStatusCode.Conflict,(await fixture.Manager.PostAsJsonAsync("/api/v1/allocations",body)).StatusCode);
        (await fixture.Manager.PutAsJsonAsync($"/api/v1/allocations/{id}",body)).EnsureSuccessStatusCode();
        (await fixture.Manager.PostAsync($"/api/v1/allocations/{id}/assign",null)).EnsureSuccessStatusCode();
        var saved = await View(fixture.Executive,$"/api/v1/me/allocations/{id}");
        Assert.Equal(fixture.ExecutiveId,saved["deliveryExecutiveId"]!.GetValue<Guid>());
        Assert.Contains(saved["stops"]!.AsArray(),s=>s!["storeId"]!.GetValue<Guid>()==first && s["sourceClusterName"]!.ToString()=="North");
        Assert.Contains(saved["stops"]!.AsArray(),s=>s!["storeId"]!.GetValue<Guid>()==second && s["sourceClusterName"]!.ToString()=="South");
        var fulfillment = await View(fixture.Executive,$"/api/v1/me/allocations/{id}/fulfillment");
        Assert.True(fulfillment["trackingEnabled"]!.GetValue<bool>());
        Assert.Equal(13,(await View(fixture.Manager,$"/api/v1/products/{product}"))["quantityOnHand"]!.GetValue<int>());
    }

    private async Task<Guid> Cluster(string name,Guid? defaultExecutiveId=null)
    {
        using var response=await fixture.Manager.PostAsJsonAsync("/api/v1/store-clusters",new {name,defaultExecutiveId});
        Assert.Equal(HttpStatusCode.Created,response.StatusCode);
        return (await ApiFixture.Json(response))["id"]!.GetValue<Guid>();
    }

    private static async Task<Guid> Store(HttpClient client,double latitude,double longitude,Guid? clusterId=null)
    {
        var body=StoreBody(latitude,longitude);
        using var response=await client.PostAsJsonAsync("/api/v1/stores",new
        {
            body.name,body.sizeCategory,body.phoneNumber,body.latitude,body.longitude,body.gpsAccuracyMeters,
            cluster=clusterId.HasValue ? new {clusterId} : null
        });
        Assert.Equal(HttpStatusCode.Created,response.StatusCode);
        return (await ApiFixture.Json(response))["id"]!.GetValue<Guid>();
    }

    private static (string name,string sizeCategory,string phoneNumber,double latitude,double longitude,int gpsAccuracyMeters)
        StoreBody(double latitude,double longitude) =>
            ($"Test store {Guid.NewGuid():N}","Small",$"+91{Random.Shared.NextInt64(6000000000,9999999999)}",latitude,longitude,5);

    private static string Members(Guid id,bool remove=false)=>$"/api/v1/store-clusters/{id}/members"+(remove ? "/remove" : "");
    private static string Import(Guid id)=>$"/api/v1/store-clusters/{id}/allocation-stores";
    private static async Task<JsonNode> View(HttpClient client,string path)
    {
        using var response=await client.GetAsync(path);
        response.EnsureSuccessStatusCode();
        return await ApiFixture.Json(response);
    }
}
