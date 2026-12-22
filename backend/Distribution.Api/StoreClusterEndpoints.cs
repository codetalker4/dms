using System.Data;
using System.Security.Claims;
using Microsoft.EntityFrameworkCore;

namespace Distribution.Api;

public static class StoreClusterEndpoints
{
    public sealed record ClusterInput(string Name, Guid? DefaultExecutiveId);
    public sealed record MemberInput(Guid StoreId, Guid? ExpectedClusterId);
    public sealed record MembershipInput(List<MemberInput> Stores);
    private sealed record NearbyStore(Store Store, double DistanceKm);

    public static void Map(WebApplication app)
    {
        var group = app.MapGroup("/api/v1/store-clusters");
        group.MapGet("/options", Options).RequireAuthorization(Permissions.StoresRead);
        group.MapGet("/{id:guid}/allocation-stores", AllocationStores).RequireAuthorization(Permissions.AllocationsCreate);

        var manager = group.MapGroup("").RequireAuthorization(Permissions.StoresUpdate);
        manager.MapGet("/", List);
        manager.MapGet("/{id:guid}", Detail);
        manager.MapPost("/", Create);
        manager.MapPut("/{id:guid}", Update);
        manager.MapPost("/{id:guid}/archive", Archive);
        manager.MapPost("/{id:guid}/members", (Guid id, MembershipInput body, ClaimsPrincipal user, DistributionDb db) =>
            ChangeMembers(id, body, user, db, remove: false));
        manager.MapPost("/{id:guid}/members/remove", (Guid id, MembershipInput body, ClaimsPrincipal user, DistributionDb db) =>
            ChangeMembers(id, body, user, db, remove: true));
        manager.MapGet("/nearby", Nearby);
    }

    private static async Task<IResult> Options(DistributionDb db, string? search, int page=1, int pageSize=20,int? dispatchPointId=null)
    {
        var (number,size) = Api.Paging(page,pageSize);
        var query = Search(db.StoreClusters.AsNoTracking().Where(c=>c.IsActive),search);
        if (dispatchPointId.HasValue) query=query.Where(c=>c.DispatchPointId==dispatchPointId);
        var count = await query.CountAsync();
        var items = await query.OrderBy(c=>c.Name).ThenBy(c=>c.Id).Skip((number-1)*size).Take(size)
            .Select(c=>new {c.Id,c.Name,c.DispatchPointId,dispatchPointName=c.DispatchPoint==null?null:c.DispatchPoint.Name}).ToListAsync();
        return Results.Ok(Api.Page(items,number,size,count));
    }

    private static IQueryable<StoreCluster> Search(IQueryable<StoreCluster> query, string? search)
    {
        if (string.IsNullOrWhiteSpace(search)) return query;
        var term = search.Trim().ToUpperInvariant();
        return query.Where(c=>c.NormalizedName.Contains(term));
    }

    private static async Task<IResult> List(DistributionDb db, string? search, int page=1, int pageSize=20)
    {
        var (number,size) = Api.Paging(page,pageSize);
        var query = Search(db.StoreClusters.AsNoTracking().Where(c=>c.IsActive),search);
        var count = await query.CountAsync();
        var items = await Summaries(db,query.OrderBy(c=>c.Name).ThenBy(c=>c.Id).Skip((number-1)*size).Take(size)).ToListAsync();
        return Results.Ok(Api.Page(items,number,size,count));
    }

    private sealed record ClusterSummary(Guid Id,string Name,Guid? DefaultExecutiveId,string? DefaultExecutiveName,int StoreCount,DispatchOrigin? DispatchOrigin);

    private static IQueryable<ClusterSummary> Summaries(DistributionDb db,IQueryable<StoreCluster> query) =>
        query.Select(c=>new ClusterSummary(c.Id,c.Name,c.DefaultExecutiveId,
            db.Users.Where(u=>u.Id==c.DefaultExecutiveId).Select(u=>u.FullName).FirstOrDefault(),
            db.Stores.Count(s=>s.ClusterId==c.Id),
            c.DispatchPoint==null?null:new DispatchOrigin(c.DispatchPoint.Id,c.DispatchPoint.Name,c.DispatchPoint.Latitude,c.DispatchPoint.Longitude)));

