using System.IdentityModel.Tokens.Jwt;
using System.Security.Claims;
using System.Security.Cryptography;
using System.Text;
using Microsoft.AspNetCore.Authentication.JwtBearer;
using Microsoft.AspNetCore.Identity;
using Microsoft.AspNetCore.HttpOverrides;
using Microsoft.EntityFrameworkCore;
using Microsoft.IdentityModel.Tokens;
using Npgsql;
using System.Text.Json.Serialization;

namespace Distribution.Api;

public partial class Program
{
    public static async Task Main(string[] args)
    {
        var migrateAndExit=args.Contains("--migrate-and-exit",StringComparer.Ordinal);
        var b=WebApplication.CreateBuilder(args.Where(a=>a!="--migrate-and-exit").ToArray());
        b.Services.AddDbContext<DistributionDb>((sp,o)=>o.UseNpgsql(sp.GetRequiredService<IConfiguration>().GetConnectionString("Distribution") ?? throw new InvalidOperationException("ConnectionStrings:Distribution is required")).UseSnakeCaseNamingConvention());
        b.Services.AddIdentityCore<AppUser>(o=>{o.Password.RequiredLength=8;o.Lockout.DefaultLockoutTimeSpan=TimeSpan.FromMinutes(15);o.Lockout.MaxFailedAccessAttempts=5;o.Lockout.AllowedForNewUsers=true;o.User.RequireUniqueEmail=false;})
            .AddRoles<AppRole>().AddEntityFrameworkStores<DistributionDb>().AddSignInManager().AddDefaultTokenProviders();
        b.Services.AddAuthentication(JwtBearerDefaults.AuthenticationScheme).AddJwtBearer();
        b.Services.AddOptions<JwtBearerOptions>(JwtBearerDefaults.AuthenticationScheme).Configure<IConfiguration>((o,config)=>{
            var (key,issuer,audience)=ReadJwt(config);
            o.TokenValidationParameters=new TokenValidationParameters {
            ValidateIssuer=true,ValidIssuer=issuer,ValidateAudience=true,ValidAudience=audience,ValidateIssuerSigningKey=true,
            IssuerSigningKey=new SymmetricSecurityKey(Encoding.UTF8.GetBytes(key)),ValidateLifetime=true,ClockSkew=TimeSpan.FromSeconds(30)
            };
            o.Events=new JwtBearerEvents{OnTokenValidated=async c=>{
                var id=c.Principal?.FindFirstValue(ClaimTypes.NameIdentifier);
                if(!Guid.TryParse(id,out var uid)){c.Fail("Invalid user");return;}
                var db=c.HttpContext.RequestServices.GetRequiredService<DistributionDb>();
                if(!await db.Users.AnyAsync(u=>u.Id==uid&&u.IsActive))c.Fail("Account inactive");
            }};
        });
        b.Services.AddAuthorization(o=>{foreach(var p in Permissions.All) o.AddPolicy(p,x=>x.RequireClaim("permission",p));});
        b.Services.AddSingleton<IImageProcessor, ImageProcessor>();
        b.Services.AddRateLimiter(ApiDiagnostics.ConfigureLimits);
        b.Services.AddHostedService<DiagnosticRetention>();
        b.Logging.ClearProviders();
        b.Logging.AddJsonConsole();
        b.Logging.AddFilter("Microsoft.EntityFrameworkCore.Database.Command",LogLevel.None);
        b.Services.ConfigureHttpJsonOptions(o=>o.SerializerOptions.Converters.Add(new JsonStringEnumConverter()));
        b.Services.AddProblemDetails(); b.Services.AddEndpointsApiExplorer(); b.Services.AddSwaggerGen();
        var app=b.Build();
        string key, issuer, audience;
        try { (key,issuer,audience)=ReadJwt(app.Configuration); }
        catch (InvalidOperationException error) {
            app.Logger.LogCritical("API startup configuration error: {Reason}",error.Message);
            Environment.ExitCode=1;
            return;
        }
        app.UseForwardedHeaders(new ForwardedHeadersOptions { ForwardedHeaders=ForwardedHeaders.XForwardedFor|ForwardedHeaders.XForwardedProto });
        ApiDiagnostics.Use(app);
        if(!app.Environment.IsDevelopment()){
            app.UseHsts();
            if(!string.IsNullOrWhiteSpace(app.Configuration["ASPNETCORE_HTTPS_PORT"]) || !string.IsNullOrWhiteSpace(app.Configuration["HTTPS_PORT"])) app.UseHttpsRedirection();
        }
        if(app.Environment.IsDevelopment()){app.UseSwagger();app.UseSwaggerUI();}
        app.UseRateLimiter();app.UseAuthentication();app.UseAuthorization();
        app.MapGet("/health",()=>Results.Ok(new{status="ok"}));
        ApiDiagnostics.Map(app);
        if(migrateAndExit || (app.Environment.IsDevelopment() && app.Configuration.GetValue<bool>("Database:MigrateOnStartup"))) {
            try {
                await using var scope=app.Services.CreateAsyncScope();
                var db=scope.ServiceProvider.GetRequiredService<DistributionDb>();
                await db.Database.MigrateAsync();
                await Seed.Run(db,scope.ServiceProvider.GetRequiredService<RoleManager<AppRole>>(),scope.ServiceProvider.GetRequiredService<UserManager<AppUser>>(),app.Configuration);
                app.Logger.LogInformation("Database migrations and seed completed");
            } catch(NpgsqlException ex) {
                var cs=new NpgsqlConnectionStringBuilder(app.Configuration.GetConnectionString("Distribution"));
                app.Logger.LogCritical(ex,"Cannot connect to PostgreSQL at {Host}:{Port}. Is the service running?",cs.Host,cs.Port);
                throw;
            } catch(Exception ex) {
                app.Logger.LogCritical(ex,"Database migration or seed failed");
                throw;
            }
        }
        AuthEndpoints.Map(app,issuer,audience,key);
        StoreEndpoints.Map(app); StoreClusterEndpoints.Map(app); DispatchPointEndpoints.Map(app); ProductEndpoints.Map(app); ReportEndpoints.Map(app); AllocationEndpoints.Map(app);
        ImageEndpoints.Map(app);
        StoreDeliveryEndpoints.Map(app);
        if(migrateAndExit) return;
        await app.RunAsync();
    }

