using System.Net;
using System.Net.Http.Json;
using Distribution.Api;
using Microsoft.EntityFrameworkCore;
using Microsoft.EntityFrameworkCore.Infrastructure;
using Microsoft.EntityFrameworkCore.Migrations;
using Microsoft.Extensions.Configuration;
using Microsoft.Extensions.DependencyInjection;
using Npgsql;
using Xunit;

namespace Distribution.IntegrationTests;

[Collection("postgres")]
public sealed class DispatchHierarchyTests(ApiFixture fixture)
{
    [Fact]
    public async Task Dispatch_coverage_is_validated_and_assigned_origins_are_frozen()
    {
        var manager=fixture.Manager;
        var config=fixture.Services.GetRequiredService<IConfiguration>();
        const string setting="Dispatch:MultiPointEnabled";
        var previous=config[setting];
        config[setting]="true";
        try
        {
            Assert.Equal(HttpStatusCode.NoContent,(await fixture.Executive.GetAsync("/api/v1/dispatch-point")).StatusCode);
            Assert.Equal(HttpStatusCode.Forbidden,(await fixture.Executive.GetAsync("/api/v1/dispatch-points")).StatusCode);
            var factory=new {latitude=12.98,longitude=77.61};
            Assert.Equal(HttpStatusCode.Forbidden,(await fixture.Executive.PutAsJsonAsync("/api/v1/factory",factory)).StatusCode);
            (await manager.PutAsJsonAsync("/api/v1/factory",factory)).EnsureSuccessStatusCode();
            var suffix=Guid.NewGuid().ToString("N")[..6];
            var north=await CreatePoint("North "+suffix,12.93);
            var south=await CreatePoint("South "+suffix,13.04);
            var spare=await CreatePoint("Spare "+suffix,13.09);
            (await manager.PostAsync($"/api/v1/dispatch-points/{spare}/archive",null)).EnsureSuccessStatusCode();

            var firstCluster=await CreateCluster("Cluster A "+suffix);
            var secondCluster=await CreateCluster("Cluster B "+suffix);
            await Move(north,HttpStatusCode.NoContent,(firstCluster,null),(secondCluster,null));
            await Move(south,HttpStatusCode.Conflict,(firstCluster,north),(secondCluster,null));
            var options=await ApiFixture.Json(await manager.GetAsync($"/api/v1/store-clusters/options?dispatchPointId={north}"));
            Assert.Equal(2,options["totalCount"]!.GetValue<int>());
            await Conflict(await manager.PostAsync($"/api/v1/dispatch-points/{north}/archive",null),"dispatch_has_clusters");

            var first=await CreateStore(firstCluster);
            var second=await CreateStore(secondCluster);
            var individual=await TestData.Store(fixture);
            var product=await TestData.Product(fixture,20,10);
            var store=await ApiFixture.Json(await manager.GetAsync($"/api/v1/stores/{first}"));
            Assert.Equal(north,store["dispatchOrigin"]!["id"]!.GetValue<int>());
            var single=await manager.PostAsJsonAsync("/api/v1/allocations",Allocation(null,first));
            await Conflict(single,"dispatch_point_required");
            var northRoute=await Draft(north,first,second,individual);
            var staleDraft=await Draft(north,second);
            Assert.Equal(HttpStatusCode.OK,(await manager.PostAsync($"/api/v1/allocations/{northRoute}/assign",null)).StatusCode);
            await Move(south,HttpStatusCode.NoContent,(secondCluster,north));
            await Conflict(await manager.PostAsync($"/api/v1/allocations/{staleDraft}/assign",null),"dispatch_coverage_changed");
            await Conflict(await manager.PostAsJsonAsync("/api/v1/allocations",Allocation(north,first,second)),"dispatch_coverage_changed");
            var southRoute=await Draft(south,second);
            Assert.Equal(HttpStatusCode.OK,(await manager.PostAsync($"/api/v1/allocations/{southRoute}/assign",null)).StatusCode);

            (await manager.PutAsJsonAsync($"/api/v1/dispatch-points/{north}",new {name="Renamed "+suffix,latitude=12.96,longitude=77.62})).EnsureSuccessStatusCode();
            var northRead=await ApiFixture.Json(await fixture.Executive.GetAsync($"/api/v1/me/allocations/{northRoute}"));
            var southRead=await ApiFixture.Json(await fixture.Executive.GetAsync($"/api/v1/me/allocations/{southRoute}"));
            Assert.Equal("North "+suffix,northRead["dispatchOrigin"]!["name"]!.GetValue<string>());
            Assert.Equal(12.93,northRead["dispatchOrigin"]!["latitude"]!.GetValue<double>());
            Assert.Equal(13.04,southRead["dispatchOrigin"]!["latitude"]!.GetValue<double>());
            var view=await ApiFixture.Json(await manager.GetAsync($"/api/v1/products/{product}"));
            Assert.Equal(16,view["quantityOnHand"]!.GetValue<int>());

            foreach (var (point,cluster) in new[] {(north,firstCluster),(south,secondCluster)})
                (await manager.PostAsJsonAsync($"/api/v1/dispatch-points/{point}/clusters/remove",
                    new DispatchPointEndpoints.ClusterChanges([new(cluster,point)]))).EnsureSuccessStatusCode();
            await Conflict(await manager.PostAsync($"/api/v1/dispatch-points/{north}/archive",null),"dispatch_has_allocations");
            await Conflict(await manager.PostAsJsonAsync("/api/v1/allocations",Allocation(north,first)),"dispatch_coverage_changed");

            async Task<Guid> Draft(int point,params Guid[] stores)
            {
                using var response=await manager.PostAsJsonAsync("/api/v1/allocations",Allocation(point,stores));
                response.EnsureSuccessStatusCode();
                return (await ApiFixture.Json(response))["id"]!.GetValue<Guid>();
            }
            object Allocation(int? point,params Guid[] stores)=>new {
                dispatchPointId=point,deliveryExecutiveId=fixture.ExecutiveId,deliveryDate=DateOnly.FromDateTime(DateTime.UtcNow.AddDays(1)),
                stops=stores.Select((storeId,i)=>new {storeId,sequence=i+1,items=new[] {new {productId=product,quantity=1}}})
            };
        }
        finally { config[setting]=previous; }
    }

