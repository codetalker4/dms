using System.Security.Claims;
using System.Text.RegularExpressions;
using Microsoft.EntityFrameworkCore;

namespace Distribution.Api;

public static class StoreEndpoints
{
    public record StoreInput(string Name,StoreSize SizeCategory,string? Address,string PhoneNumber,double Latitude,double Longitude,float GpsAccuracyMeters, ClusterSelection? Cluster=null,string? RepresentativeName=null);
    public record ClusterSelection(Guid? ClusterId, Guid? ExpectedClusterId=null);
    public record StatusInput(bool IsActive);
    public static void Map(WebApplication app)
    {
        var g=app.MapGroup("/api/v1/stores");
        g.MapPost("/",async(StoreInput x,HttpContext context,ClaimsPrincipal user,DistributionDb db)=>{
            var confirmDuplicate=bool.TryParse(context.Request.Query["confirmDuplicate"],out var confirmed)&&confirmed;
            Validate(x);var phone=NormalizePhone(x.PhoneNumber);
            var nearby=await db.Stores.Where(s=>s.IsActive&&(s.PhoneNumber==phone||
                (Math.Abs(s.Latitude-x.Latitude)<0.001&&Math.Abs(s.Longitude-x.Longitude)<0.001))).ToListAsync();
            var duplicates=nearby.Where(s=>s.PhoneNumber==phone||(SimilarName(s.Name,x.Name)&&Distance(s.Latitude,s.Longitude,x.Latitude,x.Longitude)<=50)).Select(s=>new{s.Id,s.Name,s.PhoneNumber,s.Latitude,s.Longitude}).ToList();
            if(duplicates.Count>0&&!confirmDuplicate)throw new ApiError(409,"Potential duplicate stores",new(){["duplicates"]=duplicates},"duplicate_store");
            await using var tx=await db.Database.BeginTransactionAsync();
            var cluster=await StoreClusterEndpoints.ActiveDestination(db,x.Cluster?.ClusterId);
            var item=new Store{CreatedBy=Api.UserId(user),Name=x.Name.Trim(),SizeCategory=x.SizeCategory,Address=x.Address?.Trim(),PhoneNumber=phone,Latitude=x.Latitude,Longitude=x.Longitude,GpsAccuracyMeters=x.GpsAccuracyMeters,Cluster=cluster,RepresentativeName=Representative(x.RepresentativeName)};
            db.Stores.Add(item);await db.SaveChangesAsync();await tx.CommitAsync();return Results.Created($"/api/v1/stores/{item.Id}",item);
        }).RequireAuthorization(Permissions.StoresCreate);
        g.MapGet("/",async(string? search,StoreSize? sizeCategory,bool? isActive,DistributionDb db,int page=1,int pageSize=20,Guid? clusterId=null,bool unclustered=false)=>{
            Api.Check(!clusterId.HasValue||!unclustered,"Choose a cluster or Unclustered.");
            var q=db.Stores.AsNoTracking().Include(s=>s.Cluster).ThenInclude(c=>c!.DispatchPoint).AsQueryable();
            if(clusterId.HasValue)q=q.Where(s=>s.ClusterId==clusterId);if(unclustered)q=q.Where(s=>s.ClusterId==null);
            if(!string.IsNullOrWhiteSpace(search))q=q.Where(s=>EF.Functions.ILike(s.Name,$"%{search}%")||s.PhoneNumber.Contains(search));
            if(sizeCategory.HasValue)q=q.Where(s=>s.SizeCategory==sizeCategory.Value);if(isActive.HasValue)q=q.Where(s=>s.IsActive==isActive.Value);
            var (p,size)=Api.Paging(page,pageSize);var count=await q.CountAsync();var items=await q.OrderBy(s=>s.Name).ThenBy(s=>s.Id).Skip((p-1)*size).Take(size).ToListAsync();return Results.Ok(Api.Page(items,p,size,count));
        }).RequireAuthorization(Permissions.StoresRead);
        g.MapGet("/{id:guid}",async(Guid id,DistributionDb db)=>await db.Stores.AsNoTracking().Include(s=>s.Cluster).ThenInclude(c=>c!.DispatchPoint).SingleOrDefaultAsync(s=>s.Id==id) is { } s?Results.Ok(s):Results.NotFound()).RequireAuthorization(Permissions.StoresRead);
        g.MapPut("/{id:guid}",async(Guid id,StoreInput x,ClaimsPrincipal user,DistributionDb db)=>{
            Validate(x);
            await using var tx=await db.Database.BeginTransactionAsync();
            var cluster=await StoreClusterEndpoints.ActiveDestination(db,x.Cluster?.ClusterId);
            if(x.Cluster!=null) await StoreClusterEndpoints.LockStores(db,[id]);
            var s=await db.Stores.Include(s=>s.Cluster).SingleOrDefaultAsync(s=>s.Id==id);
            Api.Check(s!=null,"Store not found",404);
            if(x.Cluster!=null)
            {
                StoreClusterEndpoints.CheckMembership(s!,x.Cluster.ExpectedClusterId);
                s!.ClusterId=cluster?.Id;
                s.Cluster=cluster;
            }
            s!.Name=x.Name.Trim();s.SizeCategory=x.SizeCategory;s.Address=x.Address?.Trim();s.PhoneNumber=NormalizePhone(x.PhoneNumber);s.Latitude=x.Latitude;s.Longitude=x.Longitude;s.GpsAccuracyMeters=x.GpsAccuracyMeters;s.GpsCapturedAt=DateTime.UtcNow;s.UpdatedAt=DateTime.UtcNow;s.UpdatedBy=Api.UserId(user);
            if(x.RepresentativeName!=null) s.RepresentativeName=Representative(x.RepresentativeName);
            await db.SaveChangesAsync();await tx.CommitAsync();return Results.Ok(s);
        }).RequireAuthorization(Permissions.StoresUpdate);
        g.MapPatch("/{id:guid}/status",async(Guid id,StatusInput x,ClaimsPrincipal user,DistributionDb db)=>{
            var s=await db.Stores.FindAsync(id);Api.Check(s!=null,"Store not found",404);s!.IsActive=x.IsActive;s.UpdatedAt=DateTime.UtcNow;s.UpdatedBy=Api.UserId(user);await db.SaveChangesAsync();return Results.NoContent();
        }).RequireAuthorization(Permissions.StoresUpdate);
    }
    public static string NormalizePhone(string raw)
    {
        var p=Regex.Replace(raw??"","[\\s()-]","");
        if(Regex.IsMatch(p,@"^[6-9]\d{9}$"))return "+91"+p;
        if(Regex.IsMatch(p,@"^91[6-9]\d{9}$"))return "+"+p;
        Api.Validate(("phoneNumber",Regex.IsMatch(p,@"^\+[1-9]\d{7,14}$"),"Enter a valid phone number including the country code if needed."));return p;
    }
    private static void Validate(StoreInput x)
    {
        Api.Validate(("name",x.Name?.Trim().Length is >=2 and <=150,"Enter a name between 2 and 150 characters."),
            ("sizeCategory",Enum.IsDefined(x.SizeCategory),"Select a store size."),
            ("address",x.Address is null || x.Address.Length<=500,"Use 500 characters or fewer."),
            ("representativeName",x.RepresentativeName is null || x.RepresentativeName.Trim().Length<=150,"Use 150 characters or fewer."),
            ("location",double.IsFinite(x.Latitude)&&double.IsFinite(x.Longitude)&&x.Latitude is >=-90 and <=90&&x.Longitude is >=-180 and <=180&&(x.Latitude!=0||x.Longitude!=0)&&float.IsFinite(x.GpsAccuracyMeters)&&x.GpsAccuracyMeters>=0,"Capture the store’s GPS location again."));
        NormalizePhone(x.PhoneNumber);
    }
    private static string? Representative(string? value) =>
        value?.Trim() is {Length:>0} name ? name : null;

    internal static double Distance(double lat1,double lon1,double lat2,double lon2)
    {
        const double r=6371000;var a=Math.Pow(Math.Sin((lat2-lat1)*Math.PI/360),2)+Math.Cos(lat1*Math.PI/180)*Math.Cos(lat2*Math.PI/180)*Math.Pow(Math.Sin((lon2-lon1)*Math.PI/360),2);
        a=Math.Clamp(a,0,1);
        return 2*r*Math.Atan2(Math.Sqrt(a),Math.Sqrt(1-a));
    }
    private static bool SimilarName(string a,string b)
        =>Regex.Replace(a.ToLowerInvariant(),"[^a-z0-9]","")==Regex.Replace(b.ToLowerInvariant(),"[^a-z0-9]","");
}
