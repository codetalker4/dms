using System.Security.Claims;
using Microsoft.EntityFrameworkCore;

namespace Distribution.Api;

public static class DispatchPointEndpoints
{
    public const int LegacyId = 1;
    public record Input(double Latitude,double Longitude);
    public record PointInput(string Name,double Latitude,double Longitude);
    public record ClusterChange(Guid ClusterId,int? ExpectedDispatchPointId);
    public record ClusterChanges(List<ClusterChange> Clusters);

    internal static bool Enabled(IConfiguration config) => config.GetValue<bool>("Dispatch:MultiPointEnabled");
    private static void RequireEnabled(IConfiguration config) =>
        Api.Check(Enabled(config),"Multiple dispatch points are not enabled yet.",409,"dispatch_setup_pending");
    private static bool CanPlan(ClaimsPrincipal u) =>
        u.HasClaim("permission",Permissions.AllocationsUpdate)||u.HasClaim("permission",Permissions.AllocationsCreate);
    private static void ValidateLocation(double latitude,double longitude) =>
        Api.Validate(("location",latitude is >=-90 and <=90 && longitude is >=-180 and <=180 && (latitude!=0||longitude!=0),
            "Choose a valid location on the map."));

    public static void Map(WebApplication app)
    {
        var legacy=app.MapGroup("/api/v1/dispatch-point").RequireAuthorization();
        legacy.MapGet("/",async(ClaimsPrincipal user,DistributionDb db,IConfiguration config)=>{
            Api.Check(user.HasClaim("permission",Permissions.AllocationsRead)||user.HasClaim("permission",Permissions.AllocationsReadOwn),"Not allowed",403);
            if (Enabled(config)) return Results.NoContent();
            var point=await db.DispatchPoints.AsNoTracking().SingleOrDefaultAsync(p=>p.Id==LegacyId && p.IsActive);
            return point is null ? Results.NoContent() : Results.Ok(point.Origin());
        });
        legacy.MapPut("/",SaveLegacyPoint).RequireAuthorization(Permissions.AllocationsUpdate);
        app.MapPut("/api/v1/factory",SaveFactory).RequireAuthorization(Permissions.AllocationsUpdate);

        var group=app.MapGroup("/api/v1/dispatch-points").RequireAuthorization();
        group.MapGet("/",async(ClaimsPrincipal user,DistributionDb db,IConfiguration config)=>{
            Api.Check(CanPlan(user),"Not allowed",403);
            var factory=await db.FactoryLocations.AsNoTracking().SingleOrDefaultAsync();
            var points=await db.DispatchPoints.AsNoTracking().Where(p=>p.IsActive).OrderBy(p=>p.Name).ThenBy(p=>p.Id)
                .Select(p=>new {p.Id,p.Name,p.Latitude,p.Longitude,clusterCount=db.StoreClusters.Count(c=>c.IsActive && c.DispatchPointId==p.Id)})
                .ToListAsync();
            return Results.Ok(new {factory,points,multiPointEnabled=Enabled(config)});
        });
        group.MapGet("/{id:int}",async(int id,ClaimsPrincipal user,DistributionDb db)=>{
            Api.Check(CanPlan(user),"Not allowed",403);
            var point=await db.DispatchPoints.AsNoTracking().SingleOrDefaultAsync(p=>p.Id==id && p.IsActive);
            return point is null?Results.NotFound():Results.Ok(point.Origin());
        });
        var manager=group.MapGroup("").RequireAuthorization(Permissions.AllocationsUpdate);
        manager.MapPost("/",(PointInput input,ClaimsPrincipal user,DistributionDb db,IConfiguration config)=>SavePoint(null,input,user,db,config));
        manager.MapPut("/{id:int}",(int id,PointInput input,ClaimsPrincipal user,DistributionDb db,IConfiguration config)=>SavePoint(id,input,user,db,config));
        manager.MapPost("/{id:int}/archive",Archive);
        manager.MapPut("/{id:int}/clusters", (int id,ClusterChanges changes,ClaimsPrincipal user,DistributionDb db,IConfiguration config) =>
            ChangeClusters(id,changes,user,db,config,remove:false));
        manager.MapPost("/{id:int}/clusters/remove", (int id,ClusterChanges changes,ClaimsPrincipal user,DistributionDb db,IConfiguration config) =>
            ChangeClusters(id,changes,user,db,config,remove:true));
    }