    private static (string Key,string Issuer,string Audience) ReadJwt(IConfiguration config)
    {
        var key=config["Jwt:SigningKey"] ?? throw new InvalidOperationException("Jwt:SigningKey is required");
        if (Encoding.UTF8.GetByteCount(key)<32||key.StartsWith("replace-with-",StringComparison.OrdinalIgnoreCase)) throw new InvalidOperationException("Set a private JWT signing key of at least 32 bytes");
        var issuer=config["Jwt:Issuer"] ?? throw new InvalidOperationException("Jwt:Issuer is required");
        var audience=config["Jwt:Audience"] ?? throw new InvalidOperationException("Jwt:Audience is required");
        return (key,issuer,audience);
    }
}
public sealed class ApiError(int status,string message,Dictionary<string,object>? extra=null,string? code=null):Exception(message)
{public int Status=>status;public Dictionary<string,object>? Extra=>extra;public string? Code=>code;}
public static class Api
{
    public static void Check(bool value,string message,int status=400,string? code=null) {if(!value)throw new ApiError(status,message,code:code);}
    public static void Validate(params (string Field, bool Valid, string Message)[] fields)
    {
        var errors=fields.Where(x=>!x.Valid).GroupBy(x=>x.Field)
            .ToDictionary(group=>group.Key,group=>group.Select(x=>x.Message).ToArray());
        if(errors.Count>0) throw new ApiError(400,"Correct the highlighted fields.",
            new(){["errors"]=errors},"validation_failed");
    }
    public static Guid UserId(ClaimsPrincipal user)=>Guid.Parse(user.FindFirstValue(ClaimTypes.NameIdentifier)!);
    public static bool Money(decimal x)=>x>0&&x<=9999999999.99m&&decimal.Round(x,2)==x;
    public static object Page<T>(IEnumerable<T> items,int page,int pageSize,int count)=>new{items,page,pageSize,totalCount=count};
    public static (int page,int size) Paging(int page,int pageSize)=> (Math.Max(1,page),Math.Clamp(pageSize,1,100));
}
public static class Seed
{
    public static async Task Run(DistributionDb db,RoleManager<AppRole> roles,UserManager<AppUser> users,IConfiguration config)
    {
        foreach(var code in Permissions.All) if(!await db.Permissions.AnyAsync(x=>x.Code==code)) db.Permissions.Add(new Permission{Code=code,Description=code});
        await db.SaveChangesAsync();
        foreach(var name in new[]{"Manager","DeliveryExecutive"}) {
            if(!await roles.RoleExistsAsync(name)) Api.Check((await roles.CreateAsync(new AppRole{Id=Guid.CreateVersion7(),Name=name})).Succeeded,"Role seed failed",500);
            var role=(await roles.FindByNameAsync(name))!;
            var assigned=name=="Manager"?Permissions.All:Permissions.Executive;
            foreach(var code in assigned) {
                var p=await db.Permissions.SingleAsync(x=>x.Code==code);
                if(!await db.RolePermissions.AnyAsync(x=>x.RoleId==role.Id&&x.PermissionId==p.Id)) db.RolePermissions.Add(new RolePermission{RoleId=role.Id,PermissionId=p.Id});
            }
        }
        await db.SaveChangesAsync();
        var username=config["SEED_MANAGER_USERNAME"];var password=config["SEED_MANAGER_PASSWORD"];
        if(!string.IsNullOrWhiteSpace(username)||!string.IsNullOrWhiteSpace(password)) {
            Api.Check(!string.IsNullOrWhiteSpace(username)&&!string.IsNullOrWhiteSpace(password)&&password.Length>=8&&!password.StartsWith("replace-with-",StringComparison.OrdinalIgnoreCase),"Set a private manager username/password",500);
        }
        if(!string.IsNullOrWhiteSpace(username)) {
            var u=await users.FindByNameAsync(username);
            if(u==null) {
                u=new AppUser{Id=Guid.CreateVersion7(),UserName=username,FullName="Manager",LockoutEnabled=true};
                var created=await users.CreateAsync(u,password!);
                Api.Check(created.Succeeded,$"Manager seed failed: {string.Join("; ",created.Errors.Select(e=>e.Description))}",500);
            }
            if(!await users.IsInRoleAsync(u,"Manager")) {
                var assigned=await users.AddToRoleAsync(u,"Manager");
                Api.Check(assigned.Succeeded,$"Manager role seed failed: {string.Join("; ",assigned.Errors.Select(e=>e.Description))}",500);
            }
        }
    }
}
public static class AuthEndpoints
{
    public record LoginRequest(string UserName,string Password);
    public record RefreshRequest(string RefreshToken);
    public record CreateUserRequest(string? FullName,string? UserName,string? PhoneNumber,string? Password,string? Role);
    public record StatusRequest(bool IsActive);
    public record ResetPasswordRequest(string Password);
    public static void Map(WebApplication app,string issuer,string audience,string key)
    {
        var auth=app.MapGroup("/api/v1/auth").RequireRateLimiting("auth");
        auth.MapPost("/login",async(LoginRequest x,UserManager<AppUser> users,DistributionDb db,HttpContext ctx)=>{
            var user=await users.FindByNameAsync(x.UserName);
            if(user==null||!user.IsActive||await users.IsLockedOutAsync(user)||!await users.CheckPasswordAsync(user,x.Password)) {
                if(user!=null&&user.IsActive) await users.AccessFailedAsync(user);
                throw new ApiError(401,"Invalid credentials or account locked",code:"credentials_rejected");
            }
            await users.ResetAccessFailedCountAsync(user);
            var issued=await Issue(user,users,db,issuer,audience,key,ctx);
            return Results.Ok(issued.response);
        }).AllowAnonymous();
        auth.MapPost("/refresh",async(RefreshRequest x,UserManager<AppUser> users,DistributionDb db,HttpContext ctx)=>{
            var hash=Hash(x.RefreshToken);
            await using var tx=await db.Database.BeginTransactionAsync(System.Data.IsolationLevel.Serializable);
            var old=await db.RefreshTokens.SingleOrDefaultAsync(t=>t.TokenHash==hash);
            Api.Check(old!=null,"Invalid refresh token",401);
            if(old!.RevokedAt!=null) {
                await db.RefreshTokens.Where(t=>t.FamilyId==old.FamilyId&&t.RevokedAt==null).ExecuteUpdateAsync(s=>s.SetProperty(t=>t.RevokedAt,DateTime.UtcNow));
                await tx.CommitAsync(); throw new ApiError(401,"Refresh token reused");
            }
            Api.Check(old.ExpiresAt>DateTime.UtcNow,"Refresh token expired",401);
            var user=await users.FindByIdAsync(old.UserId.ToString());Api.Check(user!=null&&user.IsActive,"Account unavailable",401);
            var result=await Issue(user!,users,db,issuer,audience,key,ctx,old.FamilyId);
            old.RevokedAt=DateTime.UtcNow;old.ReplacedByTokenId=result.tokenId;
            await db.SaveChangesAsync();await tx.CommitAsync();return Results.Ok(result.response);
        }).AllowAnonymous();
        auth.MapPost("/logout",async(RefreshRequest x,DistributionDb db)=>{
            var hash=Hash(x.RefreshToken);var token=await db.RefreshTokens.SingleOrDefaultAsync(t=>t.TokenHash==hash);
            if(token!=null&&token.RevokedAt==null){token.RevokedAt=DateTime.UtcNow;await db.SaveChangesAsync();}
            return Results.NoContent();
        }).RequireAuthorization();
        auth.MapGet("/me",async(ClaimsPrincipal principal,UserManager<AppUser> users,DistributionDb db)=>{
            var u=await users.FindByIdAsync(Api.UserId(principal).ToString());Api.Check(u!=null&&u.IsActive,"Account unavailable",401);
            return Results.Ok(await Profile(u!,users,db));
        }).RequireAuthorization();
        var group=app.MapGroup("/api/v1/users");
        group.MapPost("/",async(CreateUserRequest x,UserManager<AppUser> users,RoleManager<AppRole> roles)=>{
            Api.Validate(("fullName",x.FullName?.Trim().Length is >=2 and <=150,"Enter a full name between 2 and 150 characters."),
                ("userName",!string.IsNullOrWhiteSpace(x.UserName),"Enter a username."),
                ("phoneNumber",!string.IsNullOrWhiteSpace(x.PhoneNumber),"Enter the phone number."),
                ("password",x.Password?.Length>=8,"Enter at least 8 characters."),
                ("role",x.Role is "Manager" or "DeliveryExecutive","Select an available role."));
            Api.Check(await roles.RoleExistsAsync(x.Role!),"Role unavailable");
            var u=new AppUser{Id=Guid.CreateVersion7(),FullName=x.FullName!.Trim(),UserName=x.UserName!.Trim(),PhoneNumber=x.PhoneNumber!.Trim(),LockoutEnabled=true};
            var r=await users.CreateAsync(u,x.Password!);
            if(!r.Succeeded)
                Api.Validate(r.Errors.Select(error=>(
                    error.Code.StartsWith("Password",StringComparison.Ordinal)?"password":"userName",
                    false,
                    error.Code switch {
                        "DuplicateUserName"=>"This username is already in use.",
                        "InvalidUserName"=>"Use only letters, numbers, and supported username punctuation.",
                        _ when error.Code.StartsWith("Password",StringComparison.Ordinal)=>error.Description,
                        _=>"The account could not be created. Check the username and try again."
                    })).ToArray());
            var assigned=await users.AddToRoleAsync(u,x.Role!);
            if(!assigned.Succeeded) {
                await users.DeleteAsync(u);
                throw new ApiError(500,"Could not assign user role");
            }
            return Results.Created($"/api/v1/users/{u.Id}",new{u.Id});
        }).RequireAuthorization(Permissions.UsersCreate);
        group.MapGet("/",async(string? role,UserManager<AppUser> users,DistributionDb db,int page=1,int pageSize=20,bool deliveryEligible=false)=>{
            var q=deliveryEligible ? db.DeliveryAssignees() : db.Users.AsNoTracking();
            if(!string.IsNullOrWhiteSpace(role)) {var ids=await users.GetUsersInRoleAsync(role);var userIds=ids.Select(u=>u.Id).ToArray();q=q.Where(u=>userIds.Contains(u.Id));}
            var (p,s)=Api.Paging(page,pageSize);var count=await q.CountAsync();var rows=await q.OrderBy(u=>u.UserName).Skip((p-1)*s).Take(s).Select(u=>new{u.Id,u.UserName,u.FullName,u.PhoneNumber,u.IsActive,u.ImageId}).ToListAsync();
            var pageIds=rows.Select(u=>u.Id).ToArray();
            var assigned=await (from ur in db.UserRoles join r in db.Roles on ur.RoleId equals r.Id where pageIds.Contains(ur.UserId) select new {ur.UserId,r.Name}).ToListAsync();
            var items=rows.Select(u=>new{u.Id,u.UserName,u.FullName,u.PhoneNumber,u.IsActive,u.ImageId,Roles=assigned.Where(r=>r.UserId==u.Id).Select(r=>r.Name).ToArray()}).ToList();
            return Results.Ok(Api.Page(items,p,s,count));
        }).RequireAuthorization(Permissions.UsersRead);
        group.MapPatch("/{id:guid}/status",async(Guid id,StatusRequest x,DistributionDb db)=>{
            var u=await db.Users.FindAsync(id);Api.Check(u!=null,"User not found",404);
            if(!x.IsActive && u!.IsActive && await (from ur in db.UserRoles join r in db.Roles on ur.RoleId equals r.Id where ur.UserId==id && r.Name=="Manager" select ur).AnyAsync()) {
                var otherManagers=await (from ur in db.UserRoles join r in db.Roles on ur.RoleId equals r.Id join manager in db.Users on ur.UserId equals manager.Id where ur.UserId!=id && r.Name=="Manager" && manager.IsActive select ur).AnyAsync();
                Api.Check(otherManagers,"Create and activate another manager before deactivating this account",409);
            }
            u!.IsActive=x.IsActive;u.UpdatedAt=DateTime.UtcNow;
            if(!x.IsActive)await db.RefreshTokens.Where(t=>t.UserId==id&&t.RevokedAt==null).ExecuteUpdateAsync(s=>s.SetProperty(t=>t.RevokedAt,DateTime.UtcNow));
            await db.SaveChangesAsync();return Results.NoContent();
        }).RequireAuthorization(Permissions.UsersUpdate);
        group.MapPost("/{id:guid}/reset-password",async(Guid id,ResetPasswordRequest x,UserManager<AppUser> users,DistributionDb db)=>{
            var u=await users.FindByIdAsync(id.ToString());Api.Check(u!=null&&x.Password.Length>=8,"Invalid user or password",400);
            var token=await users.GeneratePasswordResetTokenAsync(u!);var result=await users.ResetPasswordAsync(u!,token,x.Password);
            Api.Check(result.Succeeded,string.Join("; ",result.Errors.Select(e=>e.Description)));
            await db.RefreshTokens.Where(t=>t.UserId==id&&t.RevokedAt==null).ExecuteUpdateAsync(s=>s.SetProperty(t=>t.RevokedAt,DateTime.UtcNow));return Results.NoContent();
        }).RequireAuthorization(Permissions.UsersUpdate);
    }
    private static async Task<object> Profile(AppUser user,UserManager<AppUser> users,DistributionDb db)
    {
        var roles=await users.GetRolesAsync(user);
        var roleIds=await db.Roles.Where(r=>roles.Contains(r.Name!)).Select(r=>r.Id).ToArrayAsync();
        var permissions=await db.RolePermissions.Where(r=>roleIds.Contains(r.RoleId)).Select(r=>r.Permission.Code).Distinct().ToArrayAsync();
        return new{id=user.Id,user.FullName,user.ImageId,roles,permissions};
    }
    private static async Task<(object response,Guid tokenId)> Issue(AppUser user,UserManager<AppUser> users,DistributionDb db,string issuer,string audience,string key,HttpContext ctx,Guid? family=null)
    {
        var profile=await Profile(user,users,db);
        var roles=await users.GetRolesAsync(user);
        var roleIds=await db.Roles.Where(r=>roles.Contains(r.Name!)).Select(r=>r.Id).ToArrayAsync();
        var permissions=await db.RolePermissions.Where(r=>roleIds.Contains(r.RoleId)).Select(r=>r.Permission.Code).Distinct().ToArrayAsync();
        var claims=new List<Claim>{new(ClaimTypes.NameIdentifier,user.Id.ToString()),new(ClaimTypes.Name,user.UserName!)};
        claims.AddRange(permissions.Select(p=>new Claim("permission",p)));
        var lifetime=TimeSpan.FromMinutes(15);var jwt=new JwtSecurityToken(issuer,audience,claims,expires:DateTime.UtcNow.Add(lifetime),signingCredentials:new SigningCredentials(new SymmetricSecurityKey(Encoding.UTF8.GetBytes(key)),SecurityAlgorithms.HmacSha256));
        var raw=Convert.ToBase64String(RandomNumberGenerator.GetBytes(48));
        var token=new RefreshToken{UserId=user.Id,FamilyId=family??Guid.CreateVersion7(),TokenHash=Hash(raw),ExpiresAt=DateTime.UtcNow.AddDays(30),CreatedByIp=ctx.Connection.RemoteIpAddress?.ToString(),DeviceInfo=ctx.Request.Headers.UserAgent.ToString()};
        db.RefreshTokens.Add(token);await db.SaveChangesAsync();
        return (new{accessToken=new JwtSecurityTokenHandler().WriteToken(jwt),refreshToken=raw,expiresIn=(int)lifetime.TotalSeconds,user=profile},token.Id);
    }
    private static string Hash(string raw)=>Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes(raw)));
}