    private static async Task<IResult> Detail(Guid id, DistributionDb db)
    {
        var cluster = await Summaries(db,db.StoreClusters.AsNoTracking().Where(c=>c.Id==id && c.IsActive)).SingleOrDefaultAsync();
        return cluster is null ? Results.NotFound() : Results.Ok(cluster);
    }

    private static async Task<IResult> Create(ClusterInput input, ClaimsPrincipal user, DistributionDb db)
    {
        var cluster = new StoreCluster {CreatedBy=Api.UserId(user)};
        await SetFields(cluster,input,db);
        db.StoreClusters.Add(cluster);
        await db.SaveChangesAsync();
        return Results.Created($"/api/v1/store-clusters/{cluster.Id}",cluster);
    }

    private static async Task<IResult> Update(Guid id, ClusterInput input, ClaimsPrincipal user, DistributionDb db)
    {
        await using var tx=await db.Database.BeginTransactionAsync();
        var cluster=(await ActiveDestination(db,id))!;
        await SetFields(cluster,input,db);
        cluster.UpdatedAt=DateTime.UtcNow;
        cluster.UpdatedBy=Api.UserId(user);
        await db.SaveChangesAsync();
        await tx.CommitAsync();
        return Results.NoContent();
    }

    private static async Task SetFields(StoreCluster cluster,ClusterInput input,DistributionDb db)
    {
        Api.Validate(("name",input.Name?.Trim().Length is >=2 and <=150,"Enter a cluster name between 2 and 150 characters."));
        var name=input.Name!.Trim();
        var normalized=name.ToUpperInvariant();
        Api.Check(!await db.StoreClusters.AnyAsync(c=>c.IsActive && c.Id!=cluster.Id && c.NormalizedName==normalized),
            "That cluster name is already in use.",409,"cluster_name_taken");
        Api.Validate(("defaultExecutiveId",input.DefaultExecutiveId is null ||
            await ActiveExecutives(db).AnyAsync(u=>u.Id==input.DefaultExecutiveId),"Choose an active delivery executive."));
        cluster.Name=name;
        cluster.NormalizedName=normalized;
        cluster.DefaultExecutiveId=input.DefaultExecutiveId;
    }

    private static IQueryable<AppUser> ActiveExecutives(DistributionDb db) =>
        (from user in db.Users
         join membership in db.UserRoles on user.Id equals membership.UserId
         join role in db.Roles on membership.RoleId equals role.Id
         join grant in db.RolePermissions on role.Id equals grant.RoleId
         join permission in db.Permissions on grant.PermissionId equals permission.Id
         where user.IsActive && role.Name=="DeliveryExecutive" && permission.Code==Permissions.AllocationsReadOwn
         select user).AsNoTracking();

    private static async Task<IResult> Archive(Guid id, ClaimsPrincipal user, DistributionDb db)
    {
        await using var tx=await db.Database.BeginTransactionAsync();
        var cluster=(await ActiveDestination(db,id))!;
        Api.Check(!await db.Stores.AnyAsync(s=>s.ClusterId==id),
            "Move or remove the stores in this cluster before archiving it.",409,"cluster_has_stores");
        cluster.IsActive=false;
        cluster.UpdatedAt=DateTime.UtcNow;
        cluster.UpdatedBy=Api.UserId(user);
        await db.SaveChangesAsync();
        await tx.CommitAsync();
        return Results.NoContent();
    }

    private static async Task<IResult> ChangeMembers(Guid id,MembershipInput input,ClaimsPrincipal user,DistributionDb db,bool remove)
    {
        Api.Validate(("stores",input.Stores is {Count:>0} && input.Stores.All(store=>store!=null) &&
            input.Stores.Select(store=>store.StoreId).Distinct().Count()==input.Stores.Count,"Select each store once."));
        var ids=input.Stores.Select(store=>store.StoreId).Order().ToArray();
        await using var tx=await db.Database.BeginTransactionAsync();
        await ActiveDestination(db,id);
        await LockStores(db,ids);
        var stores=await db.Stores.Where(s=>ids.Contains(s.Id)).ToDictionaryAsync(s=>s.Id);
        foreach (var change in input.Stores)
        {
            Api.Check(stores.TryGetValue(change.StoreId,out var store),"A selected store was not found.",404);
            if (remove) Api.Check(change.ExpectedClusterId==id,"Select stores that belong to this cluster.");
            CheckMembership(store!,change.ExpectedClusterId);
            store!.ClusterId=remove ? null : id;
            store.UpdatedAt=DateTime.UtcNow;
            store.UpdatedBy=Api.UserId(user);
        }
        await db.SaveChangesAsync();
        await tx.CommitAsync();
        return Results.NoContent();
    }

