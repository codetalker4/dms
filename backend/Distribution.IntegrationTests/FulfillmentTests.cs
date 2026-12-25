using System.Net;
using System.Net.Http.Headers;
using System.Net.Http.Json;
using System.Text.Json.Nodes;
using Distribution.Api;
using Microsoft.EntityFrameworkCore;
using Microsoft.Extensions.DependencyInjection;
using Xunit;

namespace Distribution.IntegrationTests;

[Collection("postgres")]
public sealed class FulfillmentTests(ApiFixture fixture)
{
    [Fact]
    public async Task Driver_uses_shared_vehicle_stock_and_warehouse_credits_only_sellable_receipts()
    {
        var a = await TestData.Product(fixture,50,20);
        var b = await TestData.Product(fixture,50,80);
        var c = await TestData.Product(fixture,15,30);
        var first = await TestData.Store(fixture);
        var second = await TestData.Store(fixture);
        await TestData.Allocation(fixture,b,(first,1,65m,true));
        using var created = await fixture.Manager.PostAsJsonAsync("/api/v1/allocations",new
        {
            deliveryExecutiveId=fixture.ExecutiveId,deliveryDate=DateOnly.FromDateTime(DateTime.UtcNow.AddDays(1)),
            stops=new[]
            {
                new {storeId=first,sequence=1,items=new[]{new {productId=a,quantity=10}}},
                new {storeId=second,sequence=2,items=new[]{new {productId=a,quantity=5},new {productId=b,quantity=4}}}
            }
        });
        Assert.Equal(HttpStatusCode.Created,created.StatusCode);
        var id = (await ApiFixture.Json(created))["id"]!.GetValue<Guid>();
        await Assign(id);
        var driver = Driver(id);
        var manager = Manager(id);
        var state = await View(fixture.Executive,driver);
        var firstStop = StopAt(state,0);
        var secondStop = StopAt(state,1);
        Assert.Equal(65m,state["stops"]![0]!["items"]!.AsArray().Single(line=>line!["productId"]!.GetValue<Guid>()==b)!["unitPrice"]!.GetValue<decimal>());
        using var catalog = await fixture.Executive.GetAsync($"/api/v1/me/allocations/{id}/return-catalog?pageSize=100");
        Assert.Equal(HttpStatusCode.OK,catalog.StatusCode);
        var olderSku = (await ApiFixture.Json(catalog))["items"]!.AsArray().Single(line=>line!["productId"]!.GetValue<Guid>()==c);
        Assert.Null(olderSku!["quantityOnHand"]);
        Assert.Null(olderSku["defaultPrice"]);

        var wrongPrice = await fixture.Executive.PutAsJsonAsync($"{driver}/stops/{firstStop}/delivery",
            Delivery(0,null,(a,12,20),(b,2,80)));
        Assert.Equal(HttpStatusCode.Conflict,wrongPrice.StatusCode);
        Assert.Equal("delivery_price_changed",(await ApiFixture.Json(wrongPrice))["code"]!.ToString());
        var firstDelivery = Delivery(0,null,(a,12,20),(b,2,65));
        Assert.Equal(HttpStatusCode.NoContent,(await fixture.Executive.PutAsJsonAsync($"{driver}/stops/{firstStop}/delivery",firstDelivery)).StatusCode);
        Assert.Equal(HttpStatusCode.NoContent,(await fixture.Executive.PutAsJsonAsync($"{driver}/stops/{firstStop}/delivery",firstDelivery)).StatusCode);
        Assert.Equal(HttpStatusCode.Conflict,(await fixture.Executive.PutAsJsonAsync($"{driver}/stops/{firstStop}/delivery",
            firstDelivery with { Items=[new(a,11,20)] })).StatusCode);
        Assert.Equal(HttpStatusCode.Conflict,(await fixture.Executive.PutAsJsonAsync($"{driver}/stops/{secondStop}/delivery",
            Delivery(1,null,(a,4,20)))).StatusCode);
        Assert.Equal(HttpStatusCode.Conflict,(await fixture.Executive.PutAsJsonAsync($"{driver}/stops/{firstStop}/delivery",
            Delivery(1,null,(a,11,20)))).StatusCode);
        Assert.Equal(HttpStatusCode.BadRequest,(await fixture.Manager.PutAsJsonAsync($"{manager}/stops/{firstStop}/delivery",
            Delivery(1,null,(a,11,20),(b,2,65)))).StatusCode);
        Assert.Equal(HttpStatusCode.NoContent,(await fixture.Manager.PutAsJsonAsync($"{manager}/stops/{firstStop}/delivery",
            Delivery(1,"Count verified with store",(a,11,20),(b,2,65)))).StatusCode);
        Assert.Equal(HttpStatusCode.Conflict,(await fixture.Executive.PostAsJsonAsync($"{driver}/ready",
            new {requestId=Guid.NewGuid(),revision=2})).StatusCode);

        var pickup = new {requestId=Guid.NewGuid(),revision=2,items=new[]
        {
            new {productId=a,quantity=3,condition="Sellable"},
            new {productId=c,quantity=1,condition="Damaged"}
        }};
        Assert.Equal(HttpStatusCode.NoContent,(await fixture.Executive.PostAsJsonAsync($"{driver}/stops/{firstStop}/returns",pickup)).StatusCode);
        Assert.Equal(HttpStatusCode.NoContent,(await fixture.Executive.PostAsJsonAsync($"{driver}/stops/{firstStop}/returns",pickup)).StatusCode);
        Assert.Equal(35,await Stock(a));
        Assert.Equal(46,await Stock(b));
        Assert.Equal(15,await Stock(c));
        Assert.Equal(HttpStatusCode.Conflict,(await fixture.Executive.PutAsJsonAsync($"{driver}/stops/{secondStop}/delivery",
            Delivery(3,null,(a,5,20)))).StatusCode);
        Assert.Equal(HttpStatusCode.NoContent,(await fixture.Executive.PutAsJsonAsync($"{driver}/stops/{secondStop}/delivery",
            Delivery(3,null,(a,3,20)))).StatusCode);
        Assert.Equal(HttpStatusCode.Conflict,(await fixture.Manager.PostAsync($"/api/v1/allocations/{id}/cancel",null)).StatusCode);
        Assert.Equal(HttpStatusCode.NoContent,(await fixture.Executive.PostAsJsonAsync($"{driver}/ready",
            new {requestId=Guid.NewGuid(),revision=4})).StatusCode);

        state = await View(fixture.Manager,manager);
        Assert.Equal(5,state["fulfillmentRevision"]!.GetValue<int>());
        Assert.Contains(state["activity"]!.AsArray(), row=>row!["note"]?.ToString()=="Count verified with store");
        var expected = state["receipt"]!.AsArray();
        Assert.Equal(4,expected.Count);
        var rows = expected.Select(row=>
        {
            var productId = row!["productId"]!.GetValue<Guid>();
            var customer = row["source"]!.ToString()=="CustomerReturn";
            var sellable = productId==c ? 0 : customer ? 2 : 1;
            return new FulfillmentEndpoints.ReceiptQuantity(row["key"]!.ToString(),sellable,productId==b || productId==c ? 1 : 0,0);
        }).ToList();
        var receipt = new FulfillmentEndpoints.ReceiptInput(Guid.NewGuid(),5,"One customer return unit missing",rows);
        Assert.Equal(HttpStatusCode.Forbidden,(await fixture.Executive.PostAsJsonAsync($"{manager}/receipt",receipt)).StatusCode);
        Assert.Equal(HttpStatusCode.BadRequest,(await fixture.Manager.PostAsJsonAsync($"{manager}/receipt",receipt with { Note=null })).StatusCode);
        var damageKey = expected.Single(row=>row!["productId"]!.GetValue<Guid>()==c)!["key"]!.ToString();
        Assert.Equal(HttpStatusCode.BadRequest,(await fixture.Manager.PostAsJsonAsync($"{manager}/receipt",receipt with
        {
            Items=rows.Select(r=>r.Key==damageKey ? r with { Sellable=1,Damaged=0 } : r).ToList()
        })).StatusCode);
        Assert.Equal(HttpStatusCode.NoContent,(await fixture.Manager.PostAsJsonAsync($"{manager}/receipt",receipt)).StatusCode);
        Assert.Equal(HttpStatusCode.NoContent,(await fixture.Manager.PostAsJsonAsync($"{manager}/receipt",receipt)).StatusCode);
        Assert.Equal(38,await Stock(a));
        Assert.Equal(47,await Stock(b));
        Assert.Equal(15,await Stock(c));
        Assert.Equal("Completed",(await View(fixture.Executive,driver))["status"]!.ToString());
        Assert.Equal(HttpStatusCode.Conflict,(await fixture.Manager.PutAsJsonAsync($"{manager}/stops/{firstStop}/delivery",
            Delivery(6,"Too late",(a,10,20)))).StatusCode);
        await using var scope = fixture.Services.CreateAsyncScope();
        var db = scope.ServiceProvider.GetRequiredService<DistributionDb>();
        var credits = await db.ProductStockHistory.Where(h=>h.ReferenceId==id && h.QuantityDelta>0).ToListAsync();
        Assert.Equal(3,credits.Count);
        Assert.Contains(credits,h=>h.ProductId==a && h.ReferenceType=="CustomerReturn" && h.QuantityDelta==2);
        Assert.Contains(credits,h=>h.ProductId==a && h.ReferenceType=="UndeliveredStock" && h.QuantityDelta==1);
        Assert.Equal(15,await db.AllocationItems.Where(i=>i.ProductId==a).SumAsync(i=>i.Quantity));
    }

