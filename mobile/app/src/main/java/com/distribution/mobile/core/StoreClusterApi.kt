package com.distribution.mobile.core

import kotlinx.serialization.Serializable

@Serializable data class ClusterOption(val id: String, val name: String, val dispatchPointId: Int? = null, val dispatchPointName: String? = null)
@Serializable data class StoreCluster(
    val id: String,
    val name: String,
    val defaultExecutiveId: String? = null,
    val defaultExecutiveName: String? = null,
    val storeCount: Int = 0,
    val dispatchOrigin: DispatchPoint? = null
)
@Serializable data class ClusterInput(val name: String, val defaultExecutiveId: String? = null)
@Serializable data class ClusterSelection(val clusterId: String? = null, val expectedClusterId: String? = null)
@Serializable data class ClusterMember(val storeId: String, val expectedClusterId: String? = null)
@Serializable data class ClusterMembers(val stores: List<ClusterMember>)
@Serializable data class NearbyStore(val store: Store, val distanceKm: Double)
@Serializable data class AllocationCluster(
    val id: String,
    val name: String,
    val defaultExecutiveId: String? = null,
    val stores: List<Store>,
    val dispatchPointId: Int? = null
)