    // All membership writers lock the destination before taking any store locks.
    internal static async Task<StoreCluster?> ActiveDestination(DistributionDb db,Guid? id)
    {
        if (id is null) return null;
        await db.Database.ExecuteSqlInterpolatedAsync($"SELECT 1 FROM store_clusters WHERE id = {id.Value} FOR UPDATE");
        var cluster=await db.StoreClusters.FindAsync(id.Value);
        Api.Check(cluster is {IsActive:true},"This cluster is unavailable. Refresh and choose an active cluster.",409,"cluster_unavailable");
        return cluster;
    }

    internal static Task<int> LockStores(DistributionDb db,Guid[] ids) =>
        db.Database.ExecuteSqlInterpolatedAsync($"SELECT 1 FROM stores WHERE id = ANY({ids}) ORDER BY id FOR UPDATE");

    internal static void CheckMembership(Store store,Guid? expected)
    {
        Api.Check(store.ClusterId==expected,"A store changed clusters. Refresh and review the selection.",409,"cluster_membership_changed");
    }

    private static async Task<IResult> AllocationStores(Guid id,DistributionDb db,int? dispatchPointId=null)
    {
        await using var tx=await db.Database.BeginTransactionAsync(IsolationLevel.RepeatableRead);
        var cluster=await db.StoreClusters.AsNoTracking().SingleOrDefaultAsync(c=>c.Id==id && c.IsActive);
        Api.Check(cluster!=null,"This cluster is unavailable.",404);
        Api.Check(!dispatchPointId.HasValue||cluster!.DispatchPointId==dispatchPointId,
            "This cluster no longer belongs to the selected dispatch point. Refresh and review the selection.",409,"dispatch_cluster_changed");
        var preferred=await ActiveExecutives(db).Where(u=>u.Id==cluster!.DefaultExecutiveId).Select(u=>(Guid?)u.Id).SingleOrDefaultAsync();
        var stores=await db.Stores.AsNoTracking().Include(s=>s.Cluster).ThenInclude(c=>c!.DispatchPoint).Where(s=>s.ClusterId==id && s.IsActive)
            .OrderBy(s=>s.Name).ThenBy(s=>s.Id).ToListAsync();
        await tx.CommitAsync();
        return Results.Ok(new {cluster!.Id,cluster.Name,cluster.DispatchPointId,defaultExecutiveId=preferred,stores});
    }

    private static async Task<IResult> Nearby(double latitude,double longitude,DistributionDb db,double radiusKm=5,int page=1,int pageSize=20)
    {
        Api.Validate(("location",double.IsFinite(latitude) && double.IsFinite(longitude) &&
            latitude is >=-90 and <=90 && longitude is >=-180 and <=180,"Pick a valid reference location."),
            ("radiusKm",double.IsFinite(radiusKm) && radiusKm is >0 and <=1000,"Enter a radius between 0 and 1,000 km."));
        // Bound latitude in SQL before ranking exact distances. Longitude is handled by the distance formula.
        var latitudeSpan=radiusKm/110;
        var candidates=await db.Stores.AsNoTracking().Where(s=>s.IsActive && s.ClusterId==null &&
            s.Latitude>=latitude-latitudeSpan && s.Latitude<=latitude+latitudeSpan).ToListAsync();
        var matches=candidates.Select(s=>new NearbyStore(s,StoreEndpoints.Distance(latitude,longitude,s.Latitude,s.Longitude)/1000))
            .Where(s=>s.DistanceKm<=radiusKm).OrderBy(s=>s.DistanceKm).ThenBy(s=>s.Store.Id).ToList();
        var (number,size)=Api.Paging(page,pageSize);
        return Results.Ok(Api.Page(matches.Skip((number-1)*size).Take(size),number,size,matches.Count));
    }
}
