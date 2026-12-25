using System.Security.Claims;
using Microsoft.EntityFrameworkCore;

namespace Distribution.Api;

public enum StoreDeliveryStatus { Completed, Voided }

public sealed class StoreDelivery
{
    public Guid Id { get; set; } = Guid.CreateVersion7();
    public Guid StoreId { get; set; }
    public Guid CreatedBy { get; set; }
    public DateTime DeliveredAt { get; set; } = DateTime.UtcNow;
    public StoreDeliveryStatus Status { get; set; }
    public decimal TotalAmount { get; set; }
    public string? Notes { get; set; }
    public Guid IdempotencyKey { get; set; }
    public double? Latitude { get; set; }
    public double? Longitude { get; set; }
    public float? GpsAccuracyMeters { get; set; }
    public DateTime? VoidedAt { get; set; }
    public Guid? VoidedBy { get; set; }
    public string? VoidReason { get; set; }
    public List<StoreDeliveryItem> Items { get; set; } = [];
}

public sealed class StoreDeliveryItem
{
    public Guid Id { get; set; } = Guid.CreateVersion7();
    public Guid DeliveryId { get; set; }
    public Guid ProductId { get; set; }
    public string SkuSnapshot { get; set; } = "";
    public string ProductNameSnapshot { get; set; } = "";
    public int Quantity { get; set; }
    public decimal DefaultPriceSnapshot { get; set; }
    public decimal SuggestedPriceSnapshot { get; set; }
    public decimal UnitPrice { get; set; }
    public decimal LineTotal { get; set; }
}

public static class StoreDeliveryEndpoints
{
    public sealed record Line(Guid ProductId, int Quantity, decimal? UnitPrice);
    public sealed record CreateInput(Guid IdempotencyKey, List<Line> Items, string? Notes = null,
        double? Latitude = null, double? Longitude = null, float? GpsAccuracyMeters = null);
    public sealed record VoidInput(string? Reason);
    internal sealed class Summary
    {
        public Guid Id { get; init; }
        public Guid StoreId { get; init; }
        public string StoreName { get; init; } = "";
        public Guid? StoreImageId { get; init; }
        public Guid CreatedBy { get; init; }
        public string ActorName { get; init; } = "";
        public DateTime DeliveredAt { get; init; }
        public StoreDeliveryStatus Status { get; init; }
        public int LineCount { get; init; }
        public long Units { get; init; }
        public decimal TotalAmount { get; init; }
    }

    private static bool Can(ClaimsPrincipal user, string permission) => user.HasClaim("permission", permission);

    public static void Map(WebApplication app)
    {
        var group = app.MapGroup("/api/v1/deliveries");
        group.MapGet("/catalog", Catalog).RequireAuthorization(Permissions.DeliveriesCreate);
        group.MapGet("/", (DistributionDb db, DateTimeOffset? from, DateTimeOffset? to, Guid? storeId, Guid? createdBy,
            StoreDeliveryStatus? status, int page = 1, int pageSize = 20) =>
            List(db, Filter(db, from, to, storeId, createdBy, status), page, pageSize))
            .RequireAuthorization(Permissions.DeliveriesRead);
        group.MapGet("/{id:guid}", async (Guid id, ClaimsPrincipal user, DistributionDb db) =>
        {
            if (!Can(user, Permissions.DeliveriesRead) && !Can(user, Permissions.DeliveriesReadOwn)) return Results.Forbid();
            var query = Filter(db, null, null, null, Can(user, Permissions.DeliveriesRead) ? null : Api.UserId(user), null);
            var result = await Detail(db, query, id);
            return result is null ? Results.NotFound() : Results.Ok(result);
        }).RequireAuthorization();
        group.MapPost("/{id:guid}/void", Void).RequireAuthorization(Permissions.DeliveriesVoid);
        app.MapPost("/api/v1/stores/{storeId:guid}/deliveries", Create).RequireAuthorization(Permissions.DeliveriesCreate);
        app.MapGet("/api/v1/stores/{storeId:guid}/deliveries", (Guid storeId, ClaimsPrincipal user, DistributionDb db,
            int page = 1, int pageSize = 20) =>
        {
            if (!Can(user, Permissions.DeliveriesRead) && !Can(user, Permissions.DeliveriesReadOwn))
                return Task.FromResult<IResult>(Results.Forbid());
            return List(db, Filter(db, null, null, storeId,
                Can(user, Permissions.DeliveriesRead) ? null : Api.UserId(user), null), page, pageSize);
        }).RequireAuthorization();
        app.MapGet("/api/v1/me/store-deliveries", (ClaimsPrincipal user, DistributionDb db, Guid? storeId,
            int page = 1, int pageSize = 20, bool recent = false) => List(db,
            Filter(db, recent ? DateTimeOffset.UtcNow.AddMinutes(-10) : null, null, storeId, Api.UserId(user), null),
            page, pageSize))
            .RequireAuthorization(Permissions.DeliveriesReadOwn);
    }

