using Microsoft.AspNetCore.Identity.EntityFrameworkCore;
using Microsoft.EntityFrameworkCore;
using Microsoft.EntityFrameworkCore.Metadata;

namespace Distribution.Api;

public class DistributionDb(DbContextOptions<DistributionDb> options):IdentityDbContext<AppUser,AppRole,Guid>(options)
{
    public DbSet<Permission> Permissions=>Set<Permission>(); public DbSet<RolePermission> RolePermissions=>Set<RolePermission>();
    public DbSet<RefreshToken> RefreshTokens=>Set<RefreshToken>(); public DbSet<Store> Stores=>Set<Store>();
    public DbSet<Product> Products=>Set<Product>(); public DbSet<ProductStockHistory> ProductStockHistory=>Set<ProductStockHistory>();
    public DbSet<ProductPriceHistory> ProductPriceHistory=>Set<ProductPriceHistory>(); public DbSet<StoreProductPrice> StoreProductPrices=>Set<StoreProductPrice>();
    public DbSet<DeliveryAllocation> DeliveryAllocations=>Set<DeliveryAllocation>(); public DbSet<AllocationStop> AllocationStops=>Set<AllocationStop>(); public DbSet<AllocationItem> AllocationItems=>Set<AllocationItem>();
    public DbSet<FulfillmentEvent> FulfillmentEvents=>Set<FulfillmentEvent>();
    public DbSet<StoreCluster> StoreClusters=>Set<StoreCluster>();
    public DbSet<DispatchPoint> DispatchPoints=>Set<DispatchPoint>();
    public DbSet<FactoryLocation> FactoryLocations=>Set<FactoryLocation>();
    public DbSet<ImageBlob> Images=>Set<ImageBlob>();
    public DbSet<StoreDelivery> StoreDeliveries=>Set<StoreDelivery>();
    public DbSet<StoreDeliveryItem> StoreDeliveryItems=>Set<StoreDeliveryItem>();

    internal IQueryable<AppUser> DeliveryAssignees()
    {
        var eligibleUserIds =
            from membership in UserRoles
            join grant in RolePermissions on membership.RoleId equals grant.RoleId
            where grant.Permission.Code == Distribution.Api.Permissions.AllocationsReadOwn
            select membership.UserId;
        return Users.AsNoTracking().Where(user => user.IsActive && eligibleUserIds.Contains(user.Id));
    }

