using System.Globalization;
using System.Text;
using Microsoft.EntityFrameworkCore;

namespace Distribution.Api;

public static class ReportEndpoints
{
    public static void Map(WebApplication app)
    {
        var g=app.MapGroup("/api/v1/reports").RequireAuthorization(Permissions.ReportsRead);
        g.MapGet("/products/{id:guid}/quantity-history",async(Guid id,DateTime? from,DateTime? to,string? granularity,
            DistributionDb db,IConfiguration cfg,string? view,string? tz,string? sort,bool descending=true,int page=1,int pageSize=20)=>{
            if (view == "report") return await RichReports.History(db,cfg,id,false,from,to,granularity,tz,sort,descending,page,pageSize);
            Api.Check(await db.Products.AnyAsync(p=>p.Id==id),"Product not found",404);
            var q=db.ProductStockHistory.AsNoTracking().Where(h=>h.ProductId==id);
            if(from.HasValue)q=q.Where(h=>h.CreatedAt>=from.Value.ToUniversalTime());if(to.HasValue)q=q.Where(h=>h.CreatedAt<=to.Value.ToUniversalTime());
            var rows=await q.OrderBy(h=>h.CreatedAt).ThenBy(h=>h.Id).ToListAsync();
            if(string.IsNullOrEmpty(granularity)||granularity=="raw")return Results.Ok(rows.Select(h=>new{timestamp=h.CreatedAt,h.QuantityAfter,delta=h.QuantityDelta,changeType=h.ChangeType.ToString(),h.Reason}));
            Api.Check(new[]{"daily","weekly","monthly"}.Contains(granularity),"Invalid granularity");
            DateTime Bucket(DateTime d)=>granularity switch{
                "daily"=>d.Date,"monthly"=>new DateTime(d.Year,d.Month,1,0,0,0,DateTimeKind.Utc),
                _=>d.Date.AddDays(-((int)d.DayOfWeek+6)%7)
            };
            var series=rows.GroupBy(h=>Bucket(h.CreatedAt)).Select(group=>new{timestamp=group.Key,quantityAfter=group.Last().QuantityAfter,delta=group.Sum(h=>h.QuantityDelta),changeType="Aggregate",reason=(string?)null});
            return Results.Ok(series);
        });
        g.MapGet("/products/{id:guid}/price-history",async(Guid id,DateTime? from,DateTime? to,
            DistributionDb db,IConfiguration cfg,string? view,string? tz,string? sort,bool descending=true,int page=1,int pageSize=20)=>{
            if (view == "report") return await RichReports.History(db,cfg,id,true,from,to,null,tz,sort,descending,page,pageSize);
            Api.Check(await db.Products.AnyAsync(p=>p.Id==id),"Product not found",404);
            var q=db.ProductPriceHistory.AsNoTracking().Where(h=>h.ProductId==id);if(from.HasValue)q=q.Where(h=>h.ChangedAt>=from.Value.ToUniversalTime());if(to.HasValue)q=q.Where(h=>h.ChangedAt<=to.Value.ToUniversalTime());
            return Results.Ok(await q.OrderBy(h=>h.ChangedAt).ThenBy(h=>h.Id).ToListAsync());
        });
        g.MapGet("/inventory-summary",async(DistributionDb db,IConfiguration cfg,string? view,string? search,string? status,
            string? sort,bool descending=false,int page=1,int pageSize=20)=>{
            if (view == "report") return await RichReports.Inventory(db,cfg,search,status,sort,descending,page,pageSize);
            var threshold=cfg.GetValue("Inventory:LowStockThreshold",10);
            var rows=await db.Products.AsNoTracking().OrderBy(p=>p.Sku).Select(p=>new{p.Id,p.Sku,p.Name,p.QuantityOnHand,p.DefaultPrice,
                lastQuantityChange=db.ProductStockHistory.Where(h=>h.ProductId==p.Id).Max(h=>(DateTime?)h.CreatedAt),
                lastPriceChange=db.ProductPriceHistory.Where(h=>h.ProductId==p.Id).Max(h=>(DateTime?)h.ChangedAt)}).ToListAsync();
            return Results.Ok(rows.Select(p=>new{p.Id,p.Sku,p.Name,p.QuantityOnHand,p.DefaultPrice,p.lastQuantityChange,p.lastPriceChange,lowStock=p.QuantityOnHand<=threshold}));
        });
        g.MapGet("/products/{id:guid}/export",async(Guid id,string type,string format,DistributionDb db,string? tz,
            DateTime? from,DateTime? to,string? granularity)=>{
            Api.Check(format=="csv"&&(type=="quantity"||type=="price"),"Invalid export type or format");
            if (tz != null) return await RichReports.ExportHistory(db,id,type=="price",tz,from,to,granularity);
            Api.Check(await db.Products.AnyAsync(p=>p.Id==id),"Product not found",404);
            var sb=new StringBuilder();
            if(type=="quantity"){
                sb.AppendLine("timestamp,quantityAfter,delta,changeType,reason");
                foreach(var h in await db.ProductStockHistory.Where(h=>h.ProductId==id).OrderBy(h=>h.CreatedAt).ToListAsync())sb.AppendLine(string.Join(',',Esc(h.CreatedAt.ToString("O")),h.QuantityAfter,h.QuantityDelta,Esc(h.ChangeType.ToString()),Esc(h.Reason)));
            } else {
                sb.AppendLine("changedAt,oldPrice,newPrice,changedBy");
                foreach(var h in await db.ProductPriceHistory.Where(h=>h.ProductId==id).OrderBy(h=>h.ChangedAt).ToListAsync())sb.AppendLine(string.Join(',',Esc(h.ChangedAt.ToString("O")),h.OldPrice?.ToString(CultureInfo.InvariantCulture),h.NewPrice.ToString(CultureInfo.InvariantCulture),h.ChangedBy));
            }
            return Results.File(Encoding.UTF8.GetBytes(sb.ToString()),"text/csv",$"{type}-{id}.csv");
        });
        RichReports.MapDeliveries(g);
    }
    private static string Esc(string? value)=>"\""+(value??"").Replace("\"","\"\"")+"\"";
}
