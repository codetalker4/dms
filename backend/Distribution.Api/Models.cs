using Microsoft.AspNetCore.Identity;

namespace Distribution.Api;

public static class Permissions
{
    public const string StoresCreate="stores.create", StoresRead="stores.read", StoresUpdate="stores.update";
    public const string ProductsCreate="products.create", ProductsRead="products.read", ProductsUpdate="products.update";
    public const string ReportsRead="reports.read";
    public const string AllocationsCreate="allocations.create", AllocationsRead="allocations.read", AllocationsUpdate="allocations.update", AllocationsReadOwn="allocations.read_own";
    public const string DeliveriesRecordOwn="deliveries.record_own";
    public const string UsersCreate="users.create", UsersRead="users.read", UsersUpdate="users.update";
    public const string ProductsImageUpdate="products.image.update", StoresImageUpdate="stores.image.update",
        StoresImageUpdateOwn="stores.image.update_own", UsersImageUpdate="users.image.update",
        ProfileImageUpdateOwn="profile.image.update_own";
    public const string DeliveriesCreate="deliveries.create", DeliveriesOverridePrice="deliveries.override_price",
        DeliveriesPriceUnrestricted="deliveries.price_unrestricted", DeliveriesRead="deliveries.read",
        DeliveriesReadOwn="deliveries.read_own", DeliveriesVoid="deliveries.void";
    public static readonly string[] All=[StoresCreate,StoresRead,StoresUpdate,ProductsCreate,ProductsRead,ProductsUpdate,ReportsRead,
        AllocationsCreate,AllocationsRead,AllocationsUpdate,AllocationsReadOwn,DeliveriesRecordOwn,UsersCreate,UsersRead,UsersUpdate,
        ProductsImageUpdate,StoresImageUpdate,StoresImageUpdateOwn,UsersImageUpdate,ProfileImageUpdateOwn,
        DeliveriesCreate,DeliveriesOverridePrice,DeliveriesPriceUnrestricted,DeliveriesRead,DeliveriesReadOwn,DeliveriesVoid];
    public static readonly string[] Executive=[StoresCreate,StoresRead,AllocationsReadOwn,DeliveriesRecordOwn,
        StoresImageUpdateOwn,ProfileImageUpdateOwn,DeliveriesCreate,DeliveriesOverridePrice,DeliveriesReadOwn];
}