    internal static IQueryable<StoreDelivery> Filter(DistributionDb db, DateTimeOffset? from, DateTimeOffset? to,
        Guid? storeId, Guid? actor, StoreDeliveryStatus? status)
    {
        var query = db.StoreDeliveries.AsNoTracking();
        if (from.HasValue && to.HasValue) Api.Check(from < to, "Choose a valid date range.");
        if (from.HasValue) query = query.Where(d => d.DeliveredAt >= from.Value.UtcDateTime);
        if (to.HasValue) query = query.Where(d => d.DeliveredAt < to.Value.UtcDateTime);
        if (storeId.HasValue) query = query.Where(d => d.StoreId == storeId);
        if (actor.HasValue) query = query.Where(d => d.CreatedBy == actor);
        if (status.HasValue) query = query.Where(d => d.Status == status);
        return query;
    }

    internal static IQueryable<Summary> Summaries(DistributionDb db, IQueryable<StoreDelivery> query) =>
        from delivery in query
        join store in db.Stores on delivery.StoreId equals store.Id
        join actor in db.Users on delivery.CreatedBy equals actor.Id
        select new Summary { Id = delivery.Id, StoreId = store.Id, StoreName = store.Name, StoreImageId = store.ImageId,
            CreatedBy = actor.Id, ActorName = actor.FullName, DeliveredAt = delivery.DeliveredAt, Status = delivery.Status,
            LineCount = delivery.Items.Count, Units = delivery.Items.Sum(x => (long)x.Quantity), TotalAmount = delivery.TotalAmount };

    private static async Task<IResult> List(DistributionDb db, IQueryable<StoreDelivery> query, int page, int pageSize)
    {
        var (number, size) = Api.Paging(page, pageSize);
        var count = await query.CountAsync();
        var rows = await Summaries(db, query).OrderByDescending(x => x.DeliveredAt).ThenByDescending(x => x.Id)
            .Skip((number - 1) * size).Take(size).ToListAsync();
        return Results.Ok(Api.Page(rows, number, size, count));
    }

    private static async Task<object?> Detail(DistributionDb db, IQueryable<StoreDelivery> query, Guid id, bool created = false)
    {
        var header = await (from d in query
                            join s in db.Stores on d.StoreId equals s.Id
                            join u in db.Users on d.CreatedBy equals u.Id
                            where d.Id == id
                            select new { Delivery = d, StoreName = s.Name, StoreImageId = s.ImageId, ActorName = u.FullName })
            .SingleOrDefaultAsync();
        if (header is null) return null;
        var delivery = header.Delivery;
        var items = await (from item in db.StoreDeliveryItems.AsNoTracking()
                           join product in db.Products on item.ProductId equals product.Id
                           where item.DeliveryId == id
                           orderby item.Id
                           select new { item.ProductId, Sku = item.SkuSnapshot, Name = item.ProductNameSnapshot,
                               product.ImageId, item.Quantity, item.DefaultPriceSnapshot, item.SuggestedPriceSnapshot,
                               item.UnitPrice, item.LineTotal, IsPriceOverridden = item.UnitPrice != item.SuggestedPriceSnapshot })
            .ToListAsync();
        return new
        {
            id, delivery.StoreId, header.StoreName, header.StoreImageId, delivery.CreatedBy, header.ActorName,
            delivery.DeliveredAt, Status = created ? StoreDeliveryStatus.Completed : delivery.Status,
            delivery.TotalAmount, delivery.Notes, delivery.Latitude, delivery.Longitude, delivery.GpsAccuracyMeters,
            VoidedAt = created ? null : delivery.VoidedAt, VoidedBy = created ? null : delivery.VoidedBy,
            VoidReason = created ? null : delivery.VoidReason, LineCount = items.Count, Units = items.Sum(x => (long)x.Quantity), items
        };
    }

    public static (decimal Min, decimal Max) PriceBand(decimal defaultPrice, decimal discount, decimal markup) =>
        (Math.Max(.01m, decimal.Ceiling(defaultPrice * (100m - discount)) / 100m),
            Math.Min(9999999999.99m, decimal.Floor(defaultPrice * (100m + markup)) / 100m));

    private static (decimal? Min, decimal? Max) Band(decimal defaultPrice, ClaimsPrincipal user, IConfiguration cfg)
    {
        if (Can(user, Permissions.DeliveriesPriceUnrestricted)) return (null, null);
        return PriceBand(defaultPrice, Math.Clamp(cfg.GetValue("Deliveries:MaxDiscountPercent", 20m), 0, 100),
            Math.Clamp(cfg.GetValue("Deliveries:MaxMarkupPercent", 10m), 0, 100));
    }