    [Fact]
    public async Task Only_the_assigned_driver_can_record_and_competing_stops_cannot_overspend()
    {
        var product = await TestData.Product(fixture,30,40);
        var id = await TestData.Allocation(fixture,product,(await TestData.Store(fixture),5,null,false),(await TestData.Store(fixture),5,null,false));
        await Assign(id);
        var path = Driver(id);
        var state = await View(fixture.Executive,path);
        var first = StopAt(state,0);
        var second = StopAt(state,1);
        using var other = await OtherDriver();
        Assert.Equal(HttpStatusCode.NotFound,(await other.PutAsJsonAsync($"{path}/stops/{first}/delivery",Delivery(0,null,(product,7,40)))).StatusCode);
        Assert.Equal(HttpStatusCode.NotFound,(await other.GetAsync(path)).StatusCode);
        var responses = await Task.WhenAll(
            fixture.Executive.PutAsJsonAsync($"{path}/stops/{first}/delivery",Delivery(0,null,(product,7,40))),
            fixture.Executive.PutAsJsonAsync($"{path}/stops/{second}/delivery",Delivery(0,null,(product,7,40))));
        Assert.Single(responses,r=>r.StatusCode==HttpStatusCode.NoContent);
        Assert.Single(responses,r=>r.StatusCode==HttpStatusCode.Conflict);
        state = await View(fixture.Executive,path);
        var pending = state["stops"]!.AsArray().Single(s=>!s!["confirmed"]!.GetValue<bool>())!["stopId"];
        Assert.Equal(HttpStatusCode.Conflict,(await fixture.Executive.PutAsJsonAsync($"{path}/stops/{pending}/delivery",
            Delivery(1,null,(product,4,40)))).StatusCode);
        Assert.Equal(HttpStatusCode.NoContent,(await fixture.Executive.PutAsJsonAsync($"{path}/stops/{pending}/delivery",
            Delivery(1,null))).StatusCode);
        Assert.Equal(20,await Stock(product));
    }

