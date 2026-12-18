using System.Security.Claims;
using System.Text.Json;
using System.Text.RegularExpressions;
using Microsoft.EntityFrameworkCore;

namespace Distribution.Api;

public static class ProductEndpoints
{
    public record CreateProduct(string Sku,string Name,string? Description,string UnitOfMeasure,int Quantity,decimal Price);
    public record UpdateProduct(string Name,string? Description,string UnitOfMeasure,decimal DefaultPrice);
    public record StockAdjustment(int? Delta,int? NewQuantity,string Reason);
    public record StatusInput(bool IsActive);
    public static void Map(WebApplication app)
    {
        var g=app.MapGroup("/api/v1/products");
        g.MapPost("/",async(CreateProduct x,ClaimsPrincipal user,DistributionDb db)=>{
            Api.Validate(("sku",!string.IsNullOrWhiteSpace(x.Sku)&&Regex.IsMatch(x.Sku,@"^[A-Za-z0-9_-]{3,50}$"),"Use 3 to 50 letters, numbers, hyphens or underscores."),
                ("quantity",x.Quantity>=0,"Enter a whole quantity of zero or more."),
                ("price",Api.Money(x.Price),"Enter a positive price with up to two decimal places."));
            ValidateName(x.Name,x.Description,x.UnitOfMeasure);
            var sku=x.Sku.ToUpperInvariant();
            if(await db.Products.AnyAsync(p=>p.Sku==sku)) throw new ApiError(409,"SKU already exists.",
                new(){["errors"]=new Dictionary<string,string[]>{{"sku",["This SKU is already in use."]}}},"duplicate_sku");
            var id=Api.UserId(user);var p=new Product(sku){Name=x.Name.Trim(),Description=x.Description?.Trim(),UnitOfMeasure=x.UnitOfMeasure.Trim(),QuantityOnHand=x.Quantity,DefaultPrice=x.Price,CreatedBy=id};
            await using var tx=await db.Database.BeginTransactionAsync();
            db.Products.Add(p);
            await db.SaveChangesAsync();
            db.ProductStockHistory.Add(new ProductStockHistory{ProductId=p.Id,ChangeType=StockChangeType.Initial,QuantityDelta=x.Quantity,QuantityAfter=x.Quantity,CreatedBy=id});
            db.ProductPriceHistory.Add(new ProductPriceHistory{ProductId=p.Id,NewPrice=x.Price,ChangedBy=id});
            await db.SaveChangesAsync();await tx.CommitAsync();return Results.Created($"/api/v1/products/{p.Id}",p);
        }).RequireAuthorization(Permissions.ProductsCreate);
        g.MapGet("/",async(string? search,bool? isActive,DistributionDb db,int page=1,int pageSize=20)=>{
            var q=db.Products.AsNoTracking();if(!string.IsNullOrWhiteSpace(search))q=q.Where(p=>EF.Functions.ILike(p.Name,$"%{search}%")||EF.Functions.ILike(p.Sku,$"%{search}%"));if(isActive.HasValue)q=q.Where(p=>p.IsActive==isActive.Value);
            var (pg,size)=Api.Paging(page,pageSize);var count=await q.CountAsync();var items=await q.OrderBy(p=>p.Sku).Skip((pg-1)*size).Take(size).ToListAsync();return Results.Ok(Api.Page(items,pg,size,count));
        }).RequireAuthorization(Permissions.ProductsRead);
        g.MapGet("/{id:guid}",async(Guid id,DistributionDb db)=>await db.Products.FindAsync(id) is { } p?Results.Ok(p):Results.NotFound()).RequireAuthorization(Permissions.ProductsRead);
        g.MapPut("/{id:guid}",async(Guid id,JsonElement body,ClaimsPrincipal user,DistributionDb db)=>{
            Api.Check(body.ValueKind==JsonValueKind.Object&&!body.EnumerateObject().Any(p=>string.Equals(p.Name,"sku",StringComparison.OrdinalIgnoreCase)),"SKU is immutable");
            UpdateProduct? x;
            try { x=body.Deserialize<UpdateProduct>(JsonSerializerOptions.Web); }
            catch(JsonException) { throw new ApiError(400,"The product details could not be read."); }
            Api.Check(x!=null,"Enter the product details.");
            Api.Validate(("defaultPrice",Api.Money(x!.DefaultPrice),"Enter a positive price with up to two decimal places."));
            ValidateName(x.Name,x.Description,x.UnitOfMeasure);
            var p=await db.Products.FindAsync(id);Api.Check(p!=null,"Product not found",404);
            var old=p!.DefaultPrice;p.Name=x.Name.Trim();p.Description=x.Description?.Trim();p.UnitOfMeasure=x.UnitOfMeasure.Trim();p.DefaultPrice=x.DefaultPrice;p.UpdatedAt=DateTime.UtcNow;p.UpdatedBy=Api.UserId(user);
            await using var tx=await db.Database.BeginTransactionAsync();
            if(old!=x.DefaultPrice)db.ProductPriceHistory.Add(new ProductPriceHistory{ProductId=id,OldPrice=old,NewPrice=x.DefaultPrice,ChangedBy=Api.UserId(user)});
            await db.SaveChangesAsync();await tx.CommitAsync();return Results.Ok(p);
        }).RequireAuthorization(Permissions.ProductsUpdate);
        g.MapPost("/{id:guid}/stock-adjustments",async(Guid id,StockAdjustment x,ClaimsPrincipal user,DistributionDb db)=>{
            Api.Validate(("delta",x.Delta.HasValue!=x.NewQuantity.HasValue,"Enter one stock adjustment amount."),
                ("reason",!string.IsNullOrWhiteSpace(x.Reason),"Enter a reason for the adjustment."));
            await using var tx=await db.Database.BeginTransactionAsync(System.Data.IsolationLevel.Serializable);
            var p=await db.Products.FindAsync(id);Api.Check(p!=null,"Product not found",404);
            var total=x.NewQuantity??((long)p!.QuantityOnHand+x.Delta!.Value);
            Api.Check(total>=0,"This adjustment would reduce stock below zero.",409,"insufficient_stock");
            Api.Validate(("delta",total<=int.MaxValue,"This adjustment would exceed the maximum stock quantity."));
            var next=(int)total;
            var delta=next-p!.QuantityOnHand;p.QuantityOnHand=next;p.UpdatedAt=DateTime.UtcNow;p.UpdatedBy=Api.UserId(user);
            db.ProductStockHistory.Add(new ProductStockHistory{ProductId=id,ChangeType=StockChangeType.Adjustment,QuantityDelta=delta,QuantityAfter=next,Reason=x.Reason.Trim(),CreatedBy=Api.UserId(user)});
            await db.SaveChangesAsync();await tx.CommitAsync();return Results.Ok(p);
        }).RequireAuthorization(Permissions.ProductsUpdate);
        g.MapPatch("/{id:guid}/status",async(Guid id,StatusInput x,ClaimsPrincipal user,DistributionDb db)=>{
            var p=await db.Products.FindAsync(id);Api.Check(p!=null,"Product not found",404);p!.IsActive=x.IsActive;p.UpdatedBy=Api.UserId(user);p.UpdatedAt=DateTime.UtcNow;await db.SaveChangesAsync();return Results.NoContent();
        }).RequireAuthorization(Permissions.ProductsUpdate);
    }
    private static void ValidateName(string name,string? description,string unit)
        =>Api.Validate(("name",!string.IsNullOrWhiteSpace(name)&&name.Trim().Length<=150,"Enter a name of up to 150 characters."),
            ("description",description is null || description.Length<=500,"Use 500 characters or fewer."),
            ("unitOfMeasure",!string.IsNullOrWhiteSpace(unit)&&unit.Trim().Length<=20,"Enter a unit of up to 20 characters."));
}
