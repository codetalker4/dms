package com.distribution.mobile.core

import android.content.Context
import android.net.ConnectivityManager
import com.distribution.mobile.R
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import okhttp3.Request
import retrofit2.HttpException
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.UUID
import javax.net.ssl.SSLException

enum class Operation {
    SIGN_IN, SESSION, SIGN_OUT, CONNECTION, STORES, PRODUCTS, STOCK, USERS, ALLOCATIONS,
    DELIVERIES, PRICING, DISPATCH_POINT, REPORTS, EXPORT, GPS, MAP, NAVIGATION, APPLICATION;

    val wireName get() = name.lowercase()

    companion object {
        fun from(request: Request?): Operation {
            val path = request?.url?.encodedPath.orEmpty()
            return when {
                path.endsWith("/auth/login") -> SIGN_IN
                path.endsWith("/auth/logout") -> SIGN_OUT
                "/auth/" in path -> SESSION
                "/pricing-preview" in path -> PRICING
                "/stock-adjustments" in path -> STOCK
                path.endsWith("/export") -> EXPORT
                "/reports/" in path -> REPORTS
                "/me/allocations" in path -> DELIVERIES
                "/deliveries" in path || "/me/store-deliveries" in path -> DELIVERIES
                "/allocations" in path -> ALLOCATIONS
                "/dispatch-point" in path -> DISPATCH_POINT
                "/stores" in path -> STORES
                "/products" in path && "/reports/" !in path -> PRODUCTS
                "/users" in path -> USERS
                "/health" in path -> CONNECTION
                else -> APPLICATION
            }
        }
    }
}

data class AppFailure(
    val code: String,
    val operation: Operation,
    val message: String,
    val status: Int? = null,
    val retryAfterSeconds: Int? = null,
    val problem: Problem? = null,
    val requestId: String? = null,
    val eventId: String = UUID.randomUUID().toString(),
    val reportable: Boolean = true
) {
    fun messageWithReference(context: Context): String =
        if (reportable) context.getString(R.string.error_with_reference, message, requestId ?: eventId) else message
}

class ConnectionFailure(val operation: Operation, val causeError: IOException, val writeSent: Boolean = false) :
    IOException(causeError)

class HttpFailure(
    val status: Int,
    val operation: Operation,
    val problem: Problem?,
    val requestId: String?,
    val retryAfterSeconds: Int?,
    val write: Boolean = false
) : IOException()

class SessionStorageFailure : IOException()
class InvalidServerResponse : IOException()

private val errorJson = Json { ignoreUnknownKeys = true }

fun retrofit2.Response<*>.requireSuccess() {
    if (!isSuccessful) throw HttpException(this)
}

fun HttpException.toHttpFailure(): HttpFailure {
    val response = response()
    val request = response?.raw()?.request
    val problem = response?.errorBody()?.use { body ->
        val source = body.source()
        if (source.request(65_537L)) null
        else runCatching { errorJson.decodeFromString<Problem>(source.readUtf8()) }.getOrNull()
    }
    return HttpFailure(
        code(), Operation.from(request), problem,
        response?.headers()?.get("X-Request-ID") ?: problem?.requestId,
        response?.headers()?.get("Retry-After")?.toIntOrNull()?.coerceAtLeast(1),
        request?.method in setOf("POST", "PUT", "PATCH", "DELETE")
    )
}

