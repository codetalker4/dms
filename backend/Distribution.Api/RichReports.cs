using System.Globalization;
using System.Text;
using Microsoft.EntityFrameworkCore;

namespace Distribution.Api;

internal static class RichReports
{
    private sealed record Event(Guid Id, DateTime Timestamp, decimal Value, decimal? Previous, decimal? Change,
        string? ChangeType, string? Reason, Guid? ActorId, string? ActorName, string? ReferenceType,
        Guid? ReferenceId, string? ReferenceName)
    {
        public decimal? ChangePercent => Previous is > 0 && Change.HasValue ? Change / Previous * 100 : null;
        public object? ChangeBy => ActorId is { } id ? new { Id=id, Name=ActorName } : null;
        public object? Reference => ReferenceId is { } id ? new { Type=ReferenceType, Id=id, DisplayName=ReferenceName } : null;
        public string? ReasonText => Reason;
    }

    private sealed record Point(Guid? Id, DateTime Timestamp, decimal Value, Event? Event);

    internal static async Task<IResult> Inventory(DistributionDb db, IConfiguration cfg, string? search, string? status,
        string? sort, bool descending, int page, int pageSize)
    {
        var threshold = cfg.GetValue("Inventory:LowStockThreshold", 10);
        var q = db.Products.AsNoTracking().Where(p => p.IsActive);
        if (!string.IsNullOrWhiteSpace(search))
        {
            var term = search.Trim().ToUpperInvariant();
            q = q.Where(p => p.Sku.Contains(term) || p.Name.ToUpper().Contains(term));
        }
        q = status switch
        {
            "LowStock" => q.Where(p => p.QuantityOnHand > 0 && p.QuantityOnHand <= threshold),
            "OutOfStock" => q.Where(p => p.QuantityOnHand == 0),
            "InStock" => q.Where(p => p.QuantityOnHand > threshold),
            null => q,
            _ => throw new ApiError(400,"Unknown inventory status.")
        };
        var ordered = sort switch
        {
            "stock" => Order(q,p=>p.QuantityOnHand,descending),
            "price" => Order(q,p=>p.DefaultPrice,descending),
            "name" => Order(q,p=>p.Name,descending),
            "stockChange" => Order(q,p=>db.ProductStockHistory.Where(h=>h.ProductId==p.Id).Max(h=>(DateTime?)h.CreatedAt),descending),
            "priceChange" => Order(q,p=>db.ProductPriceHistory.Where(h=>h.ProductId==p.Id).Max(h=>(DateTime?)h.ChangedAt),descending),
            "status" => Order(q,p=>p.QuantityOnHand==0 ? 0 : p.QuantityOnHand<=threshold ? 1 : 2,descending),
            _ => Order(q,p=>p.Sku,descending)
        };
        var (number,size) = Api.Paging(page,pageSize);
        var count = await q.CountAsync();
        var items = await ordered.ThenBy(p=>p.Id).Skip((number-1)*size).Take(size)
            .Select(p=>new { p.Id,p.Name,p.Sku,p.ImageId,p.UnitOfMeasure,p.QuantityOnHand,p.DefaultPrice,
                LastStockChangeAt=db.ProductStockHistory.Where(h=>h.ProductId==p.Id).Max(h=>(DateTime?)h.CreatedAt),
                LastPriceChangeAt=db.ProductPriceHistory.Where(h=>h.ProductId==p.Id).Max(h=>(DateTime?)h.ChangedAt),
                Status=p.QuantityOnHand==0 ? "OutOfStock" : p.QuantityOnHand<=threshold ? "LowStock" : "InStock" }).ToListAsync();
        return Results.Ok(new { items, Page=number,PageSize=size,TotalCount=count,LowStockThreshold=threshold,Currency="INR" });
    }

    private static IOrderedQueryable<T> Order<T,TKey>(IQueryable<T> query,
        System.Linq.Expressions.Expression<Func<T,TKey>> selector, bool descending) =>
        descending ? query.OrderByDescending(selector) : query.OrderBy(selector);