    private static async Task<IResult> SaveFactory(Input input,ClaimsPrincipal user,DistributionDb db)
    {
        ValidateLocation(input.Latitude,input.Longitude);
        var now=DateTime.UtcNow;
        var actor=Api.UserId(user);
        await db.Database.ExecuteSqlInterpolatedAsync($"""
            INSERT INTO factory_locations (id,latitude,longitude,updated_at,updated_by)
            VALUES (1,{input.Latitude},{input.Longitude},{now},{actor})
            ON CONFLICT (id) DO UPDATE SET latitude=excluded.latitude, longitude=excluded.longitude,
                updated_at=excluded.updated_at, updated_by=excluded.updated_by
            """);
        return Results.Ok(new FactoryLocation {Latitude=input.Latitude,Longitude=input.Longitude,UpdatedAt=now,UpdatedBy=actor});
    }

    private static async Task<IResult> SaveLegacyPoint(Input input,ClaimsPrincipal user,DistributionDb db,IConfiguration config)
    {
        Api.Check(!Enabled(config),"Update the app to manage multiple dispatch points.",409,"dispatch_upgrade_required");
        ValidateLocation(input.Latitude,input.Longitude);
        var now=DateTime.UtcNow;
        var actor=Api.UserId(user);
        await using var tx=await db.Database.BeginTransactionAsync();
        await db.Database.ExecuteSqlInterpolatedAsync($"""
            INSERT INTO factory_locations (id,latitude,longitude,updated_at,updated_by)
            VALUES (1,{input.Latitude},{input.Longitude},{now},{actor})
            ON CONFLICT (id) DO NOTHING
            """);
        await db.Database.ExecuteSqlInterpolatedAsync($"""
            INSERT INTO dispatch_points (id,factory_id,name,latitude,longitude,updated_at,updated_by,is_active)
            VALUES (1,1,'Legacy Dispatch Point',{input.Latitude},{input.Longitude},{now},{actor},true)
            ON CONFLICT (id) DO UPDATE SET latitude=excluded.latitude, longitude=excluded.longitude,
                updated_at=excluded.updated_at, updated_by=excluded.updated_by
            """);
        await tx.CommitAsync();
        return Results.Ok(new DispatchOrigin(LegacyId,"Legacy Dispatch Point",input.Latitude,input.Longitude));
    }

    private static async Task<IResult> SavePoint(int? id,PointInput input,ClaimsPrincipal user,DistributionDb db,IConfiguration config)
    {
        RequireEnabled(config);
        ValidateLocation(input.Latitude,input.Longitude);
        var name=input.Name?.Trim()??"";
        Api.Validate(("name",name.Length is >=2 and <=150,"Enter a dispatch point name between 2 and 150 characters."));
        await using var tx=await db.Database.BeginTransactionAsync();
        // Serialize name checks, including new points which do not have a row to lock yet.
        await db.Database.ExecuteSqlRawAsync("SELECT 1 FROM factory_locations WHERE id=1 FOR UPDATE");
        Api.Check(await db.FactoryLocations.AnyAsync(),"Set the Factory location first.",409,"factory_missing");
        var point=id.HasValue?await LockActive(db,id.Value):new DispatchPoint();
        var normalized=name.ToUpperInvariant();
        Api.Check(!await db.DispatchPoints.AnyAsync(p=>p.IsActive && p.Id!=point.Id && p.Name.ToUpper()==normalized),
            "That dispatch point name is already in use.",409,"dispatch_name_taken");
        point.Name=name;point.Latitude=input.Latitude;point.Longitude=input.Longitude;
        point.UpdatedAt=DateTime.UtcNow;point.UpdatedBy=Api.UserId(user);
        if (!id.HasValue) db.DispatchPoints.Add(point);
        await db.SaveChangesAsync();
        await tx.CommitAsync();
        return id.HasValue?Results.Ok(point.Origin()):Results.Created($"/api/v1/dispatch-points/{point.Id}",point.Origin());
    }