    [Fact]
    public async Task Manager_can_complete_an_assigned_delivery_and_own_routes_enforce_ownership()
    {
        var profile = await View(fixture.Manager,"/api/v1/auth/me");
        var managerId = profile["id"]!.GetValue<Guid>();
        var product = await TestData.Product(fixture,20,40);
        var store = await TestData.Store(fixture);
        using var created = await fixture.Manager.PostAsJsonAsync("/api/v1/allocations",new
        {
            deliveryExecutiveId=managerId,deliveryDate=DateOnly.FromDateTime(DateTime.UtcNow.AddDays(1)),
            stops=new[] { new {storeId=store,sequence=1,items=new[] { new {productId=product,quantity=3} }} }
        });
        Assert.Equal(HttpStatusCode.Created,created.StatusCode);
        var id = (await ApiFixture.Json(created))["id"]!.GetValue<Guid>();
        var otherId = await TestData.Allocation(fixture,product,(await TestData.Store(fixture),3,null,false));
        await Assign(id);
        await Assign(otherId);

        var ownList = await View(fixture.Manager,"/api/v1/me/allocations");
        Assert.Contains(ownList["items"]!.AsArray(),row=>row!["id"]!.GetValue<Guid>()==id);
        Assert.DoesNotContain(ownList["items"]!.AsArray(),row=>row!["id"]!.GetValue<Guid>()==otherId);
        Assert.Equal(managerId,(await View(fixture.Manager,$"/api/v1/me/allocations/{id}"))["deliveryExecutiveId"]!.GetValue<Guid>());
        using var otherDetail = await fixture.Manager.GetAsync($"/api/v1/me/allocations/{otherId}");
        using var otherFulfillment = await fixture.Manager.GetAsync(Driver(otherId));
        using var otherCatalog = await fixture.Manager.GetAsync($"/api/v1/me/allocations/{otherId}/return-catalog");
        Assert.Equal(HttpStatusCode.NotFound,otherDetail.StatusCode);
        Assert.Equal(HttpStatusCode.NotFound,otherFulfillment.StatusCode);
        Assert.Equal(HttpStatusCode.NotFound,otherCatalog.StatusCode);
        var otherStop = StopAt(await View(fixture.Executive,Driver(otherId)),0);
        using var otherWrite = await fixture.Manager.PutAsJsonAsync(
            $"{Driver(otherId)}/stops/{otherStop}/delivery",Delivery(0,null,(product,3,40)));
        Assert.Equal(HttpStatusCode.NotFound,otherWrite.StatusCode);

        var path = Driver(id);
        var stop = StopAt(await View(fixture.Manager,path),0);
        using var delivery = await fixture.Manager.PutAsJsonAsync($"{path}/stops/{stop}/delivery",Delivery(0,null,(product,3,40)));
        Assert.Equal(HttpStatusCode.NoContent,delivery.StatusCode);
        using var pickup = await fixture.Manager.PostAsJsonAsync($"{path}/stops/{stop}/returns",new
        {
            requestId=Guid.NewGuid(),revision=1,items=new[] { new {productId=product,quantity=1,condition="Sellable"} }
        });
        Assert.Equal(HttpStatusCode.NoContent,pickup.StatusCode);
        using var ready = await fixture.Manager.PostAsJsonAsync($"{path}/ready",new {requestId=Guid.NewGuid(),revision=2});
        Assert.Equal(HttpStatusCode.NoContent,ready.StatusCode);

        var warehouse = await View(fixture.Manager,Manager(id));
        var expected = Assert.Single(warehouse["receipt"]!.AsArray());
        var receipt = new FulfillmentEndpoints.ReceiptInput(Guid.NewGuid(),3,null,
            [new(expected!["key"]!.ToString(),1,0,0)]);
        using var closed = await fixture.Manager.PostAsJsonAsync($"{Manager(id)}/receipt",receipt);
        Assert.Equal(HttpStatusCode.NoContent,closed.StatusCode);
        var completed = await View(fixture.Manager,"/api/v1/me/allocations?includeCompleted=true");
        Assert.Contains(completed["items"]!.AsArray(),row=>row!["id"]!.GetValue<Guid>()==id &&
            row["status"]!.ToString()=="Completed");
    }

