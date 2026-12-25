using System.Security.Claims;
using Microsoft.EntityFrameworkCore;

namespace Distribution.Api;

public static class AllocationEndpoints
{
    public record ItemInput(Guid ProductId,int Quantity,decimal? UnitPrice,bool SaveAsStorePrice);
    public record StopInput(Guid StoreId,int Sequence,List<ItemInput> Items,Guid? SourceClusterId=null);
    public record AllocationInput(Guid DeliveryExecutiveId,DateOnly DeliveryDate,string? Notes,List<StopInput> Stops,int? DispatchPointId=null);
    public static void Map(WebApplication app)
    {
        var g=app.MapGroup("/api/v1/allocations");
        g.MapPost("/",async(AllocationInput x,ClaimsPrincipal user,DistributionDb db,IConfiguration config)=>{
            await using var tx=await db.Database.BeginTransactionAsync();
            var allocation=await Build(x,Api.UserId(user),db,config);
            db.DeliveryAllocations.Add(allocation);await db.SaveChangesAsync();await tx.CommitAsync();
            return Results.Created($"/api/v1/allocations/{allocation.Id}",allocation);
        }).RequireAuthorization(Permissions.AllocationsCreate);
        g.MapGet("/",async(DateOnly? date,Guid? executiveId,AllocationStatus? status,DistributionDb db,int page=1,int pageSize=20)=>{
            var q=db.DeliveryAllocations.AsNoTracking().AsQueryable();if(date.HasValue)q=q.Where(a=>a.DeliveryDate==date.Value);if(executiveId.HasValue)q=q.Where(a=>a.DeliveryExecutiveId==executiveId.Value);if(status.HasValue)q=q.Where(a=>a.Status==status.Value);
            var (pg,size)=Api.Paging(page,pageSize);var count=await q.CountAsync();var items=await q.OrderByDescending(a=>a.DeliveryDate).Skip((pg-1)*size).Take(size).Include(a=>a.Stops).ToListAsync();await Enrich(items,db);return Results.Ok(Api.Page(items,pg,size,count));
        }).RequireAuthorization(Permissions.AllocationsRead);
        g.MapGet("/{id:guid}",async(Guid id,DistributionDb db)=>{var a=await db.DeliveryAllocations.AsNoTracking().Include(a=>a.Stops).ThenInclude(s=>s.Items).SingleOrDefaultAsync(a=>a.Id==id);if(a is null)return Results.NotFound();await Enrich([a],db);return Results.Ok(a);}).RequireAuthorization(Permissions.AllocationsRead);
        g.MapPut("/{id:guid}",async(Guid id,AllocationInput x,ClaimsPrincipal user,DistributionDb db,IConfiguration config)=>{
            await using var tx=await db.Database.BeginTransactionAsync();
            await FulfillmentEndpoints.LockAllocation(db,id);
            var current=await db.DeliveryAllocations.Include(a=>a.Stops).ThenInclude(s=>s.Items).SingleOrDefaultAsync(a=>a.Id==id);
            Api.Check(current!=null,"Allocation not found",404);Api.Check(current!.Status==AllocationStatus.Draft,"Only drafts can be edited",409);
            var next=await Build(x,Api.UserId(user),db,config,current.Stops.ToDictionary(stop=>stop.StoreId));
            db.AllocationItems.RemoveRange(current.Stops.SelectMany(s=>s.Items));db.AllocationStops.RemoveRange(current.Stops);
            await db.SaveChangesAsync();
            current.DeliveryExecutiveId=next.DeliveryExecutiveId;current.DeliveryDate=next.DeliveryDate;current.Notes=next.Notes;
            current.DispatchPointId=next.DispatchPointId;current.DispatchOrigin=next.DispatchOrigin;
            current.Stops=next.Stops;
            foreach(var stop in current.Stops) stop.AllocationId=current.Id;
            db.AllocationStops.AddRange(current.Stops);
            current.UpdatedAt=DateTime.UtcNow;current.UpdatedBy=Api.UserId(user);
            await db.SaveChangesAsync();await tx.CommitAsync();return Results.Ok(current);
        }).RequireAuthorization(Permissions.AllocationsUpdate);
        g.MapGet("/pricing-preview",async(Guid storeId,Guid productId,DistributionDb db)=>{
            var p=await db.Products.FindAsync(productId);Api.Check(p!=null,"Product not found",404);
            var standing=await db.StoreProductPrices.Where(x=>x.StoreId==storeId&&x.ProductId==productId).Select(x=>(decimal?)x.Price).SingleOrDefaultAsync();
            return Results.Ok(new{defaultPrice=p!.DefaultPrice,storePrice=standing,effectivePrice=PriceResolver.Resolve(p.DefaultPrice,standing,null)});
        }).RequireAuthorization(Permissions.AllocationsCreate);
        g.MapPost("/{id:guid}/assign",async(Guid id,ClaimsPrincipal user,DistributionDb db,IConfiguration config)=>{
            await using var tx=await db.Database.BeginTransactionAsync(System.Data.IsolationLevel.Serializable);
            await FulfillmentEndpoints.LockAllocation(db,id);
            var allocation=await db.DeliveryAllocations.Include(a=>a.Stops).ThenInclude(s=>s.Items).SingleOrDefaultAsync(a=>a.Id==id);
            Api.Check(allocation!=null,"Allocation not found",404);Api.Check(allocation!.Status==AllocationStatus.Draft,"Only drafts can be assigned",409);
            var stopIds=allocation.Stops.Select(s=>s.StoreId).ToArray();
            var point=await ResolveOrigin(db,config,allocation.DispatchPointId);
            var stores=await ReadStops(db,stopIds,DispatchPointEndpoints.Enabled(config));
            Api.Check(stores.Count==stopIds.Length,"Allocation contains an inactive store",409);
            CheckCoverage(stores.Values,point,DispatchPointEndpoints.Enabled(config));
            allocation.DispatchPointId=point?.Id;
            allocation.DispatchOrigin=point?.Origin();
            allocation.DispatchName=point?.Name;
            allocation.DispatchLatitude=point?.Latitude;
            allocation.DispatchLongitude=point?.Longitude;
            var totals=allocation.Stops.SelectMany(s=>s.Items).GroupBy(i=>i.ProductId).ToDictionary(g=>g.Key,g=>g.Sum(i=>i.Quantity));
            var ids=totals.Keys.OrderBy(x=>x).ToArray();
            // PostgreSQL row locks serialize competing assignments for the same SKUs.
            await db.Database.ExecuteSqlInterpolatedAsync($"SELECT 1 FROM products WHERE id = ANY({ids}) ORDER BY id FOR UPDATE");
            var products=await db.Products.Where(p=>ids.Contains(p.Id)).ToDictionaryAsync(p=>p.Id);
            var shortfalls=totals.Where(t=>!products.ContainsKey(t.Key)||!products[t.Key].IsActive||products[t.Key].QuantityOnHand<t.Value)
                .Select(t=>new{sku=products.TryGetValue(t.Key,out var p)?p.Sku:t.Key.ToString(),requested=t.Value,available=p?.QuantityOnHand??0}).ToList();
            if(shortfalls.Count>0)throw new ApiError(409,"Insufficient stock",new(){["shortfalls"]=shortfalls},"insufficient_stock");
            foreach(var t in totals) {var p=products[t.Key];p.QuantityOnHand-=t.Value;p.UpdatedAt=DateTime.UtcNow;p.UpdatedBy=Api.UserId(user);db.ProductStockHistory.Add(new ProductStockHistory{ProductId=p.Id,ChangeType=StockChangeType.Allocation,QuantityDelta=-t.Value,QuantityAfter=p.QuantityOnHand,ReferenceType="DeliveryAllocation",ReferenceId=id,CreatedBy=Api.UserId(user)});}
            allocation.TrackingEnabled=true;allocation.Status=AllocationStatus.Assigned;allocation.AssignedAt=DateTime.UtcNow;allocation.UpdatedAt=DateTime.UtcNow;allocation.UpdatedBy=Api.UserId(user);
            await db.SaveChangesAsync();await tx.CommitAsync();return Results.Ok(allocation);
        }).RequireAuthorization(Permissions.AllocationsUpdate);
        g.MapPost("/{id:guid}/cancel",async(Guid id,ClaimsPrincipal user,DistributionDb db)=>{
            await using var tx=await db.Database.BeginTransactionAsync(System.Data.IsolationLevel.Serializable);
            await FulfillmentEndpoints.LockAllocation(db, id);
            var allocation=await db.DeliveryAllocations.Include(a=>a.Stops).ThenInclude(s=>s.Items).SingleOrDefaultAsync(a=>a.Id==id);
            Api.Check(allocation!=null,"Allocation not found",404);Api.Check(allocation!.Status is AllocationStatus.Draft or AllocationStatus.Assigned,"This allocation can no longer be cancelled.",409);
            Api.Check(!await db.FulfillmentEvents.AnyAsync(e=>e.AllocationId==id&&(e.Kind=="delivery"||e.Kind=="pickup")),
                "Delivery activity has been recorded. Use warehouse reconciliation to close this allocation.",409,"delivery_started");
            if(allocation.Status==AllocationStatus.Assigned){
                var totals=allocation.Stops.SelectMany(s=>s.Items).GroupBy(i=>i.ProductId).ToDictionary(g=>g.Key,g=>g.Sum(i=>i.Quantity));
                var ids=totals.Keys.OrderBy(x=>x).ToArray();await db.Database.ExecuteSqlInterpolatedAsync($"SELECT 1 FROM products WHERE id = ANY({ids}) ORDER BY id FOR UPDATE");
                var products=await db.Products.Where(p=>ids.Contains(p.Id)).ToDictionaryAsync(p=>p.Id);
                foreach(var t in totals){var p=products[t.Key];p.QuantityOnHand+=t.Value;p.UpdatedAt=DateTime.UtcNow;p.UpdatedBy=Api.UserId(user);db.ProductStockHistory.Add(new ProductStockHistory{ProductId=p.Id,ChangeType=StockChangeType.AllocationReversal,QuantityDelta=t.Value,QuantityAfter=p.QuantityOnHand,ReferenceType="DeliveryAllocation",ReferenceId=id,CreatedBy=Api.UserId(user)});}
            }
            allocation.Status=AllocationStatus.Cancelled;allocation.CancelledAt=DateTime.UtcNow;allocation.UpdatedAt=DateTime.UtcNow;allocation.UpdatedBy=Api.UserId(user);
            await db.SaveChangesAsync();await tx.CommitAsync();return Results.Ok(allocation);
        }).RequireAuthorization(Permissions.AllocationsUpdate);
        var own=app.MapGroup("/api/v1/me/allocations").RequireAuthorization(Permissions.AllocationsReadOwn);
        own.MapGet("/",async(ClaimsPrincipal user,DistributionDb db,int page=1,int pageSize=20,bool includeCompleted=false)=>{
            var uid=Api.UserId(user);var q=db.DeliveryAllocations.AsNoTracking().Where(a=>a.DeliveryExecutiveId==uid&&(a.Status==AllocationStatus.Assigned||includeCompleted&&a.Status==AllocationStatus.Completed));
            var (pg,size)=Api.Paging(page,pageSize);var count=await q.CountAsync();var items=await q.OrderByDescending(a=>a.DeliveryDate).Skip((pg-1)*size).Take(size).Include(a=>a.Stops).ToListAsync();await Enrich(items,db);return Results.Ok(Api.Page(items,pg,size,count));
        });
        own.MapGet("/{id:guid}",async(Guid id,ClaimsPrincipal user,DistributionDb db)=>{var a=await db.DeliveryAllocations.AsNoTracking().Include(a=>a.Stops).ThenInclude(s=>s.Items).SingleOrDefaultAsync(a=>a.Id==id&&a.DeliveryExecutiveId==Api.UserId(user)&&(a.Status==AllocationStatus.Assigned||a.Status==AllocationStatus.Completed));if(a is null)return Results.NotFound();await Enrich([a],db);return Results.Ok(a);});
        FulfillmentEndpoints.Map(g, own);
    }
    private static async Task Enrich(IEnumerable<DeliveryAllocation> allocations,DistributionDb db)
    {
        var rows=allocations.ToArray();
        if(rows.Length==0)return;
        var executiveIds=rows.Select(a=>a.DeliveryExecutiveId).Distinct().ToArray();
        var names=await db.Users.AsNoTracking().Where(u=>executiveIds.Contains(u.Id)).Select(u=>new{u.Id,u.FullName}).ToDictionaryAsync(u=>u.Id,u=>u.FullName);
        var allocationIds=rows.Select(a=>a.Id).ToArray();
        var quantities=await (from stop in db.AllocationStops join item in db.AllocationItems on stop.Id equals item.StopId
            where allocationIds.Contains(stop.AllocationId) group item by stop.AllocationId into lines
            select new {Id=lines.Key,Total=lines.Sum(line=>(long)line.Quantity)}).ToDictionaryAsync(x=>x.Id,x=>x.Total);
        var active = await db.FulfillmentEvents.AsNoTracking().Where(e=>allocationIds.Contains(e.AllocationId) && (e.Kind=="delivery" || e.Kind=="pickup"))
            .Select(e=>e.AllocationId).Distinct().ToListAsync();
        var activeIds = active.ToHashSet();
        var draftPointIds=rows.Where(a=>a.Status==AllocationStatus.Draft && a.DispatchPointId.HasValue).Select(a=>a.DispatchPointId!.Value).Distinct().ToArray();
        var draftPoints=draftPointIds.Length==0?new Dictionary<int,DispatchPoint>():
            await db.DispatchPoints.AsNoTracking().Where(p=>draftPointIds.Contains(p.Id) && p.IsActive).ToDictionaryAsync(p=>p.Id);
        foreach(var row in rows){
            row.HasDeliveryActivity=activeIds.Contains(row.Id);row.ExecutiveName=names.GetValueOrDefault(row.DeliveryExecutiveId);row.TotalQuantity=quantities.GetValueOrDefault(row.Id);
            if (row.DispatchPointId is { } pointId)
                row.DispatchOrigin=row.Status==AllocationStatus.Draft?draftPoints.GetValueOrDefault(pointId)?.Origin():
                    row.DispatchName is { } name && row.DispatchLatitude is { } lat && row.DispatchLongitude is { } lon
                        ? new DispatchOrigin(pointId,name,lat,lon):null;
        }
        var stops=rows.SelectMany(a=>a.Stops).ToArray();
        var ids=stops.Select(s=>s.StoreId).Distinct().ToArray();
        var stores=await db.Stores.AsNoTracking().Where(s=>ids.Contains(s.Id)).Select(s=>new{s.Id,s.Name,s.Latitude,s.Longitude,s.PhoneNumber,s.ImageId}).ToDictionaryAsync(s=>s.Id);
        foreach(var stop in stops)if(stores.TryGetValue(stop.StoreId,out var store)){stop.StoreName=store.Name;stop.PhoneNumber=store.PhoneNumber;stop.Latitude=store.Latitude;stop.Longitude=store.Longitude;stop.ImageId=store.ImageId;}
        var items = stops.SelectMany(stop => stop.Items).ToArray();
        var productIds = items.Select(item => item.ProductId).Distinct().ToArray();
        var photos = await db.Products.AsNoTracking().Where(p => productIds.Contains(p.Id))
            .ToDictionaryAsync(p => p.Id, p => p.ImageId);
        foreach (var item in items) item.ImageId = photos.GetValueOrDefault(item.ProductId);
    }
    private static async Task<DeliveryAllocation> Build(AllocationInput x,Guid actor,DistributionDb db,IConfiguration config,
        IReadOnlyDictionary<Guid,AllocationStop>? previousStops=null)
    {
        Api.Check(x.DeliveryDate>=DateOnly.FromDateTime(DateTime.UtcNow)&&x.Stops is {Count:>0}&&x.Stops.Select(s=>s.StoreId).Distinct().Count()==x.Stops.Count&&x.Stops.Select(s=>s.Sequence).Distinct().Count()==x.Stops.Count,"Invalid date or stops");
        Api.Check(await db.DeliveryAssignees().AnyAsync(user=>user.Id==x.DeliveryExecutiveId),
            "Choose an active delivery assignee.");
        var point=await ResolveOrigin(db,config,x.DispatchPointId);
        var strict=DispatchPointEndpoints.Enabled(config);
        var allocation=new DeliveryAllocation{DeliveryExecutiveId=x.DeliveryExecutiveId,DeliveryDate=x.DeliveryDate,Notes=x.Notes,CreatedBy=actor,
            DispatchPointId=point?.Id,DispatchOrigin=point?.Origin()};
        var requestedStores=x.Stops.Select(stop=>stop.StoreId).ToArray();
        var stores=await ReadStops(db,requestedStores,strict);
        CheckCoverage(stores.Values,point,strict);
        foreach(var stop in x.Stops){
            Api.Check(stop.Sequence>0&&stop.Items is {Count:>0}&&stop.Items.Select(i=>i.ProductId).Distinct().Count()==stop.Items.Count,"Invalid stop or duplicate product");
            Api.Check(stores.TryGetValue(stop.StoreId,out var store),"Store inactive or missing");
            var row=new AllocationStop{StoreId=stop.StoreId,Sequence=stop.Sequence};
            var previous=previousStops?.GetValueOrDefault(stop.StoreId);
            if (previous?.SourceClusterId!=null && (!strict||previous.SourceClusterId==store!.ClusterId))
            {
                row.SourceClusterId=previous.SourceClusterId;
                row.SourceClusterName=previous.SourceClusterName;
            }
            else if (stop.SourceClusterId.HasValue)
            {
                Api.Check(store!.ClusterId==stop.SourceClusterId && store.Cluster is {IsActive:true},
                    "An imported store changed clusters. Review the cluster and reload its stops.",409,"cluster_membership_changed");
                row.SourceClusterId=store.ClusterId;
                row.SourceClusterName=store.Cluster!.Name;
            }
            foreach(var input in stop.Items){
                Api.Check(input.Quantity>0&&(!input.UnitPrice.HasValue||Api.Money(input.UnitPrice.Value)),"Invalid quantity or price");
                var product=await db.Products.AsNoTracking().SingleOrDefaultAsync(p=>p.Id==input.ProductId&&p.IsActive);Api.Check(product!=null,"Product inactive or missing");
                var standing=await db.StoreProductPrices.SingleOrDefaultAsync(p=>p.StoreId==stop.StoreId&&p.ProductId==input.ProductId);
                var price=PriceResolver.Resolve(product!.DefaultPrice,standing?.Price,input.UnitPrice);Api.Check(Api.Money(price),"Invalid resolved price");
                row.Items.Add(new AllocationItem{ProductId=input.ProductId,Quantity=input.Quantity,DefaultPriceSnapshot=product.DefaultPrice,UnitPrice=price,IsPriceOverridden=price!=product.DefaultPrice});
                if(input.SaveAsStorePrice){if(standing==null)db.StoreProductPrices.Add(new StoreProductPrice{StoreId=stop.StoreId,ProductId=input.ProductId,Price=price,UpdatedBy=actor});else{standing.Price=price;standing.UpdatedBy=actor;standing.UpdatedAt=DateTime.UtcNow;}}
            }
            allocation.Stops.Add(row);
        }
        return allocation;
    }

    private static async Task<DispatchPoint?> ResolveOrigin(DistributionDb db,IConfiguration config,int? id)
    {
        if (DispatchPointEndpoints.Enabled(config))
        {
            Api.Check(id.HasValue,"Choose a dispatch point for this allocation.",409,"dispatch_point_required");
            return await DispatchPointEndpoints.LockActive(db,id!.Value);
        }
        Api.Check(!id.HasValue||id==DispatchPointEndpoints.LegacyId,
            "Multiple dispatch points are not enabled yet.",409,"dispatch_setup_pending");
        return await db.DispatchPoints.AsNoTracking().SingleOrDefaultAsync(p=>p.Id==DispatchPointEndpoints.LegacyId && p.IsActive);
    }

    private static async Task<Dictionary<Guid,Store>> ReadStops(DistributionDb db,Guid[] ids,bool strict)
    {
        var query=db.Stores.AsNoTracking().Where(s=>ids.Contains(s.Id));
        if (strict)
        {
            var clusterIds=await query.Where(s=>s.ClusterId!=null).Select(s=>s.ClusterId!.Value).Distinct().ToArrayAsync();
            await DispatchPointEndpoints.LockClusters(db,clusterIds);
            await StoreClusterEndpoints.LockStores(db,ids);
            Api.Check(!await query.AnyAsync(s=>s.ClusterId!=null && !clusterIds.Contains(s.ClusterId.Value)),
                "A store changed clusters. Refresh and review the stops.",409,"cluster_membership_changed");
        }
        return await query.Include(s=>s.Cluster).Where(s=>s.IsActive).ToDictionaryAsync(s=>s.Id);
    }

    private static void CheckCoverage(IEnumerable<Store> stores,DispatchPoint? point,bool strict)
    {
        if (!strict) return;
        var excluded=stores.Where(s=>s.ClusterId!=null && (s.Cluster is not {IsActive:true}||s.Cluster.DispatchPointId!=point!.Id))
            .OrderBy(s=>s.Name).Take(4).Select(s=>s.Name).ToArray();
        if (excluded.Length>0)
        {
            static string ShortName(string name)=>name.Length<=36?name:name[..35]+"…";
            var names=string.Join(", ",excluded.Take(3).Select(ShortName))+(excluded.Length>3?" and others":"");
            throw new ApiError(409,$"Review stops outside {ShortName(point!.Name)}: {names}. Move their clusters or remove the stops.",
                null,"dispatch_coverage_changed");
        }
    }
}
