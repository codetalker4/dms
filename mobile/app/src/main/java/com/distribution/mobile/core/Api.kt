package com.distribution.mobile.core

import kotlinx.serialization.Serializable
import okhttp3.RequestBody
import retrofit2.Response
import retrofit2.http.*

@Serializable data class User(val id: String, val fullName: String = "", val userName: String = "", val roles: List<String> = emptyList(), val permissions: List<String> = emptyList(), val isActive: Boolean = true, val imageId: String? = null) {
    fun can(code: String) = code in permissions
}
@Serializable data class LoginRequest(val userName: String, val password: String)
@Serializable data class Session(val accessToken: String, val refreshToken: String, val expiresIn: Int = 900, val user: User)
@Serializable data class RefreshRequest(val refreshToken: String)
@Serializable data class Page<T>(val items: List<T> = emptyList(), val page: Int = 1, val pageSize: Int = 20, val totalCount: Int = 0)
@Serializable data class Store(val id: String, val name: String, val sizeCategory: String, val address: String? = null, val phoneNumber: String, val latitude: Double, val longitude: Double, val gpsAccuracyMeters: Float? = null, val isActive: Boolean = true, val clusterId: String? = null, val clusterName: String? = null, val representativeName: String? = null, val dispatchOrigin: DispatchPoint? = null, val imageId: String? = null, val createdBy: String? = null)
@Serializable data class StoreInput(val name: String, val sizeCategory: String, val address: String?, val phoneNumber: String, val latitude: Double, val longitude: Double, val gpsAccuracyMeters: Float?, val cluster: ClusterSelection? = null, val representativeName: String? = null)
@Serializable data class StatusInput(val isActive: Boolean)
@Serializable data class Product(val id: String, val sku: String, val name: String, val description: String? = null, val unitOfMeasure: String = "pcs", val quantityOnHand: Int = 0, @Serializable(with = MoneySerializer::class) val defaultPrice: String = "0.00", val isActive: Boolean = true, val imageId: String? = null)
@Serializable data class ProductInput(val sku: String, val name: String, val description: String?, val unitOfMeasure: String, val quantity: Int, @Serializable(with = MoneySerializer::class) val price: String)
@Serializable data class ProductUpdate(val name: String, val description: String?, val unitOfMeasure: String, @Serializable(with = MoneySerializer::class) val defaultPrice: String)
@Serializable data class StockAdjustment(val delta: Int, val reason: String)
@Serializable data class InventoryItem(val id: String = "", val productId: String = id, val sku: String, val name: String, val quantityOnHand: Int = 0, @Serializable(with = MoneySerializer::class) val defaultPrice: String = "0.00", val lowStock: Boolean = false)
@Serializable data class QuantityEvent(val timestamp: String, val quantityAfter: Int, val delta: Int, val changeType: String, val reason: String? = null)
@Serializable data class PriceEvent(val changedAt: String, @Serializable(with = MoneySerializer::class) val oldPrice: String? = null, @Serializable(with = MoneySerializer::class) val newPrice: String, val changedBy: String? = null)
@Serializable data class PricePreview(@Serializable(with = MoneySerializer::class) val defaultPrice: String, @Serializable(with = MoneySerializer::class) val storePrice: String? = null, @Serializable(with = MoneySerializer::class) val effectivePrice: String? = null)
@Serializable data class AllocationItem(val id: String? = null, val productId: String, val sku: String? = null, val quantity: Int, @Serializable(with = MoneySerializer::class) val defaultPriceSnapshot: String? = null, @Serializable(with = MoneySerializer::class) val unitPrice: String? = null, val saveAsStorePrice: Boolean = false, val imageId: String? = null)
@Serializable data class AllocationStop(val id: String? = null, val storeId: String, val storeName: String? = null, val sequence: Int, val items: List<AllocationItem>, val latitude: Double? = null, val longitude: Double? = null, val phoneNumber: String? = null, val sourceClusterId: String? = null, val sourceClusterName: String? = null, val imageId: String? = null)
@Serializable data class DispatchPoint(val id: Int = 1, val name: String = "Dispatch Point", val latitude: Double, val longitude: Double, val clusterCount: Int = 0)
@Serializable data class DispatchPointInput(val latitude: Double, val longitude: Double)
@Serializable data class NamedDispatchPointInput(val name: String, val latitude: Double, val longitude: Double)
@Serializable data class DispatchNetwork(val factory: DispatchPointInput? = null, val points: List<DispatchPoint> = emptyList(), val multiPointEnabled: Boolean = false)
@Serializable data class DispatchClusterChange(val clusterId: String, val expectedDispatchPointId: Int?)
@Serializable data class DispatchClusterChanges(val clusters: List<DispatchClusterChange>)
@Serializable data class Allocation(val id: String, val deliveryExecutiveId: String, val deliveryDate: String, val status: String, val notes: String? = null, val stops: List<AllocationStop> = emptyList(), val executiveName: String? = null, val totalQuantity: Long? = null, val readyForWarehouseAt: String? = null, val hasDeliveryActivity: Boolean = false, val dispatchPointId: Int? = null, val dispatchOrigin: DispatchPoint? = null, val imageId: String? = null)
@Serializable data class AllocationInput(val deliveryExecutiveId: String, val deliveryDate: String, val notes: String?, val stops: List<AllocationStop>, val dispatchPointId: Int? = null)
@Serializable data class CreateUser(val fullName: String, val userName: String, val phoneNumber: String, val password: String, val role: String)
@Serializable data class CreatedId(val id: String)
@Serializable data class DuplicateStore(val id: String, val name: String, val phoneNumber: String)
@Serializable data class Problem(
    val title: String? = null, val detail: String? = null, val code: String? = null,
    val requestId: String? = null, val errors: Map<String, List<String>> = emptyMap(),
    val duplicates: List<DuplicateStore> = emptyList(), val shortfalls: List<StockShortfall> = emptyList()
)
@Serializable data class StockShortfall(val sku: String, val requested: Int, val available: Int)
@Serializable data class StockProblem(val title: String? = null, val shortfalls: List<StockShortfall> = emptyList())
@Serializable data class ImageResult(val imageId: String)
@Serializable data class Health(val status: String)

