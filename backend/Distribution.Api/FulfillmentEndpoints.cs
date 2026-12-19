using System.Data;
using System.Security.Claims;
using System.Text.Json;
using System.Text.Json.Serialization;
using Microsoft.EntityFrameworkCore;

namespace Distribution.Api;

public sealed class FulfillmentEvent
{
    public Guid AllocationId { get; set; }
    public int Revision { get; set; }
    public Guid RequestId { get; set; }
    public Guid ActorId { get; set; }
    public DateTime OccurredAt { get; set; }
    public string Kind { get; set; } = "";
    public Guid? StopId { get; set; }
    public string? Note { get; set; }
    public string Command { get; set; } = "";
    public string Data { get; set; } = "";
}

public static class FulfillmentEndpoints
{
    public enum ReturnCondition { Sellable, Damaged, Expired }

    public record Change(Guid RequestId, int Revision, string? Note);
    public sealed record DeliveryInput(Guid RequestId, int Revision, string? Note, List<DeliveryQuantity> Items)
        : Change(RequestId, Revision, Note);
    public sealed record PickupInput(Guid RequestId, int Revision, string? Note, List<ReturnQuantity> Items)
        : Change(RequestId, Revision, Note);
    public sealed record ReceiptInput(Guid RequestId, int Revision, string? Note, List<ReceiptQuantity> Items)
        : Change(RequestId, Revision, Note);

    public sealed record DeliveryQuantity(Guid ProductId, int Quantity, decimal? UnitPrice);
    public sealed record ReturnQuantity(Guid ProductId, int Quantity, ReturnCondition Condition);
    public sealed record ReceiptQuantity(string Key, int Sellable, int Damaged, int Expired)
    {
        [JsonIgnore] public long Total => (long)Sellable + Damaged + Expired;
    }

    private sealed record ExpectedReceipt(string Key, string Source, Guid? StopId, Guid ProductId,
        ReturnCondition Condition, int Expected);
    private sealed record ReceivedLine(string Key, int Sellable, int Damaged, int Expired, int Expected);
    private static readonly JsonSerializerOptions Json = new(JsonSerializerDefaults.Web)
    {
        Converters = { new JsonStringEnumConverter() }
    };

    public static void Map(RouteGroupBuilder manager, RouteGroupBuilder driver)
    {
        manager.MapGet("/{id:guid}/fulfillment", (Guid id, ClaimsPrincipal user, DistributionDb db) =>
            Read(db, user, id, own: false)).RequireAuthorization(Permissions.AllocationsRead);
        driver.MapGet("/{id:guid}/fulfillment", (Guid id, ClaimsPrincipal user, DistributionDb db) =>
            Read(db, user, id, own: true));
        driver.MapGet("/{id:guid}/return-catalog", Catalog).RequireAuthorization(Permissions.DeliveriesRecordOwn);

        var record = driver.MapGroup("/{id:guid}/fulfillment").RequireAuthorization(Permissions.DeliveriesRecordOwn);
        record.MapPut("/stops/{stopId:guid}/delivery", (Guid id, Guid stopId, DeliveryInput change, ClaimsPrincipal user, DistributionDb db) =>
            Write(db, user, id, true, "delivery", stopId, change, work => SaveDelivery(db, work, stopId, change, correction: false)));
        record.MapPost("/stops/{stopId:guid}/returns", (Guid id, Guid stopId, PickupInput change, ClaimsPrincipal user, DistributionDb db) =>
            Write(db, user, id, true, "pickup", stopId, change, work => SavePickup(db, work, stopId, change)));
        record.MapPost("/ready", (Guid id, Change change, ClaimsPrincipal user, DistributionDb db) =>
            Write(db, user, id, true, "ready", null, change, work => MarkReady(work)));

        var reconcile = manager.MapGroup("/{id:guid}/fulfillment").RequireAuthorization(Permissions.AllocationsUpdate);
        reconcile.MapPost("/enable", (Guid id, Change change, ClaimsPrincipal user, DistributionDb db) =>
            Write(db, user, id, false, "enabled", null, change, work =>
            {
                Api.Check(!work.Allocation.TrackingEnabled, "Delivery tracking is already enabled.", 409);
                work.Allocation.TrackingEnabled = true;
                return Task.FromResult<object?>(null);
            }));
        reconcile.MapPut("/stops/{stopId:guid}/delivery", (Guid id, Guid stopId, DeliveryInput change, ClaimsPrincipal user, DistributionDb db) =>
            Write(db, user, id, false, "correction", stopId, change, work => SaveDelivery(db, work, stopId, change, correction: true)));
        reconcile.MapPost("/receipt", (Guid id, ReceiptInput change, ClaimsPrincipal user, DistributionDb db) =>
            Write(db, user, id, false, "receipt", null, change, work => Receive(db, work, change)));
    }