    internal static async Task<DispatchPoint> LockActive(DistributionDb db,int id)
    {
        await db.Database.ExecuteSqlInterpolatedAsync($"SELECT 1 FROM dispatch_points WHERE id={id} FOR UPDATE");
        var point=await db.DispatchPoints.FindAsync(id);
        Api.Check(point is {IsActive:true},"Choose an active dispatch point.",409,"dispatch_point_unavailable");
        return point!;
    }

    private static async Task<IResult> Archive(int id,ClaimsPrincipal user,DistributionDb db,IConfiguration config)
    {
        RequireEnabled(config);
        await using var tx=await db.Database.BeginTransactionAsync();
        var point=await LockActive(db,id);
        Api.Check(!await db.StoreClusters.AnyAsync(c=>c.IsActive && c.DispatchPointId==id),
            "Move or unassign this dispatch point's clusters before archiving it.",409,"dispatch_has_clusters");
        Api.Check(!await db.DeliveryAllocations.AnyAsync(a=>a.DispatchPointId==id &&
            (a.Status==AllocationStatus.Draft||a.Status==AllocationStatus.Assigned)),
            "Move or close this dispatch point's drafts and active deliveries before archiving it.",409,"dispatch_has_allocations");
        point.IsActive=false;point.UpdatedAt=DateTime.UtcNow;point.UpdatedBy=Api.UserId(user);
        await db.SaveChangesAsync();
        await tx.CommitAsync();
        return Results.NoContent();
    }

    private static async Task<IResult> ChangeClusters(int id,ClusterChanges input,ClaimsPrincipal user,DistributionDb db,
        IConfiguration config,bool remove)
    {
        RequireEnabled(config);
        Api.Validate(("clusters",input.Clusters is {Count:>0} && input.Clusters.All(c=>c!=null) &&
            input.Clusters.Select(c=>c.ClusterId).Distinct().Count()==input.Clusters.Count,"Select each cluster once."));
        var ids=input.Clusters.Select(c=>c.ClusterId).Order().ToArray();
        await using var tx=await db.Database.BeginTransactionAsync();
        await LockActive(db,id);
        await LockClusters(db,ids);
        var rows=await db.StoreClusters.Where(c=>ids.Contains(c.Id) && c.IsActive).ToDictionaryAsync(c=>c.Id);
        foreach (var change in input.Clusters)
        {
            Api.Check(rows.TryGetValue(change.ClusterId,out var row),"A selected cluster is no longer active.",409,"cluster_unavailable");
            Api.Check(row!.DispatchPointId==change.ExpectedDispatchPointId && (!remove||row.DispatchPointId==id),
                $"The dispatch point for {row.Name} changed. Refresh and review your selection.",409,"dispatch_cluster_changed");
            row.DispatchPointId=remove?null:id;
            row.UpdatedAt=DateTime.UtcNow;row.UpdatedBy=Api.UserId(user);
        }
        await db.SaveChangesAsync();
        await tx.CommitAsync();
        return Results.NoContent();
    }

    internal static Task<int> LockClusters(DistributionDb db,Guid[] ids) =>
        db.Database.ExecuteSqlInterpolatedAsync($"SELECT 1 FROM store_clusters WHERE id=ANY({ids}) ORDER BY id FOR UPDATE");
}