class FailureMessages(
    private val string: (Int, Array<out Any>) -> String,
    private val hasNetwork: () -> Boolean
) {
    constructor(context: Context) : this(
        { id, args -> if (args.isEmpty()) context.getString(id) else context.getString(id, *args) },
        { context.getSystemService(ConnectivityManager::class.java)?.activeNetwork != null }
    )

    private fun message(id: Int, vararg arguments: Any) = string(id, arguments)
    fun describe(error: Exception, fallback: Operation = Operation.APPLICATION): AppFailure {
        if (error is CancellationException) throw error
        val http = when (error) {
            is HttpFailure -> error
            is HttpException -> error.toHttpFailure()
            else -> null
        }
        val operation = http?.operation?.takeUnless { it == Operation.APPLICATION }
            ?: (error as? ConnectionFailure)?.operation ?: fallback
        if (http != null) return describeHttp(http, operation)
        val cause = (error as? ConnectionFailure)?.causeError ?: error
        val code = when {
            error is ConnectionFailure && error.writeSent && operation !in sessionOperations -> "write_unconfirmed"
            cause is SessionStorageFailure -> "session_storage"
            cause is SerializationException || cause is InvalidServerResponse -> "invalid_response"
            cause is SSLException -> "tls"
            cause is IOException && cause.message?.startsWith("CLEARTEXT", ignoreCase = true) == true -> "configuration"
            cause is IOException && !hasNetwork() -> "offline"
            cause is UnknownHostException -> "dns"
            cause is SocketTimeoutException -> "timeout"
            cause is ConnectException || cause is NoRouteToHostException -> "unreachable"
            cause is IOException -> "network_error"
            else -> "app_error"
        }
        return AppFailure(code, operation, message(messageId(code)))
    }

    fun device(code: String, operation: Operation): AppFailure =
        AppFailure(code, operation, message(messageId(code)))

    private fun describeHttp(error: HttpFailure, operation: Operation): AppFailure {
        val code = when {
            error.status == 401 -> if (operation == Operation.SIGN_IN) "credentials_rejected" else "sign_in_required"
            error.status == 403 -> "permission_denied"
            error.status == 404 && operation == Operation.SIGN_IN -> "configuration"
            error.status == 404 && operation == Operation.DISPATCH_POINT &&
                error.problem?.code == "dispatch_point_missing" -> "dispatch_point_missing"
            error.status == 404 -> "not_found"
            error.status == 429 -> "rate_limited"
            error.status in setOf(502, 503, 504) && (!error.write || operation in sessionOperations) -> "service_unavailable"
            error.status >= 500 && error.write && operation !in sessionOperations -> "write_unconfirmed"
            error.status >= 500 -> "server_error"
            error.status == 409 && error.problem?.code == "duplicate_store" -> "duplicate_store"
            error.status == 409 && error.problem?.code == "insufficient_stock" -> "insufficient_stock"
            error.status == 409 -> "conflict"
            else -> "invalid_request"
        }
        val knownTitle = error.problem?.title?.takeIf {
            (error.status == 400 || error.status == 409) &&
                error.problem.code != null && error.requestId?.isRequestId() == true && it.length <= 240
        }
        val message = if (code == "rate_limited" && error.retryAfterSeconds != null) {
            message(R.string.error_rate_limited_seconds, error.retryAfterSeconds)
        } else if (code in setOf("invalid_request", "conflict") && knownTitle != null) knownTitle
        else message(messageId(code))
        return AppFailure(code, operation, message, error.status, error.retryAfterSeconds,
            error.problem, error.requestId?.takeIf(String::isRequestId), reportable = code in uploadCodes)
    }

    companion object {
        private val sessionOperations = setOf(Operation.SIGN_IN, Operation.SESSION, Operation.SIGN_OUT, Operation.CONNECTION)
        val uploadCodes = setOf("offline", "dns", "unreachable", "timeout", "tls", "network_error", "configuration",
            "invalid_response", "service_unavailable", "server_error", "rate_limited", "session_storage", "app_error",
            "write_unconfirmed", "gps_timeout", "gps_failed", "map_unavailable", "navigation_unavailable", "export_unavailable")

        private fun messageId(code: String): Int = when (code) {
            "offline" -> R.string.error_offline
            "dns" -> R.string.error_dns
            "unreachable" -> R.string.error_unreachable
            "timeout" -> R.string.error_timeout
            "tls" -> R.string.error_tls
            "network_error" -> R.string.error_network
            "configuration" -> R.string.error_configuration
            "invalid_response" -> R.string.error_invalid_response
            "session_storage" -> R.string.error_session_storage
            "credentials_rejected" -> R.string.error_credentials
            "sign_in_required" -> R.string.error_session_expired
            "permission_denied" -> R.string.error_permission
            "not_found" -> R.string.error_not_found
            "dispatch_point_missing" -> R.string.error_dispatch_missing
            "rate_limited" -> R.string.error_rate_limited
            "service_unavailable" -> R.string.error_service
            "server_error" -> R.string.error_server
            "write_unconfirmed" -> R.string.error_write_unconfirmed
            "invalid_request" -> R.string.error_invalid_request
            "duplicate_store" -> R.string.error_duplicate_store
            "insufficient_stock" -> R.string.error_insufficient_stock
            "conflict" -> R.string.error_conflict
            "gps_timeout" -> R.string.error_gps_timeout
            "gps_failed" -> R.string.error_gps_failed
            "map_unavailable" -> R.string.error_map
            "navigation_unavailable" -> R.string.error_navigation
            "export_unavailable" -> R.string.error_export
            else -> R.string.error_app
        }
    }
}

private fun String.isRequestId() = length == 32 && all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }
