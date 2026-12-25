package com.distribution.mobile.core

import kotlinx.serialization.Serializable
import okhttp3.ResponseBody
import retrofit2.http.GET
import retrofit2.http.Path
import retrofit2.http.Query
import retrofit2.http.Streaming

@Serializable data class InventoryReport(
    val items: List<InventoryReportRow>, val page: Int, val pageSize: Int, val totalCount: Int, val lowStockThreshold: Int
)

@Serializable data class InventoryReportRow(
    val id: String, val name: String, val sku: String, val imageId: String? = null, val unitOfMeasure: String,
    val quantityOnHand: Int, @Serializable(with = MoneySerializer::class) val defaultPrice: String,
    val lastStockChangeAt: String? = null, val lastPriceChangeAt: String? = null, val status: String
)

@Serializable data class ReportEvent(
    val id: String, val timestamp: String, @Serializable(with = MoneySerializer::class) val value: String,
    @Serializable(with = MoneySerializer::class) val previous: String? = null,
    @Serializable(with = MoneySerializer::class) val change: String? = null,
    @Serializable(with = MoneySerializer::class) val changePercent: String? = null,
    val changeType: String? = null, val reason: String? = null, val actorName: String? = null,
    val referenceName: String? = null
)

@Serializable data class ReportPoint(val id: String? = null, val timestamp: String,
    @Serializable(with = MoneySerializer::class) val value: String, val event: ReportEvent? = null)

@Serializable data class ProductHistoryReport(
    val id: String, val productName: String, val sku: String, val imageId: String? = null,
    val unitOfMeasure: String, val lowStockThreshold: Int, val items: List<ReportEvent>,
    val page: Int, val pageSize: Int, val totalCount: Int, val chart: List<ReportPoint>, val summary: HistorySummary
)

@Serializable data class HistorySummary(
    @Serializable(with = MoneySerializer::class) val current: String,
    @Serializable(with = MoneySerializer::class) val change: String? = null,
    @Serializable(with = MoneySerializer::class) val changePercent: String? = null,
    @Serializable(with = MoneySerializer::class) val lowest: String? = null,
    @Serializable(with = MoneySerializer::class) val highest: String? = null,
    val events: Int
)

@Serializable data class DeliveryReport(val items: List<DirectDelivery>, val page: Int, val pageSize: Int,
    val totalCount: Int, val totals: DeliveryTotals)
@Serializable data class DeliveryTotals(val deliveries: Int, val units: Long,
    @Serializable(with = MoneySerializer::class) val totalAmount: String)
@Serializable data class ReportOption(val id: String, val name: String)
@Serializable data class DeliveryReportOptions(val stores: List<ReportOption>, val actors: List<ReportOption>)

interface RichReportsApi {
    @GET("api/v1/reports/inventory-summary?view=report")
    suspend fun inventoryReport(@Query("search") search: String?, @Query("status") status: String?, @Query("sort") sort: String,
        @Query("descending") descending: Boolean, @Query("page") page: Int): InventoryReport

    @GET("api/v1/reports/products/{id}/{type}-history?view=report")
    suspend fun historyReport(@Path("id") id: String, @Path("type") type: String,
        @Query("from") from: String, @Query("to") to: String, @Query("tz") tz: String, @Query("granularity") granularity: String,
        @Query("sort") sort: String, @Query("descending") descending: Boolean, @Query("page") page: Int): ProductHistoryReport

    @GET("api/v1/reports/products/{id}/export?format=csv") @Streaming
    suspend fun exportHistory(@Path("id") id: String, @Query("type") type: String, @Query("tz") tz: String,
        @Query("from") from: String, @Query("to") to: String, @Query("granularity") granularity: String): ResponseBody

    @GET("api/v1/reports/deliveries")
    suspend fun deliveriesReport(@Query("from") from: String, @Query("to") to: String, @Query("storeId") storeId: String?,
        @Query("createdBy") actor: String?, @Query("status") status: String?, @Query("sort") sort: String,
        @Query("descending") descending: Boolean, @Query("page") page: Int): DeliveryReport

    @GET("api/v1/reports/deliveries/options")
    suspend fun deliveryReportOptions(): DeliveryReportOptions

    @GET("api/v1/reports/deliveries/export") @Streaming
    suspend fun exportDeliveries(@Query("from") from: String, @Query("to") to: String, @Query("tz") tz: String,
        @Query("storeId") storeId: String?, @Query("createdBy") actor: String?, @Query("status") status: String?,
        @Query("sort") sort: String, @Query("descending") descending: Boolean): ResponseBody
}