public class AppUser:IdentityUser<Guid>
{
    public Guid? ImageId {get;set;}
    public string FullName {get;set;}="";
    public bool IsActive {get;set;}=true;
    public DateTime CreatedAt {get;set;}=DateTime.UtcNow;
    public DateTime UpdatedAt {get;set;}=DateTime.UtcNow;
}
public class AppRole:IdentityRole<Guid> { }
public class Permission {public Guid Id {get;set;}=Guid.CreateVersion7(); public string Code {get;set;}=""; public string Description {get;set;}="";}
public class RolePermission {public Guid RoleId {get;set;} public Guid PermissionId {get;set;} public Permission Permission {get;set;}=null!;}
public class RefreshToken
{
    public Guid Id {get;set;}=Guid.CreateVersion7(); public Guid UserId {get;set;}
    public string TokenHash {get;set;}=""; public DateTime ExpiresAt {get;set;}
    public DateTime? RevokedAt {get;set;} public Guid? ReplacedByTokenId {get;set;}
    public Guid FamilyId {get;set;} public string? CreatedByIp {get;set;} public string? DeviceInfo {get;set;}
}
public abstract class Audited
{
    public Guid Id {get;set;}=Guid.CreateVersion7(); public DateTime CreatedAt {get;set;}=DateTime.UtcNow;
    public DateTime UpdatedAt {get;set;}=DateTime.UtcNow; public Guid CreatedBy {get;set;} public Guid? UpdatedBy {get;set;}
}
public enum StoreSize {Small,Medium,Large}
public class StoreCluster:Audited
{
    public int? DispatchPointId {get;set;}
    [System.Text.Json.Serialization.JsonIgnore] public DispatchPoint? DispatchPoint {get;set;}
    public string Name {get;set;}="";
    public string NormalizedName {get;set;}="";
    public Guid? DefaultExecutiveId {get;set;}
    public bool IsActive {get;set;}=true;
}
public class Store:Audited
{
    public Guid? ImageId {get;set;}
    public Guid? ClusterId {get;set;}
    [System.Text.Json.Serialization.JsonIgnore] public StoreCluster? Cluster {get;set;}
    [System.ComponentModel.DataAnnotations.Schema.NotMapped] public string? ClusterName => Cluster?.Name;
    [System.ComponentModel.DataAnnotations.Schema.NotMapped] public DispatchOrigin? DispatchOrigin => Cluster?.DispatchPoint?.Origin();
    public string Name {get;set;}=""; public StoreSize SizeCategory {get;set;}
    public string? Address {get;set;} public string PhoneNumber {get;set;}="";
    public string? RepresentativeName {get;set;}
    public double Latitude {get;set;} public double Longitude {get;set;}
    public float GpsAccuracyMeters {get;set;} public DateTime GpsCapturedAt {get;set;}=DateTime.UtcNow;
    public bool IsActive {get;set;}=true;
}
public class FactoryLocation
{
    public int Id {get;set;}=1;
    public double Latitude {get;set;}
    public double Longitude {get;set;}
    public DateTime UpdatedAt {get;set;}=DateTime.UtcNow;
    public Guid UpdatedBy {get;set;}
}
public record DispatchOrigin(int Id,string Name,double Latitude,double Longitude);
public class DispatchPoint
{
    public int Id {get;set;}
    public int FactoryId {get;set;}=1;
    public string Name {get;set;}="";
    public double Latitude {get;set;}
    public double Longitude {get;set;}
    public bool IsActive {get;set;}=true;
    public DateTime UpdatedAt {get;set;}=DateTime.UtcNow;
    public Guid UpdatedBy {get;set;}
    public DispatchOrigin Origin()=>new(Id,Name,Latitude,Longitude);
}
public class Product:Audited
{
    public Guid? ImageId {get;set;}
    public string Sku {get;private set;}="";
    public Product() { }
    public Product(string sku) {Sku=sku.ToUpperInvariant();}
    public string Name {get;set;}=""; public string? Description {get;set;}
    public string UnitOfMeasure {get;set;}="pcs"; public int QuantityOnHand {get;set;}
    public decimal DefaultPrice {get;set;} public bool IsActive {get;set;}=true;
    public uint RowVersion {get;set;}
}
public enum StockChangeType {Initial,Adjustment,Allocation,AllocationReversal,Return,Damage,Receipt,FieldDelivery,FieldDeliveryReversal}
public class ProductStockHistory
{
    public Guid Id {get;set;}=Guid.CreateVersion7(); public Guid ProductId {get;set;}
    public StockChangeType ChangeType {get;set;} public int QuantityDelta {get;set;}
    public int QuantityAfter {get;set;} public string? Reason {get;set;}
    public string? ReferenceType {get;set;} public Guid? ReferenceId {get;set;}
    public Guid CreatedBy {get;set;} public DateTime CreatedAt {get;set;}=DateTime.UtcNow;
}
public class ProductPriceHistory
{
    public Guid Id {get;set;}=Guid.CreateVersion7(); public Guid ProductId {get;set;}
    public decimal? OldPrice {get;set;} public decimal NewPrice {get;set;}
    public Guid ChangedBy {get;set;} public DateTime ChangedAt {get;set;}=DateTime.UtcNow;
    public string? Reason {get;set;}
}
public class StoreProductPrice
{
    public Guid Id {get;set;}=Guid.CreateVersion7(); public Guid StoreId {get;set;}
    public Guid ProductId {get;set;} public decimal Price {get;set;}
    public Guid UpdatedBy {get;set;} public DateTime UpdatedAt {get;set;}=DateTime.UtcNow;
}
public enum AllocationStatus {Draft,Assigned,Cancelled,Completed}
public class DeliveryAllocation:Audited
{
    public int? DispatchPointId {get;set;}
    [System.Text.Json.Serialization.JsonIgnore] public string? DispatchName {get;set;}
    [System.Text.Json.Serialization.JsonIgnore] public double? DispatchLatitude {get;set;}
    [System.Text.Json.Serialization.JsonIgnore] public double? DispatchLongitude {get;set;}
    [System.ComponentModel.DataAnnotations.Schema.NotMapped] public DispatchOrigin? DispatchOrigin {get;set;}
    [System.ComponentModel.DataAnnotations.Schema.NotMapped] public string? ExecutiveName {get;set;}
    [System.ComponentModel.DataAnnotations.Schema.NotMapped] public long? TotalQuantity {get;set;}
    public Guid DeliveryExecutiveId {get;set;} public DateOnly DeliveryDate {get;set;}
    public AllocationStatus Status {get;set;}=AllocationStatus.Draft; public string? Notes {get;set;}
    public bool TrackingEnabled {get;set;}
    public int FulfillmentRevision {get;set;}
    [System.ComponentModel.DataAnnotations.Schema.NotMapped] public bool HasDeliveryActivity {get;set;}
    public DateTime? ReadyForWarehouseAt {get;set;}
    public DateTime? CompletedAt {get;set;}
    public DateTime? AssignedAt {get;set;} public DateTime? CancelledAt {get;set;}
    public List<AllocationStop> Stops {get;set;}=[];
}
public class AllocationStop
{
    [System.ComponentModel.DataAnnotations.Schema.NotMapped] public Guid? ImageId {get;set;}
    public Guid Id {get;set;}=Guid.CreateVersion7(); public Guid AllocationId {get;set;}
    public Guid StoreId {get;set;} public int Sequence {get;set;}
    public Guid? SourceClusterId {get;set;}
    public string? SourceClusterName {get;set;}
    public List<AllocationItem> Items {get;set;}=[];
    [System.ComponentModel.DataAnnotations.Schema.NotMapped] public string? PhoneNumber {get;set;}
    [System.ComponentModel.DataAnnotations.Schema.NotMapped] public string? StoreName {get;set;}
    [System.ComponentModel.DataAnnotations.Schema.NotMapped] public double? Latitude {get;set;}
    [System.ComponentModel.DataAnnotations.Schema.NotMapped] public double? Longitude {get;set;}
}
public class AllocationItem
{
    [System.ComponentModel.DataAnnotations.Schema.NotMapped] public Guid? ImageId {get;set;}
    public Guid Id {get;set;}=Guid.CreateVersion7(); public Guid StopId {get;set;}
    public Guid ProductId {get;set;} public int Quantity {get;set;}
    public decimal DefaultPriceSnapshot {get;set;} public decimal UnitPrice {get;set;}
    public bool IsPriceOverridden {get;set;}
}
public static class PriceResolver
{
    public static decimal Resolve(decimal defaultPrice,decimal? standingPrice,decimal? suppliedPrice)
        => suppliedPrice ?? standingPrice ?? defaultPrice;
}