    protected override void OnModelCreating(ModelBuilder b)
    {
        base.OnModelCreating(b);
        b.Entity<ImageBlob>().ToTable("images");
        b.Entity<StoreDelivery>().ToTable("store_deliveries").Property(x => x.Status).HasConversion<string>();
        b.Entity<StoreDelivery>().HasMany(x => x.Items).WithOne().HasForeignKey(x => x.DeliveryId);
        b.Entity<StoreDeliveryItem>().ToTable("store_delivery_items");
        b.Entity<AppUser>().HasOne<ImageBlob>().WithMany().HasForeignKey(x=>x.ImageId).OnDelete(DeleteBehavior.SetNull);
        b.Entity<Store>().HasOne<ImageBlob>().WithMany().HasForeignKey(x=>x.ImageId).OnDelete(DeleteBehavior.SetNull);
        b.Entity<Product>().HasOne<ImageBlob>().WithMany().HasForeignKey(x=>x.ImageId).OnDelete(DeleteBehavior.SetNull);
        b.Entity<AppUser>().ToTable("users"); b.Entity<AppRole>().ToTable("roles");
        b.Entity<Microsoft.AspNetCore.Identity.IdentityUserRole<Guid>>().ToTable("user_roles");
        b.Entity<Microsoft.AspNetCore.Identity.IdentityUserClaim<Guid>>().ToTable("user_claims");
        b.Entity<Microsoft.AspNetCore.Identity.IdentityUserLogin<Guid>>().ToTable("user_logins");
        b.Entity<Microsoft.AspNetCore.Identity.IdentityRoleClaim<Guid>>().ToTable("role_claims");
        b.Entity<Microsoft.AspNetCore.Identity.IdentityUserToken<Guid>>().ToTable("user_tokens");
        b.Entity<Permission>().ToTable("permissions").HasIndex(x=>x.Code).IsUnique();
        b.Entity<RolePermission>().ToTable("role_permissions").HasKey(x=>new{x.RoleId,x.PermissionId});
        b.Entity<RolePermission>().HasOne(x=>x.Permission).WithMany().HasForeignKey(x=>x.PermissionId);
        b.Entity<RefreshToken>().ToTable("refresh_tokens").HasIndex(x=>x.TokenHash).IsUnique();
        b.Entity<RefreshToken>().HasIndex(x=>x.FamilyId);
        b.Entity<Store>().ToTable("stores").HasIndex(x=>x.PhoneNumber);
        b.Entity<StoreCluster>().ToTable("store_clusters").HasIndex(x=>x.NormalizedName).IsUnique().HasFilter("is_active");
        b.Entity<StoreCluster>().HasOne<AppUser>().WithMany().HasForeignKey(x=>x.DefaultExecutiveId).OnDelete(DeleteBehavior.Restrict);
        b.Entity<Store>().HasOne(x=>x.Cluster).WithMany().HasForeignKey(x=>x.ClusterId).OnDelete(DeleteBehavior.Restrict);
        b.Entity<Store>().HasIndex(x=>new{x.ClusterId,x.IsActive});
        b.Entity<AllocationStop>().HasOne<StoreCluster>().WithMany().HasForeignKey(x=>x.SourceClusterId).OnDelete(DeleteBehavior.Restrict);
        b.Entity<DispatchPoint>().ToTable("dispatch_points");
        b.Entity<FactoryLocation>().ToTable("factory_locations").Property(x=>x.Id).ValueGeneratedNever();
        b.Entity<DispatchPoint>().HasOne<FactoryLocation>().WithMany().HasForeignKey(x=>x.FactoryId).OnDelete(DeleteBehavior.Restrict);
        b.Entity<StoreCluster>().HasOne(x=>x.DispatchPoint).WithMany().HasForeignKey(x=>x.DispatchPointId).OnDelete(DeleteBehavior.Restrict);
        b.Entity<DeliveryAllocation>().HasOne<DispatchPoint>().WithMany().HasForeignKey(x=>x.DispatchPointId).OnDelete(DeleteBehavior.Restrict);
        b.Entity<Store>().Property(x=>x.RepresentativeName).HasMaxLength(150);
        b.Entity<Store>().HasIndex(x=>x.Name); b.Entity<Store>().HasIndex(x=>new{x.Latitude,x.Longitude});
        b.Entity<Product>().ToTable("products").HasIndex(x=>x.Sku).IsUnique();
        b.Entity<Product>().Property(x=>x.Sku).Metadata.SetAfterSaveBehavior(PropertySaveBehavior.Throw);
        b.Entity<Product>().Property(x=>x.RowVersion).IsRowVersion();
        b.Entity<Product>().Property(x=>x.DefaultPrice).HasColumnType("numeric(12,2)");
        b.Entity<ProductStockHistory>().ToTable("product_stock_history").HasIndex(x=>new{x.ProductId,x.CreatedAt});
        b.Entity<ProductPriceHistory>().ToTable("product_price_history").HasIndex(x=>new{x.ProductId,x.ChangedAt});
        b.Entity<ProductPriceHistory>().Property(x=>x.OldPrice).HasColumnType("numeric(12,2)");
        b.Entity<ProductPriceHistory>().Property(x=>x.NewPrice).HasColumnType("numeric(12,2)");
        b.Entity<StoreProductPrice>().ToTable("store_product_prices").HasIndex(x=>new{x.StoreId,x.ProductId}).IsUnique();
        b.Entity<StoreProductPrice>().Property(x=>x.Price).HasColumnType("numeric(12,2)");
        b.Entity<DeliveryAllocation>().ToTable("delivery_allocations").HasMany(x=>x.Stops).WithOne().HasForeignKey(x=>x.AllocationId);
        b.Entity<AllocationStop>().ToTable("allocation_stops").HasIndex(x=>new{x.AllocationId,x.StoreId}).IsUnique();
        b.Entity<AllocationStop>().HasMany(x=>x.Items).WithOne().HasForeignKey(x=>x.StopId);
        b.Entity<AllocationItem>().ToTable("allocation_items").HasIndex(x=>new{x.StopId,x.ProductId}).IsUnique();
        b.Entity<FulfillmentEvent>().ToTable("fulfillment_events").HasKey(x=>new{x.AllocationId,x.Revision});
        b.Entity<FulfillmentEvent>().HasIndex(x=>new{x.AllocationId,x.RequestId}).IsUnique();
        b.Entity<FulfillmentEvent>().HasOne<DeliveryAllocation>().WithMany().HasForeignKey(x=>x.AllocationId);
        b.Entity<AllocationItem>().Property(x=>x.DefaultPriceSnapshot).HasColumnType("numeric(12,2)");
        b.Entity<AllocationItem>().Property(x=>x.UnitPrice).HasColumnType("numeric(12,2)");
        b.Entity<Store>().Property(x=>x.SizeCategory).HasConversion<string>();
        b.Entity<ProductStockHistory>().Property(x=>x.ChangeType).HasConversion<string>();
        b.Entity<DeliveryAllocation>().Property(x=>x.Status).HasConversion<string>();
    }
}
