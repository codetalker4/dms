package com.distribution.mobile.core

import kotlinx.serialization.Serializable

@Serializable data class Fulfillment(
    val fulfillmentRevision: Int,
    val trackingEnabled: Boolean,
    val status: String,
    val readyForWarehouseAt: String? = null,
    val completedAt: String? = null,
    val stops: List<FulfillmentStop>,
    val receipt: List<ExpectedReceipt>,
    val activity: List<FulfillmentActivity>
)
@Serializable data class FulfillmentStop(val stopId: String, val storeName: String, val confirmed: Boolean, val items: List<VehicleItem>)
@Serializable data class VehicleItem(
    val productId: String, val sku: String, val name: String, val planned: Int, val delivered: Int? = null,
    val available: Int, @Serializable(with = MoneySerializer::class) val unitPrice: String
)
@Serializable data class ExpectedReceipt(
    val key: String, val source: String, val stopId: String? = null, val expected: Int,
    val condition: String, val sku: String, val name: String, val storeName: String? = null, val received: ReceiptQuantity? = null
)
@Serializable data class FulfillmentActivity(
    val revision: Int, val kind: String, val stopId: String? = null, val note: String? = null,
    val occurredAt: String, val actorName: String? = null, val deliveries: List<DeliveryQuantity>? = null
)
@Serializable data class ReturnCatalogItem(val productId: String, val sku: String, val name: String)
@Serializable data class DeliveryQuantity(
    val productId: String, val quantity: Int, @Serializable(with = MoneySerializer::class) val unitPrice: String
)
@Serializable data class ReturnQuantity(val productId: String, val quantity: Int, val condition: String)
@Serializable data class ReceiptQuantity(val key: String, val sellable: Int, val damaged: Int, val expired: Int) {
    val total get() = sellable.toLong() + damaged + expired
}
@Serializable data class FulfillmentChange(val requestId: String, val revision: Int, val note: String? = null)
@Serializable data class DeliveryChange(val requestId: String, val revision: Int, val note: String?, val items: List<DeliveryQuantity>)
@Serializable data class PickupChange(val requestId: String, val revision: Int, val note: String?, val items: List<ReturnQuantity>)
@Serializable data class ReceiptChange(val requestId: String, val revision: Int, val note: String?, val items: List<ReceiptQuantity>)