    [Fact]
    public async Task Existing_assigned_allocation_requires_manager_enable_without_reserving_twice()
    {
        var product = await TestData.Product(fixture,10,40);
        var id = await TestData.Allocation(fixture,product,(await TestData.Store(fixture),3,null,false));
        await Assign(id);
        await using var scope = fixture.Services.CreateAsyncScope();
        var db = scope.ServiceProvider.GetRequiredService<DistributionDb>();
        await db.DeliveryAllocations.Where(a=>a.Id==id).ExecuteUpdateAsync(set=>set.SetProperty(a=>a.TrackingEnabled,false));
        var path = Driver(id);
        var state = await View(fixture.Executive,path);
        Assert.False(state["trackingEnabled"]!.GetValue<bool>());
        var stop = StopAt(state,0);
        Assert.Equal(HttpStatusCode.Conflict,(await fixture.Executive.PutAsJsonAsync($"{path}/stops/{stop}/delivery",
            Delivery(0,null,(product,3,40)))).StatusCode);
        var enable = new {requestId=Guid.NewGuid(),revision=0};
        Assert.Equal(HttpStatusCode.Forbidden,(await fixture.Executive.PostAsJsonAsync($"{Manager(id)}/enable",enable)).StatusCode);
        Assert.Equal(HttpStatusCode.NoContent,(await fixture.Manager.PostAsJsonAsync($"{Manager(id)}/enable",enable)).StatusCode);
        Assert.Equal(7,await Stock(product));
    }

