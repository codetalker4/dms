package com.distribution.mobile.core

import kotlinx.serialization.Serializable
import retrofit2.Response
import retrofit2.http.*

@Serializable data class DeliveryCatalogItem(
    val productId: String, val sku: String, val name: String, val unitOfMeasure: String,
    val imageId: String? = null, val availableQuantity: Int,
    @Serializable(with = MoneySerializer::class) val defaultPrice: String,
    @Serializable(with = MoneySerializer::class) val suggestedPrice: String,
    @Serializable(with = MoneySerializer::class) val minPrice: String? = null,
    @Serializable(with = MoneySerializer::class) val maxPrice: String? = null
)

@Serializable data class DirectDeliveryLineInput(
    val productId: String, val quantity: Int, @Serializable(with = MoneySerializer::class) val unitPrice: String
)

@Serializable data class DirectDeliveryInput(
    val idempotencyKey: String, val items: List<DirectDeliveryLineInput>, val notes: String? = null,
    val latitude: Double? = null, val longitude: Double? = null, val gpsAccuracyMeters: Float? = null
)

@Serializable data class DirectDeliveryLine(
    val productId: String, val sku: String, val name: String, val imageId: String? = null, val quantity: Int,
    @Serializable(with = MoneySerializer::class) val defaultPriceSnapshot: String,
    @Serializable(with = MoneySerializer::class) val unitPrice: String,
    @Serializable(with = MoneySerializer::class) val lineTotal: String, val isPriceOverridden: Boolean = false
)

@Serializable data class DirectDelivery(
    val id: String, val storeId: String, val storeName: String, val storeImageId: String? = null,
    val createdBy: String, val actorName: String, val deliveredAt: String, val status: String,
    val lineCount: Int, val units: Long,
    @Serializable(with = MoneySerializer::class) val totalAmount: String,
    val notes: String? = null, val voidReason: String? = null, val items: List<DirectDeliveryLine> = emptyList()
)

@Serializable data class VoidDelivery(val reason: String)

interface DirectDeliveryApi {
    @GET("api/v1/deliveries/catalog")
    suspend fun deliveryCatalog(@Query("storeId") storeId: String, @Query("search") search: String? = null,
        @Query("page") page: Int = 1): Page<DeliveryCatalogItem>
    @POST("api/v1/stores/{id}/deliveries")
    suspend fun createDirectDelivery(@Path("id") storeId: String, @Body input: DirectDeliveryInput): DirectDelivery
    @GET("api/v1/stores/{id}/deliveries")
    suspend fun storeDeliveries(@Path("id") storeId: String, @Query("page") page: Int = 1): Page<DirectDelivery>
    @GET("api/v1/me/store-deliveries")
    suspend fun myStoreDeliveries(@Query("storeId") storeId: String? = null, @Query("page") page: Int = 1,
        @Query("recent") recent: Boolean = false): Page<DirectDelivery>
    @GET("api/v1/deliveries/{id}") suspend fun directDelivery(@Path("id") id: String): DirectDelivery
    @POST("api/v1/deliveries/{id}/void")
    suspend fun voidDirectDelivery(@Path("id") id: String, @Body body: VoidDelivery): Response<Unit>
}