    private static async Task<IResult> Catalog(Guid storeId, string? search, ClaimsPrincipal user, DistributionDb db,
        IConfiguration cfg, int page = 1, int pageSize = 20)
    {
        Api.Check(await db.Stores.AnyAsync(s => s.Id == storeId && s.IsActive), "Store unavailable.", 404);
        var searchTerm = search?.Trim().ToUpperInvariant();
        var products = db.Products.AsNoTracking().Where(p => p.IsActive);
        if (!string.IsNullOrEmpty(searchTerm))
            products = products.Where(p => p.Sku.Contains(searchTerm) || p.Name.ToUpper().Contains(searchTerm));
        var (number, size) = Api.Paging(page, pageSize);
        var count = await products.CountAsync();
        var entries = await products.OrderBy(p => p.Sku).Skip((number - 1) * size).Take(size).Select(p => new
        {
            Product = p,
            StorePrice = db.StoreProductPrices.Where(price => price.StoreId == storeId && price.ProductId == p.Id)
                .Select(price => (decimal?)price.Price).FirstOrDefault()
        }).ToListAsync();
        return Results.Ok(Api.Page(entries.Select(entry =>
        {
            var p = entry.Product;
            var (min, max) = Band(p.DefaultPrice, user, cfg);
            return new { ProductId = p.Id, p.Sku, p.Name, p.UnitOfMeasure, p.ImageId, AvailableQuantity = p.QuantityOnHand,
                p.DefaultPrice, entry.StorePrice, SuggestedPrice = PriceResolver.Resolve(p.DefaultPrice, entry.StorePrice, null),
                MinPrice = min, MaxPrice = max };
        }), number, size, count));
    }

    private static async Task<IResult> Create(Guid storeId, CreateInput input, ClaimsPrincipal user,
        DistributionDb db, IConfiguration cfg)
    {
        Api.Validate(("idempotencyKey", input.IdempotencyKey != Guid.Empty, "A request ID is required."));
        var actor = Api.UserId(user);
        await using var transaction = await db.Database.BeginTransactionAsync();
        var key = $"store-delivery:{actor}:{input.IdempotencyKey}";
        await db.Database.ExecuteSqlInterpolatedAsync($"SELECT pg_advisory_xact_lock(hashtextextended({key}, 0))");
        var previous = await db.StoreDeliveries.AsNoTracking().Where(d => d.CreatedBy == actor && d.IdempotencyKey == input.IdempotencyKey)
            .Select(d => (Guid?)d.Id).SingleOrDefaultAsync();
        if (previous is { } saved)
            return Results.Created($"/api/v1/deliveries/{saved}", await Detail(db, db.StoreDeliveries.AsNoTracking(), saved, created: true));

        Api.Validate(
            ("items", input.Items is { Count: >= 1 and <= 50 } && input.Items.All(x => x is { Quantity: > 0, ProductId: var id } && id != Guid.Empty)
                && input.Items.Select(x => x.ProductId).Distinct().Count() == input.Items.Count, "Include 1 to 50 different products with positive whole quantities."),
            ("notes", input.Notes is null || input.Notes.Length <= 500, "Use 500 characters or fewer."),
            ("location", input.Latitude.HasValue == input.Longitude.HasValue &&
                (input.Latitude is null || input.Latitude is >= -90 and <= 90 && input.Longitude is >= -180 and <= 180) &&
                (input.GpsAccuracyMeters is null || input.Latitude.HasValue && input.GpsAccuracyMeters is >= 0 and <= float.MaxValue),
                "Use valid GPS coordinates and accuracy."));
        await db.Database.ExecuteSqlInterpolatedAsync($"SELECT 1 FROM stores WHERE id = {storeId} FOR UPDATE");
        Api.Check(await db.Stores.AnyAsync(s => s.Id == storeId && s.IsActive), "Store unavailable.", 404);
        var ids = input.Items.Select(x => x.ProductId).ToArray();
        var products = await LockProducts(db, ids);
        Api.Validate(("items", products.Count == ids.Length && products.Values.All(p => p.IsActive), "Choose active products."));
        var shortfalls = input.Items.Where(line => line.Quantity > products[line.ProductId].QuantityOnHand)
            .Select(line => new { products[line.ProductId].Sku, Requested = line.Quantity, Available = products[line.ProductId].QuantityOnHand })
            .ToArray();
        if (shortfalls.Length > 0)
            throw new ApiError(409, "Insufficient stock", new() { ["shortfalls"] = shortfalls }, "insufficient_stock");

        var standing = await db.StoreProductPrices.AsNoTracking().Where(p => p.StoreId == storeId && ids.Contains(p.ProductId))
            .ToDictionaryAsync(p => p.ProductId, p => (decimal?)p.Price);
        var delivery = new StoreDelivery { StoreId = storeId, CreatedBy = actor, IdempotencyKey = input.IdempotencyKey,
            Notes = input.Notes?.Trim(), Latitude = input.Latitude, Longitude = input.Longitude, GpsAccuracyMeters = input.GpsAccuracyMeters };
        foreach (var line in input.Items)
        {
            var p = products[line.ProductId];
            var suggested = PriceResolver.Resolve(p.DefaultPrice, standing.GetValueOrDefault(p.Id), null);
            var price = line.UnitPrice ?? suggested;
            Api.Validate(("items", Api.Money(price), "Use a positive price with at most two decimal places."));
            if (price != suggested && !Can(user, Permissions.DeliveriesOverridePrice)) return Results.Forbid();
            var (min, max) = Band(p.DefaultPrice, user, cfg);
            if (price < min || price > max)
                throw new ApiError(422, $"The price for {p.Sku} must be between {min} and {max}.",
                    new() { ["productId"] = p.Id, ["minPrice"] = min!, ["maxPrice"] = max! }, "delivery_price_out_of_range");
            var item = new StoreDeliveryItem { ProductId = p.Id, SkuSnapshot = p.Sku, ProductNameSnapshot = p.Name, Quantity = line.Quantity,
                DefaultPriceSnapshot = p.DefaultPrice, SuggestedPriceSnapshot = suggested, UnitPrice = price, LineTotal = price * line.Quantity };
            delivery.Items.Add(item);
            delivery.TotalAmount += item.LineTotal;
            ChangeStock(db, delivery, p, -line.Quantity, actor, StockChangeType.FieldDelivery);
        }
        db.StoreDeliveries.Add(delivery);
        await db.SaveChangesAsync();
        var response = await Detail(db, db.StoreDeliveries.AsNoTracking(), delivery.Id);
        await transaction.CommitAsync();
        return Results.Created($"/api/v1/deliveries/{delivery.Id}", response);
    }

