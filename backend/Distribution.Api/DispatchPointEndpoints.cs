using System.Security.Claims;
using Microsoft.EntityFrameworkCore;

namespace Distribution.Api;

public static class DispatchPointEndpoints
{
    public record Input(double Latitude,double Longitude);
    public static void Map(WebApplication app)
    {
        var group=app.MapGroup("/api/v1/dispatch-point");
        group.MapGet("/",async(ClaimsPrincipal user,DistributionDb db)=>{
            Api.Check(user.HasClaim("permission",Permissions.AllocationsRead)||user.HasClaim("permission",Permissions.AllocationsReadOwn),"Not allowed",403);
            var point=await db.DispatchPoints.AsNoTracking().SingleOrDefaultAsync();
            if(point is null) throw new ApiError(404,"Dispatch Point hasn’t been set",code:"dispatch_point_missing");
            return Results.Ok(point);
        }).RequireAuthorization();
        group.MapPut("/",async(Input input,ClaimsPrincipal user,DistributionDb db)=>{
            Api.Check(double.IsFinite(input.Latitude)&&double.IsFinite(input.Longitude)&&input.Latitude is >=-90 and <=90&&input.Longitude is >=-180 and <=180&&(input.Latitude!=0||input.Longitude!=0),"Invalid dispatch point");
            var point=await db.DispatchPoints.SingleOrDefaultAsync()??new DispatchPoint();
            point.Latitude=input.Latitude;point.Longitude=input.Longitude;point.UpdatedAt=DateTime.UtcNow;point.UpdatedBy=Api.UserId(user);
            if(db.Entry(point).State==EntityState.Detached)db.DispatchPoints.Add(point);
            await db.SaveChangesAsync();return Results.Ok(point);
        }).RequireAuthorization(Permissions.AllocationsUpdate);
    }
}