    [Theory]
    [InlineData(true)]
    [InlineData(false)]
    public async Task Migration_preserves_existing_locations_and_leaves_missing_locations_unset(bool hasLegacy)
    {
        await using var scope=fixture.Services.CreateAsyncScope();
        var baseDb=scope.ServiceProvider.GetRequiredService<DistributionDb>();
        var schema="dispatch_upgrade_"+Guid.NewGuid().ToString("N");
        await using var admin=new NpgsqlConnection(baseDb.Database.GetConnectionString());
        await admin.OpenAsync();
        await using (var create=new NpgsqlCommand($"CREATE SCHEMA {schema}",admin)) await create.ExecuteNonQueryAsync();
        try
        {
            var connection=new NpgsqlConnectionStringBuilder(baseDb.Database.GetConnectionString()) {SearchPath=schema};
            var options=new DbContextOptionsBuilder<DistributionDb>().UseNpgsql(connection.ConnectionString,
                pg=>pg.MigrationsHistoryTable("__EFMigrationsHistory",schema)).UseSnakeCaseNamingConvention().Options;
            await using var db=new DistributionDb(options);
            // The existing hand-written IDs use twelve digits rather than EF's fourteen.
            var previousName=db.GetService<IMigrationsIdGenerator>().GetName("202612210001_StoreRepresentative");
            await db.Database.MigrateAsync(previousName);
            var actor=Guid.NewGuid();
            await db.Database.ExecuteSqlInterpolatedAsync($"""
                INSERT INTO users (id,full_name,created_at,updated_at) VALUES ({actor},'Legacy driver',now(),now());
                INSERT INTO store_clusters (id,name,normalized_name,is_active,created_at,updated_at,created_by)
                    VALUES ({Guid.NewGuid()},'Legacy cluster','LEGACY CLUSTER',true,now(),now(),{actor});
                INSERT INTO delivery_allocations (id,delivery_executive_id,delivery_date,status,created_at,updated_at,created_by)
                    VALUES ({Guid.NewGuid()},{actor},current_date,'Assigned',now(),now(),{actor}),
                           ({Guid.NewGuid()},{actor},current_date,'Draft',now(),now(),{actor});
                """);
            if (hasLegacy) await db.Database.ExecuteSqlInterpolatedAsync($"""
                INSERT INTO dispatch_points (id,name,latitude,longitude,updated_at,updated_by)
                    VALUES (1,'Dispatch Point',12.91,77.61,now(),{actor});
                """);
            await db.Database.MigrateAsync();
            var drafts=await db.DeliveryAllocations.ToListAsync();
            var cluster=await db.StoreClusters.SingleAsync();
            if (hasLegacy)
            {
                Assert.Equal(12.91,(await db.FactoryLocations.SingleAsync()).Latitude);
                Assert.Equal("Legacy Dispatch Point",(await db.DispatchPoints.SingleAsync()).Name);
                Assert.Equal(1,cluster.DispatchPointId);
                Assert.All(drafts,a=>Assert.Equal(1,a.DispatchPointId));
                Assert.Equal(12.91,drafts.Single(a=>a.Status==AllocationStatus.Assigned).DispatchLatitude);
                Assert.Null(drafts.Single(a=>a.Status==AllocationStatus.Draft).DispatchLatitude);
            }
            else
            {
                Assert.Empty(await db.FactoryLocations.ToListAsync());
                Assert.Empty(await db.DispatchPoints.ToListAsync());
                Assert.Null(cluster.DispatchPointId);
                Assert.All(drafts,a=>Assert.Null(a.DispatchPointId));
            }
        }
        finally
        {
            await using var drop=new NpgsqlCommand($"DROP SCHEMA {schema} CASCADE",admin);
            await drop.ExecuteNonQueryAsync();
        }
    }