    internal static Task<int> LockAllocation(DistributionDb db, Guid id) =>
        db.Database.ExecuteSqlInterpolatedAsync($"SELECT 1 FROM delivery_allocations WHERE id = {id} FOR UPDATE");

    private static async Task<IResult> Read(DistributionDb db, ClaimsPrincipal user, Guid id, bool own)
    {
        await using var tx = await db.Database.BeginTransactionAsync(IsolationLevel.RepeatableRead);
        var work = await Load(db, Api.UserId(user), id, own);
        var view = await View(db, work);
        await tx.CommitAsync();
        return Results.Ok(view);
    }

    private static async Task<IResult> Catalog(Guid id, string? search, ClaimsPrincipal user, DistributionDb db,
        int page = 1, int pageSize = 30)
    {
        var actor = Api.UserId(user);
        Api.Check(await db.DeliveryAllocations.AnyAsync(a=>a.Id==id && a.DeliveryExecutiveId==actor &&
            a.Status==AllocationStatus.Assigned && a.TrackingEnabled && a.ReadyForWarehouseAt==null),
            "This allocation is unavailable for return pickup.",404);

        var query = db.Products.AsNoTracking();
        if (!string.IsNullOrWhiteSpace(search))
        {
            var term = search.Trim().ToLowerInvariant();
            query = query.Where(p=>p.Sku.ToLower().Contains(term) || p.Name.ToLower().Contains(term));
        }
        var (number, size) = Api.Paging(page, pageSize);
        var count = await query.CountAsync();
        var rows = await query.OrderBy(p=>p.Sku).Skip((number-1)*size).Take(size)
            .Select(p=>new { productId=p.Id, p.Sku, p.Name }).ToListAsync();
        return Results.Ok(Api.Page(rows, number, size, count));
    }

    private static async Task<Work> Load(DistributionDb db, Guid actor, Guid id, bool own)
    {
        var query = db.DeliveryAllocations.AsQueryable();
        if (own) query = query.Where(a=>a.DeliveryExecutiveId==actor &&
            (a.Status==AllocationStatus.Assigned || a.Status==AllocationStatus.Completed));
        var allocation = await query.Include(a=>a.Stops).ThenInclude(s=>s.Items).SingleOrDefaultAsync(a=>a.Id==id);
        Api.Check(allocation!=null,"Allocation not found.",404);
        var events = await db.FulfillmentEvents.AsNoTracking().Where(e=>e.AllocationId==id)
            .OrderBy(e=>e.Revision).ToListAsync();
        return new Work(allocation!, events, actor);
    }

    private static async Task<IResult> Write<T>(DistributionDb db, ClaimsPrincipal user, Guid id, bool own,
        string kind, Guid? stopId, T change, Func<Work,Task<object?>> apply) where T : Change
    {
        Api.Validate(("requestId",change.RequestId!=Guid.Empty,"A request ID is required."),
            ("note",change.Note is null || change.Note.Length<=500,"Use 500 characters or fewer."));
        var actor = Api.UserId(user);
        await using var tx = await db.Database.BeginTransactionAsync();
        await LockAllocation(db, id);
        var work = await Load(db, actor, id, own);
        var allocation = work.Allocation;
        var command = JsonSerializer.Serialize(change, Json);
        var duplicate = work.Events.Find(e=>e.RequestId==change.RequestId);
        if (duplicate is not null)
        {
            Api.Check(duplicate.ActorId==actor && duplicate.Kind==kind && duplicate.StopId==stopId &&
                duplicate.Command==command, "This request ID was already used for another change.",409);
            return Results.NoContent();
        }

        Api.Check(allocation.Status==AllocationStatus.Assigned,"This allocation is closed or is not assigned.",409);
        Api.Check(allocation.FulfillmentRevision==change.Revision,
            "The allocation changed. Reload it before submitting.",409,"stale_fulfillment");
        Api.Check(kind=="enabled" || allocation.TrackingEnabled,"A manager must enable delivery tracking first.",409);
        if (own) Api.Check(allocation.ReadyForWarehouseAt==null,"This allocation has been submitted to the warehouse.",409);

        var data = await apply(work);
        var now = DateTime.UtcNow;
        allocation.FulfillmentRevision++;
        allocation.UpdatedAt = now;
        allocation.UpdatedBy = actor;
        db.FulfillmentEvents.Add(new FulfillmentEvent
        {
            AllocationId=id, Revision=allocation.FulfillmentRevision, RequestId=change.RequestId,
            ActorId=actor, OccurredAt=now, Kind=kind, StopId=stopId, Note=change.Note?.Trim(), Command=command,
            Data=JsonSerializer.Serialize(data, Json)
        });
        await db.SaveChangesAsync();
        await tx.CommitAsync();
        return Results.NoContent();
    }