    internal static async Task<IResult> History(DistributionDb db,IConfiguration cfg,Guid id,bool price,DateTime? from,
        DateTime? to,string? granularity,string? tz,string? sort,bool descending,int page,int pageSize)
    {
        var product=await db.Products.AsNoTracking().SingleOrDefaultAsync(p=>p.Id==id);
        if (product is null) return Results.NotFound();
        var start = from?.ToUniversalTime() ?? DateTime.UtcNow.Date.AddDays(-30);
        var end = to?.ToUniversalTime() ?? DateTime.UtcNow;
        Api.Check(start < end,"Choose a valid date range.");
        var zone = Zone(tz);
        var (opening, events)=await ReadEvents(db,id,price,start,end);
        var rows = Closing(events,price ? null : granularity,zone);
        var ordered = sort switch
        {
            "value" => Sort(rows,e=>e.Value,descending),
            "change" => Sort(rows,e=>e.Change,descending),
            "previous" => Sort(rows,e=>e.Previous,descending),
            "actor" => Sort(rows,e=>e.ActorName,descending),
            "type" => Sort(rows,e=>e.ChangeType,descending),
            "reason" => Sort(rows,e=>e.Reason ?? e.ReferenceName,descending),
            _ => Sort(rows,e=>e.Timestamp,descending)
        };
        var chart=new List<Point>();
        if (opening.HasValue) chart.Add(new(null,start,opening.Value,null));
        chart.AddRange(rows.Select(row=>new Point(row.Id,row.Timestamp,row.Value,row)));
        var closing = events.LastOrDefault()?.Value ?? opening;
        if (closing.HasValue) chart.Add(new(null,end,closing.Value,null));
        var periodValues=events.Select(e=>e.Value).ToList();
        if (opening.HasValue) periodValues.Insert(0,opening.Value);
        var baseline=opening ?? events.FirstOrDefault()?.Previous;
        var change=closing-baseline;
        var (number,size)=Api.Paging(page,pageSize);
        return Results.Ok(new
        {
            product.Id,ProductName=product.Name,product.Sku,product.ImageId,product.UnitOfMeasure,Currency="INR",
            LowStockThreshold=cfg.GetValue("Inventory:LowStockThreshold",10),
            items=ordered.ThenBy(e=>e.Id).Skip((number-1)*size).Take(size),Page=number,PageSize=size,TotalCount=rows.Count,
            chart, summary=new { Current=price?product.DefaultPrice:product.QuantityOnHand, Change=change,
                ChangePercent=baseline is >0 ? change / baseline * 100 : null,
                Lowest=periodValues.Count>0 ? (decimal?)periodValues.Min() : null,
                Highest=periodValues.Count>0 ? (decimal?)periodValues.Max() : null, Events=events.Count }
        });
    }

    private static IOrderedEnumerable<Event> Sort<TKey>(IEnumerable<Event> events,Func<Event,TKey> key,bool descending) =>
        descending ? events.OrderByDescending(key) : events.OrderBy(key);

    private static async Task<(decimal? Opening,List<Event> Events)> ReadEvents(DistributionDb db,Guid id,bool price,
        DateTime from,DateTime to)
    {
        if (price)
        {
            var q=db.ProductPriceHistory.AsNoTracking().Where(h=>h.ProductId==id);
            var opening=await q.Where(h=>h.ChangedAt<from).OrderByDescending(h=>h.ChangedAt).ThenByDescending(h=>h.Id)
                .Select(h=>(decimal?)h.NewPrice).FirstOrDefaultAsync();
            var events=await q.Where(h=>h.ChangedAt>=from && h.ChangedAt<to).OrderBy(h=>h.ChangedAt).ThenBy(h=>h.Id)
                .Select(h=>new Event(h.Id,h.ChangedAt,h.NewPrice,h.OldPrice,h.NewPrice-h.OldPrice,null,h.Reason,h.ChangedBy,
                    db.Users.Where(u=>u.Id==h.ChangedBy).Select(u=>u.FullName).FirstOrDefault(),null,null,null)).ToListAsync();
            return (opening,events);
        }
        else
        {
            var q=db.ProductStockHistory.AsNoTracking().Where(h=>h.ProductId==id);
            var opening=await q.Where(h=>h.CreatedAt<from).OrderByDescending(h=>h.CreatedAt).ThenByDescending(h=>h.Id)
                .Select(h=>(decimal?)h.QuantityAfter).FirstOrDefaultAsync();
            var rows=await q.Where(h=>h.CreatedAt>=from && h.CreatedAt<to).OrderBy(h=>h.CreatedAt).ThenBy(h=>h.Id)
                .Select(h=>new { Row=h, Actor=db.Users.Where(u=>u.Id==h.CreatedBy).Select(u=>u.FullName).FirstOrDefault(),
                    Store=h.ReferenceType=="StoreDelivery" ? (from delivery in db.StoreDeliveries
                        join store in db.Stores on delivery.StoreId equals store.Id
                        where delivery.Id==h.ReferenceId select store.Name).FirstOrDefault() : null }).ToListAsync();
            return (opening,rows.Select(x=>new Event(x.Row.Id,x.Row.CreatedAt,x.Row.QuantityAfter,
                (long)x.Row.QuantityAfter-x.Row.QuantityDelta,x.Row.QuantityDelta,x.Row.ChangeType.ToString(),
                x.Row.Reason,x.Row.CreatedBy,x.Actor,x.Row.ReferenceType,x.Row.ReferenceId,
                x.Store ?? x.Row.ReferenceType)).ToList());
        }
    }