    private static async Task<IResult> Void(Guid id, VoidInput input, ClaimsPrincipal user, DistributionDb db)
    {
        var reason = input.Reason?.Trim();
        Api.Validate(("reason", reason?.Length is > 0 and <= 500, "Enter a reason of up to 500 characters."));
        var actor = Api.UserId(user);
        await using var transaction = await db.Database.BeginTransactionAsync();
        await db.Database.ExecuteSqlInterpolatedAsync($"SELECT 1 FROM store_deliveries WHERE id = {id} FOR UPDATE");
        var delivery = await db.StoreDeliveries.Include(d => d.Items).SingleOrDefaultAsync(d => d.Id == id);
        if (delivery is null) return Results.NotFound();
        Api.Check(delivery.Status == StoreDeliveryStatus.Completed, "This delivery was already voided.", 409, "delivery_voided");
        var products = await LockProducts(db, delivery.Items.Select(x => x.ProductId).ToArray());
        foreach (var line in delivery.Items)
        {
            var p = products[line.ProductId];
            Api.Check((long)p.QuantityOnHand + line.Quantity <= int.MaxValue, "This reversal would exceed the stock limit.", 409);
            ChangeStock(db, delivery, p, line.Quantity, actor, StockChangeType.FieldDeliveryReversal, reason);
        }
        delivery.Status = StoreDeliveryStatus.Voided;
        delivery.VoidedAt = DateTime.UtcNow;
        delivery.VoidedBy = actor;
        delivery.VoidReason = reason;
        await db.SaveChangesAsync();
        await transaction.CommitAsync();
        return Results.NoContent();
    }

    private static async Task<Dictionary<Guid, Product>> LockProducts(DistributionDb db, Guid[] ids)
    {
        await db.Database.ExecuteSqlInterpolatedAsync($"SELECT 1 FROM products WHERE id = ANY({ids}) ORDER BY id FOR UPDATE");
        return await db.Products.Where(p => ids.Contains(p.Id)).ToDictionaryAsync(p => p.Id);
    }

    private static void ChangeStock(DistributionDb db, StoreDelivery delivery, Product product, int delta,
        Guid actor, StockChangeType type, string? reason = null)
    {
        product.QuantityOnHand += delta;
        product.UpdatedAt = DateTime.UtcNow;
        product.UpdatedBy = actor;
        db.ProductStockHistory.Add(new ProductStockHistory { ProductId = product.Id, QuantityDelta = delta,
            QuantityAfter = product.QuantityOnHand, ChangeType = type, CreatedBy = actor, Reason = reason,
            ReferenceType = "StoreDelivery", ReferenceId = delivery.Id });
    }
}