    private static async Task<object?> SaveDelivery(DistributionDb db, Work work, Guid stopId, DeliveryInput change, bool correction)
    {
        var stop = work.Stop(stopId);
        var confirmed = work.Deliveries.ContainsKey(stopId);
        Api.Check(!confirmed || correction,"This stop has already been confirmed. Ask a manager to correct it.",409);
        if (correction)
        {
            Api.Check(confirmed,"The driver must confirm this stop before a manager can correct it.",409);
            Api.Validate(("note",!string.IsNullOrWhiteSpace(change.Note),"Enter a reason for the correction."));
        }
        Api.Validate(("items",change.Items!=null && change.Items.All(i=>i is {Quantity:>=0}) &&
            change.Items.Select(i=>i.ProductId).Distinct().Count()==change.Items.Count,
            "Use whole, nonnegative quantities and enter each SKU once."));

        var available = work.VehicleStock(stopId);
        var prices = Pricing(work, stop, await LoadPricing(db, work));
        var saved = new List<DeliveryQuantity>();
        foreach (var line in change.Items!.Where(i=>i.Quantity>0))
        {
            Api.Check(line.Quantity<=available.GetValueOrDefault(line.ProductId),
                "There are not enough units of this SKU left on the vehicle.",409,"vehicle_stock_shortfall");
            var price = prices[line.ProductId];
            Api.Check(line.UnitPrice==price,"A unit price changed. Reload and review the new price before confirming.",409,"delivery_price_changed");
            saved.Add(line with { UnitPrice=price });
        }
        return saved;
    }

    private static async Task<object?> SavePickup(DistributionDb db, Work work, Guid stopId, PickupInput change)
    {
        work.Stop(stopId);
        Api.Validate(("items",change.Items is {Count:>0} && change.Items.All(i=>i is {Quantity:>0} && Enum.IsDefined(i.Condition)) &&
            change.Items.Select(i=>(i.ProductId,i.Condition)).Distinct().Count()==change.Items.Count,
            "Enter a positive quantity once for each SKU and condition."));
        var ids = change.Items!.Select(i=>i.ProductId).Distinct().ToArray();
        Api.Validate(("items",await db.Products.CountAsync(p=>ids.Contains(p.Id))==ids.Length,
            "One or more SKUs are missing from the catalog."));
        return change.Items;
    }

    private static Task<object?> MarkReady(Work work)
    {
        Api.Check(work.Allocation.Stops.All(s=>work.Deliveries.ContainsKey(s.Id)),
            "Confirm delivery quantities at every store before warehouse handoff.",409);
        work.Allocation.ReadyForWarehouseAt = DateTime.UtcNow;
        return Task.FromResult<object?>(null);
    }

    private static async Task<object?> Receive(DistributionDb db, Work work, ReceiptInput change)
    {
        Api.Check(work.Allocation.ReadyForWarehouseAt!=null,"The driver must submit this allocation to the warehouse first.",409);
        var expected = work.Expected().ToDictionary(row=>row.Key);
        Api.Validate(("items",change.Items!=null && change.Items.Count==expected.Count &&
            change.Items.All(i=>i is {Key:not null,Sellable:>=0,Damaged:>=0,Expired:>=0} && expected.ContainsKey(i.Key)) &&
            change.Items.Select(i=>i.Key).Distinct().Count()==change.Items.Count,
            "Enter receipt counts for each expected line."));

        var received = new List<ReceivedLine>();
        foreach (var item in change.Items!)
        {
            var plan = expected[item.Key];
            Api.Validate(("items",item.Total<=plan.Expected,"Received units cannot exceed the expected quantity."),
                ("items",plan.Condition==ReturnCondition.Sellable || item.Sellable==0,
                    "Items collected as damaged or expired cannot be added to sellable stock."),
                ("note",item.Total==plan.Expected || !string.IsNullOrWhiteSpace(change.Note),
                    "Explain any missing units before closing."));
            received.Add(new ReceivedLine(item.Key,item.Sellable,item.Damaged,item.Expired,plan.Expected));
        }

        var credits = change.Items!.Where(i=>i.Sellable>0).ToList();
        var ids = credits.Select(i=>expected[i.Key].ProductId).Distinct().Order().ToArray();
        if (ids.Length>0)
        {
            await db.Database.ExecuteSqlInterpolatedAsync($"SELECT 1 FROM products WHERE id = ANY({ids}) ORDER BY id FOR UPDATE");
            var products = await db.Products.Where(p=>ids.Contains(p.Id)).ToDictionaryAsync(p=>p.Id);
            foreach (var credit in credits)
            {
                var plan = expected[credit.Key];
                var product = products[plan.ProductId];
                var quantity = (long)product.QuantityOnHand + credit.Sellable;
                Api.Check(quantity<=int.MaxValue,"This receipt would exceed the maximum stock quantity.",409);
                product.QuantityOnHand = (int)quantity;
                product.UpdatedAt = DateTime.UtcNow;
                product.UpdatedBy = work.Actor;
                db.ProductStockHistory.Add(new ProductStockHistory
                {
                    ProductId=product.Id, QuantityDelta=credit.Sellable, QuantityAfter=product.QuantityOnHand,
                    ChangeType=plan.StopId.HasValue ? StockChangeType.Return : StockChangeType.Receipt,
                    ReferenceType=plan.StopId.HasValue ? "CustomerReturn" : "UndeliveredStock",
                    ReferenceId=work.Allocation.Id, CreatedBy=work.Actor, Reason=change.Note?.Trim()
                });
            }
        }

        work.Allocation.Status = AllocationStatus.Completed;
        work.Allocation.CompletedAt = DateTime.UtcNow;
        return received;
    }

    private sealed record PricingData(Dictionary<Guid, decimal> Defaults, Dictionary<(Guid, Guid), decimal> Standing);

    private static async Task<PricingData> LoadPricing(DistributionDb db, Work work)
    {
        var ids = work.Loaded.Keys.ToArray();
        var storeIds = work.Allocation.Stops.Select(stop=>stop.StoreId).ToArray();
        var defaults = await db.Products.Where(p=>ids.Contains(p.Id)).ToDictionaryAsync(p=>p.Id,p=>p.DefaultPrice);
        var standing = await db.StoreProductPrices.Where(p=>storeIds.Contains(p.StoreId) && ids.Contains(p.ProductId))
            .ToDictionaryAsync(p=>(p.StoreId,p.ProductId),p=>p.Price);
        return new PricingData(defaults,standing);
    }

    private static Dictionary<Guid,decimal> Pricing(Work work, AllocationStop stop, PricingData data)
    {
        var planned = stop.Items.ToDictionary(i=>i.ProductId,i=>i.UnitPrice);
        var actual = work.Deliveries.GetValueOrDefault(stop.Id)?.ToDictionary(i=>i.ProductId,i=>i.UnitPrice!.Value);
        return data.Defaults.ToDictionary(pair=>pair.Key,pair=>
        {
            if (actual?.TryGetValue(pair.Key, out var confirmedPrice)==true) return confirmedPrice;
            if (planned.TryGetValue(pair.Key, out var allocatedPrice)) return allocatedPrice;
            decimal? standing = data.Standing.TryGetValue((stop.StoreId,pair.Key),out var saved) ? saved : null;
            return PriceResolver.Resolve(pair.Value, standing, null);
        });
    }

    private static async Task<object> View(DistributionDb db, Work work)
    {
        var allocation = work.Allocation;
        var expected = work.Expected();
        var productIds = work.Loaded.Keys.Concat(expected.Select(row=>row.ProductId)).Distinct().ToArray();
        var products = await db.Products.Where(p=>productIds.Contains(p.Id))
            .ToDictionaryAsync(p=>p.Id,p=>new { p.Sku,p.Name });
        var storeIds = allocation.Stops.Select(s=>s.StoreId).ToArray();
        var stores = await db.Stores.Where(s=>storeIds.Contains(s.Id)).ToDictionaryAsync(s=>s.Id,s=>s.Name);
        var actorIds = work.Events.Select(e=>e.ActorId).Distinct().ToArray();
        var actors = await db.Users.Where(u=>actorIds.Contains(u.Id)).ToDictionaryAsync(u=>u.Id,u=>u.FullName);
        var pricing = await LoadPricing(db, work);
        var stops = new List<object>();
        foreach (var stop in allocation.Stops.OrderBy(s=>s.Sequence))
        {
            var prices = Pricing(work, stop, pricing);
            var planned = stop.Items.ToDictionary(i=>i.ProductId,i=>i.Quantity);
            var actual = work.Deliveries.GetValueOrDefault(stop.Id)?.ToDictionary(i=>i.ProductId,i=>i.Quantity);
            var available = work.VehicleStock(stop.Id);
            stops.Add(new
            {
                stopId=stop.Id, storeName=stores[stop.StoreId], confirmed=actual!=null,
                items=prices.Keys.OrderBy(id=>products[id].Sku).Select(id=>new
                {
                    productId=id, products[id].Sku, products[id].Name, planned=planned.GetValueOrDefault(id),
                    delivered=actual?.GetValueOrDefault(id), available=available.GetValueOrDefault(id), unitPrice=prices[id]
                })
            });
        }

        var receiptEvent = work.Events.Find(e=>e.Kind=="receipt");
        var received = receiptEvent is null ? new Dictionary<string,ReceivedLine>() :
            Parse<ReceivedLine>(receiptEvent).ToDictionary(row=>row.Key);
        return new
        {
            allocation.FulfillmentRevision, allocation.TrackingEnabled, allocation.ReadyForWarehouseAt, allocation.CompletedAt,
            allocation.Status, stops,
            receipt=expected.Select(row=>new
            {
                row.Key,row.Source,row.StopId,row.ProductId,row.Expected,row.Condition,
                products[row.ProductId].Sku,products[row.ProductId].Name,
                storeName=row.StopId is Guid id ? stores[work.Stop(id).StoreId] : null,
                received=received.GetValueOrDefault(row.Key)
            }),
            activity=work.Events.Select(e=>new
            {
                e.Revision,e.Kind,e.StopId,e.Note,e.OccurredAt,
                actorName=actors.GetValueOrDefault(e.ActorId),
                deliveries=e.Kind is "delivery" or "correction" ? Parse<DeliveryQuantity>(e) : null
            })
        };
    }

    private static List<T> Parse<T>(FulfillmentEvent entry) => JsonSerializer.Deserialize<List<T>>(entry.Data, Json)!;

    private sealed class Work(DeliveryAllocation allocation, List<FulfillmentEvent> events, Guid actor)
    {
        public DeliveryAllocation Allocation { get; } = allocation;
        public List<FulfillmentEvent> Events { get; } = events;
        public Guid Actor { get; } = actor;
        public Dictionary<Guid,int> Loaded { get; } = allocation.Stops.SelectMany(s=>s.Items).GroupBy(i=>i.ProductId)
            .ToDictionary(g=>g.Key,g=>g.Sum(i=>i.Quantity));
        public Dictionary<Guid,List<DeliveryQuantity>> Deliveries { get; } = events.Where(e=>e.Kind is "delivery" or "correction")
            .GroupBy(e=>e.StopId!.Value).ToDictionary(g=>g.Key,g=>Parse<DeliveryQuantity>(g.Last()));

        public AllocationStop Stop(Guid id)
        {
            var stop = Allocation.Stops.Find(s=>s.Id==id);
            Api.Check(stop!=null,"Store stop not found on this allocation.",404);
            return stop!;
        }

        public Dictionary<Guid,int> VehicleStock(Guid? exceptStop = null)
        {
            var remaining = new Dictionary<Guid,int>(Loaded);
            foreach (var stop in Deliveries)
                if (stop.Key!=exceptStop)
                    foreach (var line in stop.Value) remaining[line.ProductId] -= line.Quantity;
            return remaining;
        }

        public List<ExpectedReceipt> Expected()
        {
            var rows = VehicleStock().Where(pair=>pair.Value>0)
                .Select(pair=>new ExpectedReceipt($"vehicle:{pair.Key}","Undelivered",null,pair.Key,ReturnCondition.Sellable,pair.Value))
                .ToList();
            foreach (var entry in Events.Where(e=>e.Kind=="pickup"))
                rows.AddRange(Parse<ReturnQuantity>(entry).Select(i=>new ExpectedReceipt(
                    $"return:{entry.RequestId}:{i.ProductId}:{i.Condition}","CustomerReturn",entry.StopId,i.ProductId,i.Condition,i.Quantity)));
            return rows;
        }
    }
}