    private static List<Event> Closing(List<Event> events,string? granularity,TimeZoneInfo zone)
    {
        if (granularity is null or "raw") return events;
        Api.Check(granularity is "daily" or "weekly" or "monthly","Unknown closing period.");
        DateTime Bucket(DateTime timestamp)
        {
            var local=TimeZoneInfo.ConvertTimeFromUtc(timestamp,zone).Date;
            return granularity switch
            {
                "weekly"=>local.AddDays(-((int)local.DayOfWeek+6)%7),
                "monthly"=>new DateTime(local.Year,local.Month,1),
                _=>local
            };
        }
        return events.GroupBy(e=>Bucket(e.Timestamp)).Select(g=>
        {
            var last=g.Last();
            return last with { Previous=g.First().Previous,Change=g.Sum(e=>e.Change),ChangeType="Aggregate",
                Reason=null,ActorId=null,ActorName=null,ReferenceType=null,ReferenceId=null,ReferenceName=null };
        }).ToList();
    }

    internal static async Task<IResult> ExportHistory(DistributionDb db,Guid id,bool price,string tz,
        DateTime? from,DateTime? to,string? granularity)
    {
        var product=await db.Products.AsNoTracking().SingleOrDefaultAsync(p=>p.Id==id);
        if (product is null) return Results.NotFound();
        var zone=Zone(tz);
        var (_,events)=await ReadEvents(db,id,price,from?.ToUniversalTime()??DateTime.UnixEpoch,
            to?.ToUniversalTime()??DateTime.UtcNow);
        var csv=new StringBuilder(price
            ? "Time (local),Time (UTC),SKU,Product,Old price (₹),New price (₹),Change (₹),Change (%),Reason,Changed by\r\n"
            : "Time (local),Time (UTC),SKU,Product,What happened,Change (units),Stock after (units),Reason,Changed by\r\n");
        foreach (var row in Closing(events,price ? null : granularity,zone))
        {
            var common=new[] { Local(row.Timestamp,zone),row.Timestamp.ToString("O"),CsvText(product.Sku),CsvText(product.Name) };
            var rest=price
                ? new[] { Num(row.Previous), Num(row.Value), Num(row.Change), Num(row.ChangePercent), CsvText(row.Reason), CsvText(row.ActorName) }
                : new[] { CsvText(ChangeLabel(row.ChangeType)), Num(row.Change), Num(row.Value), CsvText(row.Reason ?? row.ReferenceName), CsvText(row.ActorName) };
            csv.AppendJoin(',',common.Concat(rest)).Append("\r\n");
        }
        return Csv(csv,price?"price-history.csv":"stock-history.csv");
    }