    private async Task<int> CreatePoint(string name,double latitude)
    {
        var result=await fixture.Manager.PostAsJsonAsync("/api/v1/dispatch-points",new {name,latitude,longitude=77.63});
        result.EnsureSuccessStatusCode();
        return (await ApiFixture.Json(result))["id"]!.GetValue<int>();
    }
    private async Task<Guid> CreateCluster(string name)
    {
        var result=await fixture.Manager.PostAsJsonAsync("/api/v1/store-clusters",new {name});
        result.EnsureSuccessStatusCode();
        return (await ApiFixture.Json(result))["id"]!.GetValue<Guid>();
    }
    private async Task<Guid> CreateStore(Guid clusterId)
    {
        var phone="+91"+Random.Shared.NextInt64(6000000000,9999999999);
        var result=await fixture.Manager.PostAsJsonAsync("/api/v1/stores",new {
            name="Dispatch test "+Guid.NewGuid().ToString("N")[..8],sizeCategory="Small",phoneNumber=phone,
            latitude=12.93,longitude=77.64,gpsAccuracyMeters=5,cluster=new {clusterId}
        });
        result.EnsureSuccessStatusCode();
        return (await ApiFixture.Json(result))["id"]!.GetValue<Guid>();
    }
    private async Task Move(int point,HttpStatusCode status,params (Guid Cluster,int? Expected)[] clusters)
    {
        using var result=await fixture.Manager.PutAsJsonAsync($"/api/v1/dispatch-points/{point}/clusters",
            new DispatchPointEndpoints.ClusterChanges(clusters.Select(c=>new DispatchPointEndpoints.ClusterChange(c.Cluster,c.Expected)).ToList()));
        Assert.Equal(status,result.StatusCode);
    }
    private static async Task Conflict(HttpResponseMessage response,string code)
    {
        using (response)
        {
            Assert.Equal(HttpStatusCode.Conflict,response.StatusCode);
            Assert.Equal(code,(await ApiFixture.Json(response))["code"]!.GetValue<string>());
        }
    }
}