    private async Task<HttpClient> OtherDriver()
    {
        var name = $"driver_{Guid.NewGuid():N}";
        using var created = await fixture.Manager.PostAsJsonAsync("/api/v1/users",new
        {
            fullName="Other driver",userName=name,phoneNumber="+919876543211",password="DriverPass123!",role="DeliveryExecutive"
        });
        created.EnsureSuccessStatusCode();
        using var login = await fixture.Anonymous.PostAsJsonAsync("/api/v1/auth/login",new {userName=name,password="DriverPass123!"});
        login.EnsureSuccessStatusCode();
        var client = fixture.CreateClient();
        client.DefaultRequestHeaders.Authorization = new AuthenticationHeaderValue("Bearer",(await ApiFixture.Json(login))["accessToken"]!.ToString());
        return client;
    }

    private async Task Assign(Guid id) =>
        (await fixture.Manager.PostAsync($"/api/v1/allocations/{id}/assign",null)).EnsureSuccessStatusCode();

    private async Task<int> Stock(Guid product)
    {
        using var response = await fixture.Manager.GetAsync($"/api/v1/products/{product}");
        return (await ApiFixture.Json(response))["quantityOnHand"]!.GetValue<int>();
    }

    private static async Task<JsonNode> View(HttpClient client,string path)
    {
        using var response = await client.GetAsync(path);
        response.EnsureSuccessStatusCode();
        return await ApiFixture.Json(response);
    }
    private static Guid StopAt(JsonNode state,int index)=>state["stops"]![index]!["stopId"]!.GetValue<Guid>();
    private static string Driver(Guid id)=>$"/api/v1/me/allocations/{id}/fulfillment";
    private static string Manager(Guid id)=>$"/api/v1/allocations/{id}/fulfillment";
    private static FulfillmentEndpoints.DeliveryInput Delivery(int revision,string? note,params (Guid Id,int Quantity,decimal Price)[] items) =>
        new(Guid.NewGuid(),revision,note,items.Select(i=>new FulfillmentEndpoints.DeliveryQuantity(i.Id,i.Quantity,i.Price)).ToList());
}