    internal static void MapDeliveries(RouteGroupBuilder group)
    {
        group.MapGet("/deliveries",async (DistributionDb db,DateTimeOffset? from,DateTimeOffset? to,Guid? storeId,
            Guid? createdBy,StoreDeliveryStatus? status,string? sort,bool descending=true,int page=1,int pageSize=20)=>
        {
            var query=StoreDeliveryEndpoints.Filter(db,from,to,storeId,createdBy,status);
            var all=StoreDeliveryEndpoints.Summaries(db,query);
            var count=await query.CountAsync();
            var total=await query.SumAsync(d=>d.TotalAmount);
            var units=await (from delivery in query from item in delivery.Items select (long)item.Quantity).SumAsync();
            var sorted=SortDeliveries(all,sort,descending);
            var (number,size)=Api.Paging(page,pageSize);
            var items=await sorted.ThenByDescending(r=>r.Id).Skip((number-1)*size).Take(size).ToListAsync();
            return Results.Ok(new { items,Page=number,PageSize=size,TotalCount=count,Totals=new { Deliveries=count,Units=units,TotalAmount=total } });
        });
        group.MapGet("/deliveries/options",async (DistributionDb db)=>
        {
            var stores=await db.Stores.AsNoTracking().Where(s=>db.StoreDeliveries.Any(d=>d.StoreId==s.Id))
                .OrderBy(s=>s.Name).Select(s=>new {s.Id,s.Name}).ToListAsync();
            var actors=await db.Users.AsNoTracking().Where(u=>db.StoreDeliveries.Any(d=>d.CreatedBy==u.Id))
                .OrderBy(u=>u.FullName).Select(u=>new {u.Id,Name=u.FullName}).ToListAsync();
            return Results.Ok(new { stores,actors });
        });
        group.MapGet("/deliveries/export",async (DistributionDb db,DateTimeOffset? from,DateTimeOffset? to,Guid? storeId,
            Guid? createdBy,StoreDeliveryStatus? status,string? tz,string? sort,bool descending=true)=>
        {
            var zone=Zone(tz);
            var query=StoreDeliveryEndpoints.Filter(db,from,to,storeId,createdBy,status);
            var rows=SortDeliveries(StoreDeliveryEndpoints.Summaries(db,query),sort,descending).ThenByDescending(r=>r.Id);
            var csv=new StringBuilder("Time (local),Time (UTC),Store,Executive,Items,Units,Amount (₹),Status\r\n");
            await foreach (var row in rows.AsAsyncEnumerable())
                csv.AppendJoin(',',Local(row.DeliveredAt,zone),row.DeliveredAt.ToString("O"),CsvText(row.StoreName),
                    CsvText(row.ActorName),Num(row.LineCount),Num(row.Units),Num(row.TotalAmount),row.Status.ToString()).Append("\r\n");
            return Csv(csv,"deliveries.csv");
        });
    }

    private static IOrderedQueryable<StoreDeliveryEndpoints.Summary> SortDeliveries(
        IQueryable<StoreDeliveryEndpoints.Summary> all,string? sort,bool descending) => sort switch
    {
        "store"=>Order(all,r=>r.StoreName,descending),
        "actor"=>Order(all,r=>r.ActorName,descending),
        "lines"=>Order(all,r=>r.LineCount,descending),
        "units"=>Order(all,r=>r.Units,descending),
        "amount"=>Order(all,r=>r.TotalAmount,descending),
        "status"=>Order(all,r=>r.Status,descending),
        _=>Order(all,r=>r.DeliveredAt,descending)
    };

    private static TimeZoneInfo Zone(string? id)
    {
        if (string.IsNullOrWhiteSpace(id)) return TimeZoneInfo.Utc;
        if (TimeZoneInfo.TryFindSystemTimeZoneById(id,out var zone)) return zone;
        throw new ApiError(400,"Choose a valid timezone.",code:"invalid_timezone");
    }

    private static string Local(DateTime utc,TimeZoneInfo zone) =>
        TimeZoneInfo.ConvertTimeFromUtc(utc,zone).ToString("yyyy-MM-dd HH:mm",CultureInfo.InvariantCulture);
    private static string Num(decimal? value)=>value?.ToString(CultureInfo.InvariantCulture)??"";
    private static string CsvText(string? value)
    {
        value ??= "";
        if (value.TrimStart().FirstOrDefault() is '=' or '+' or '-' or '@' ||
            value.FirstOrDefault() is '\t' or '\r' or '\n') value="'"+value;
        return "\""+value.Replace("\"","\"\"")+"\"";
    }
    private static IResult Csv(StringBuilder csv,string name) =>
        Results.File(Encoding.UTF8.GetBytes("\uFEFF"+csv),"text/csv; charset=utf-8",name);

    internal static string ChangeLabel(string? code) => code switch
    {
        "Initial"=>"Initial stock","Adjustment"=>"Manual adjustment","Allocation"=>"Allocated to delivery",
        "AllocationReversal"=>"Allocation cancelled (stock returned)","Return"=>"Customer return credited to stock",
        "Damage"=>"Damaged stock","Receipt"=>"Undelivered stock received at warehouse",
        "FieldDelivery"=>"Direct delivery to store","FieldDeliveryReversal"=>"Direct delivery voided (stock returned)",
        "Aggregate"=>"Closing stock",_=>code??""
    };
}
