package com.distribution.mobile.core

import android.annotation.SuppressLint
import android.content.Context
import android.app.PendingIntent
import androidx.core.location.LocationCompat
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.location.LocationSettingsRequest
import com.google.android.gms.common.api.ResolvableApiException
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.CancellationException
import javax.inject.Inject
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

data class GpsFix(val latitude: Double, val longitude: Double, val accuracy: Float)
sealed interface LocationSettingsState {
    data object Ready : LocationSettingsState
    data class ResolutionRequired(val resolution: PendingIntent) : LocationSettingsState
    data object Unavailable : LocationSettingsState
}

class GpsCapture @Inject constructor(@ApplicationContext private val context: Context) {
    suspend fun checkSettings(): LocationSettingsState {
        val request = LocationSettingsRequest.Builder().addLocationRequest(
            LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 1000L).build()
        ).setAlwaysShow(true).build()
        return try {
            LocationServices.getSettingsClient(context).checkLocationSettings(request).await()
            LocationSettingsState.Ready
        } catch (e: ResolvableApiException) {
            LocationSettingsState.ResolutionRequired(e.resolution)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            LocationSettingsState.Unavailable
        }
    }
    @SuppressLint("MissingPermission")
    suspend fun capture(onProgress: (Float) -> Unit): GpsFix? {
        val client = LocationServices.getFusedLocationProviderClient(context)
        val request = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 1000L).setMinUpdateIntervalMillis(500L).build()
        var best: GpsFix? = null
        lateinit var callback: LocationCallback
        val result = withTimeoutOrNull(15_000L) {
            suspendCancellableCoroutine<GpsFix> { continuation ->
                callback = object : LocationCallback() {
                    override fun onLocationResult(result: LocationResult) {
                        for (location in result.locations) {
                            if (LocationCompat.isMock(location) || !location.hasAccuracy()) continue
                            if (!location.latitude.isFinite() || !location.longitude.isFinite()) continue
                            val fix = GpsFix(location.latitude, location.longitude, location.accuracy)
                            if (best == null || fix.accuracy < best!!.accuracy) { best = fix; onProgress(fix.accuracy) }
                            if (fix.accuracy <= 10f && continuation.isActive) continuation.resume(fix)
                        }
                    }
                }
                client.requestLocationUpdates(request, callback, context.mainLooper).addOnFailureListener { error ->
                    if (continuation.isActive) continuation.resumeWithException(error)
                }
                continuation.invokeOnCancellation { client.removeLocationUpdates(callback) }
            }
        }
        client.removeLocationUpdates(callback)
        return result ?: best
    }
}