interface Api : DirectDeliveryApi, RichReportsApi {
    @Multipart @PUT suspend fun uploadImage(@Url path: String, @Part file: okhttp3.MultipartBody.Part): ImageResult
    @DELETE suspend fun deleteImage(@Url path: String): Response<Unit>
    @GET("health/ready") suspend fun readiness(): Health
    @GET("health") suspend fun health(): Health
    @GET("api/v1/dispatch-point") suspend fun dispatchPoint(): Response<DispatchPoint>
    @PUT("api/v1/dispatch-point") suspend fun saveDispatchPoint(@Body body: DispatchPointInput): DispatchPoint
    @GET("api/v1/dispatch-points") suspend fun dispatchNetwork(): DispatchNetwork
    @PUT("api/v1/factory") suspend fun saveFactory(@Body body: DispatchPointInput): DispatchPointInput
    @POST("api/v1/dispatch-points") suspend fun createDispatchPoint(@Body body: NamedDispatchPointInput): DispatchPoint
    @PUT("api/v1/dispatch-points/{id}") suspend fun updateDispatchPoint(@Path("id") id: Int, @Body body: NamedDispatchPointInput): DispatchPoint
    @POST("api/v1/dispatch-points/{id}/archive") suspend fun archiveDispatchPoint(@Path("id") id: Int): Response<Unit>
    @PUT("api/v1/dispatch-points/{id}/clusters")
    suspend fun assignDispatchClusters(@Path("id") id: Int, @Body body: DispatchClusterChanges): Response<Unit>
    @POST("api/v1/dispatch-points/{id}/clusters/remove")
    suspend fun unassignDispatchClusters(@Path("id") id: Int, @Body body: DispatchClusterChanges): Response<Unit>
    @POST("api/v1/auth/login") suspend fun login(@Body body: LoginRequest): Session
    @POST("api/v1/auth/logout") suspend fun logout(@Body body: RefreshRequest): Response<Unit>
    @GET("api/v1/auth/me") suspend fun me(): User
    @GET("api/v1/stores") suspend fun stores(@Query("search") search: String? = null, @Query("sizeCategory") size: String? = null, @Query("isActive") active: Boolean? = null, @Query("page") page: Int = 1, @Query("clusterId") clusterId: String? = null,
        @Query("unclustered") unclustered: Boolean? = null): Page<Store>
    @POST("api/v1/stores") suspend fun createStore(@Query("confirmDuplicate") confirm: Boolean = false, @Body body: StoreInput): Store
    @GET("api/v1/stores/{id}") suspend fun store(@Path("id") id: String): Store
    @PUT("api/v1/stores/{id}") suspend fun updateStore(@Path("id") id: String, @Body body: StoreInput): Store
    @PATCH("api/v1/stores/{id}/status") suspend fun storeStatus(@Path("id") id: String, @Body body: StatusInput): Response<Unit>
    @GET("api/v1/store-clusters/options")
    suspend fun clusterOptions(@Query("search") search: String?, @Query("page") page: Int,
        @Query("dispatchPointId") dispatchPointId: Int? = null): Page<ClusterOption>
    @GET("api/v1/store-clusters")
    suspend fun storeClusters(@Query("search") search: String?, @Query("page") page: Int): Page<StoreCluster>
    @GET("api/v1/store-clusters/{id}")
    suspend fun storeCluster(@Path("id") id: String): StoreCluster
    @POST("api/v1/store-clusters")
    suspend fun createCluster(@Body body: ClusterInput): StoreCluster
    @PUT("api/v1/store-clusters/{id}")
    suspend fun updateCluster(@Path("id") id: String, @Body body: ClusterInput): Response<Unit>
    @POST("api/v1/store-clusters/{id}/archive")
    suspend fun archiveCluster(@Path("id") id: String): Response<Unit>
    @POST("api/v1/store-clusters/{id}/members")
    suspend fun addClusterMembers(@Path("id") id: String, @Body body: ClusterMembers): Response<Unit>
    @POST("api/v1/store-clusters/{id}/members/remove")
    suspend fun removeClusterMembers(@Path("id") id: String, @Body body: ClusterMembers): Response<Unit>
    @GET("api/v1/store-clusters/nearby")
    suspend fun nearbyClusterStores(@Query("latitude") latitude: Double, @Query("longitude") longitude: Double,
        @Query("radiusKm") radius: Double, @Query("page") page: Int): Page<NearbyStore>
    @GET("api/v1/store-clusters/{id}/allocation-stores")
    suspend fun allocationCluster(@Path("id") id: String, @Query("dispatchPointId") dispatchPointId: Int? = null): AllocationCluster
    @GET("api/v1/products") suspend fun products(@Query("search") search: String? = null, @Query("isActive") active: Boolean? = null, @Query("page") page: Int = 1): Page<Product>
    @POST("api/v1/products") suspend fun createProduct(@Body body: ProductInput): Product
    @GET("api/v1/products/{id}") suspend fun product(@Path("id") id: String): Product
    @PUT("api/v1/products/{id}") suspend fun updateProduct(@Path("id") id: String, @Body body: ProductUpdate): Product
    @POST("api/v1/products/{id}/stock-adjustments") suspend fun adjustStock(@Path("id") id: String, @Body body: StockAdjustment): Response<Unit>
    @PATCH("api/v1/products/{id}/status") suspend fun productStatus(@Path("id") id: String, @Body body: StatusInput): Response<Unit>
    @GET("api/v1/reports/inventory-summary") suspend fun inventory(): List<InventoryItem>
    @GET("api/v1/reports/products/{id}/quantity-history") suspend fun quantityHistory(@Path("id") id: String, @Query("from") from: String? = null, @Query("to") to: String? = null): List<QuantityEvent>
    @GET("api/v1/reports/products/{id}/price-history") suspend fun priceHistory(@Path("id") id: String, @Query("from") from: String? = null, @Query("to") to: String? = null): List<PriceEvent>
    @GET("api/v1/reports/products/{id}/export") suspend fun export(@Path("id") id: String, @Query("type") type: String, @Query("format") format: String = "csv"): okhttp3.ResponseBody
    @GET("api/v1/allocations") suspend fun allocations(@Query("page") page: Int = 1): Page<Allocation>
    @GET("api/v1/allocations/{id}") suspend fun allocation(@Path("id") id: String): Allocation
    @POST("api/v1/allocations") suspend fun createAllocation(@Body body: AllocationInput): Allocation
    @PUT("api/v1/allocations/{id}") suspend fun updateAllocation(@Path("id") id: String, @Body body: AllocationInput): Allocation
    @POST("api/v1/allocations/{id}/assign") suspend fun assign(@Path("id") id: String): Response<Unit>
    @POST("api/v1/allocations/{id}/cancel") suspend fun cancel(@Path("id") id: String): Response<Unit>
    @GET("api/v1/allocations/pricing-preview") suspend fun pricePreview(@Query("storeId") storeId: String, @Query("productId") productId: String): PricePreview
    @GET("api/v1/me/allocations") suspend fun myAllocations(@Query("page") page: Int = 1, @Query("includeCompleted") includeCompleted: Boolean = false): Page<Allocation>
    @GET("api/v1/me/allocations/{id}") suspend fun myAllocation(@Path("id") id: String): Allocation
    @GET("api/v1/allocations/{id}/fulfillment") suspend fun fulfillment(@Path("id") id: String): Fulfillment
    @GET("api/v1/me/allocations/{id}/fulfillment") suspend fun myFulfillment(@Path("id") id: String): Fulfillment
    @GET("api/v1/me/allocations/{id}/return-catalog")
    suspend fun returnCatalog(@Path("id") id: String, @Query("search") search: String?, @Query("page") page: Int,
        @Query("pageSize") pageSize: Int = 12): Page<ReturnCatalogItem>
    @PUT("api/v1/me/allocations/{id}/fulfillment/stops/{stopId}/delivery")
    suspend fun confirmDelivery(@Path("id") id: String, @Path("stopId") stopId: String, @Body body: RequestBody): Response<Unit>
    @PUT("api/v1/allocations/{id}/fulfillment/stops/{stopId}/delivery")
    suspend fun correctDelivery(@Path("id") id: String, @Path("stopId") stopId: String, @Body body: RequestBody): Response<Unit>
    @POST("api/v1/me/allocations/{id}/fulfillment/stops/{stopId}/returns")
    suspend fun recordPickup(@Path("id") id: String, @Path("stopId") stopId: String, @Body body: RequestBody): Response<Unit>
    @POST("api/v1/me/allocations/{id}/fulfillment/ready")
    suspend fun readyForWarehouse(@Path("id") id: String, @Body body: RequestBody): Response<Unit>
    @POST("api/v1/allocations/{id}/fulfillment/enable")
    suspend fun enableFulfillment(@Path("id") id: String, @Body body: RequestBody): Response<Unit>
    @POST("api/v1/allocations/{id}/fulfillment/receipt")
    suspend fun receiveFulfillment(@Path("id") id: String, @Body body: RequestBody): Response<Unit>
    @GET("api/v1/users") suspend fun users(
        @Query("role") role: String? = null,
        @Query("page") page: Int = 1,
        @Query("deliveryEligible") deliveryEligible: Boolean? = null
    ): Page<User>
    @POST("api/v1/users") suspend fun createUser(@Body body: CreateUser): CreatedId
    @PATCH("api/v1/users/{id}/status") suspend fun userStatus(@Path("id") id: String, @Body body: StatusInput): Response<Unit>
}

interface RefreshApi { @POST("api/v1/auth/refresh") suspend fun refresh(@Body body: RefreshRequest): Session }
