package com.distribution.mobile.core

import android.content.Context
import android.util.AtomicFile
import android.util.Log
import androidx.work.*
import com.distribution.mobile.BuildConfig
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.concurrent.TimeUnit

@Serializable
data class DiagnosticEvent(
    val id: String,
    val occurredAt: String,
    val appVersion: String,
    val operation: String,
    val code: String,
    val status: Int? = null,
    val requestId: String? = null
)

object Diagnostics {
    private const val tag = "DistributionDiagnostics"
    private const val batchSize = 20
    private val lock = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val json = Json { ignoreUnknownKeys = true }
    private val uploadClient = OkHttpClient.Builder().callTimeout(20, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false).followRedirects(false).build()
    private lateinit var application: Context
    private val file get() = AtomicFile(File(application.noBackupFilesDir, "diagnostics.json"))

    fun initialize(context: Context) {
        application = context.applicationContext
        if (!BuildConfig.DEBUG) {
            val periodic = PeriodicWorkRequestBuilder<DiagnosticsUploadWorker>(12, TimeUnit.HOURS)
                .setConstraints(networkConstraint()).build()
            WorkManager.getInstance(application).enqueueUniquePeriodicWork("diagnostics-periodic",
                ExistingPeriodicWorkPolicy.KEEP, periodic)
            enqueueUpload()
        }
    }

    fun failure(error: Exception, operation: Operation = Operation.APPLICATION): AppFailure =
        FailureMessages(application).describe(error, operation).also(::record)

    fun deviceFailure(code: String, operation: Operation): AppFailure =
        FailureMessages(application).device(code, operation).also(::record)

    fun message(failure: AppFailure) = failure.messageWithReference(application)

    private fun record(failure: AppFailure) {
        if (!failure.reportable || failure.code !in FailureMessages.uploadCodes) return
        val event = DiagnosticEvent(failure.eventId, Instant.now().toString(), BuildConfig.VERSION_NAME,
            failure.operation.wireName, failure.code, failure.status, failure.requestId)
        scope.launch {
            try {
                lock.withLock { save((load() + event).takeLast(200)) }
                if (!BuildConfig.DEBUG) enqueueUpload()
            } catch (_: IOException) {
                Log.w(tag, "Could not save diagnostic event")
            }
        }
    }

    suspend fun snapshot(): String = withContext(Dispatchers.IO) {
        lock.withLock { json.encodeToString(load()) }
    }

    suspend fun clear() = withContext(Dispatchers.IO) {
        lock.withLock { save(emptyList()) }
    }

    private fun networkConstraint() = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    private fun enqueueUpload() {
        val request = OneTimeWorkRequestBuilder<DiagnosticsUploadWorker>()
            .setConstraints(networkConstraint()).setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES)
            .build()
        WorkManager.getInstance(application).enqueueUniqueWork("diagnostics-upload", ExistingWorkPolicy.KEEP, request)
    }

    private fun load(): List<DiagnosticEvent> {
        if (!file.baseFile.exists()) return emptyList()
        val cutoff = Instant.now().minus(7, ChronoUnit.DAYS)
        return try {
            json.decodeFromString<List<DiagnosticEvent>>(file.readFully().decodeToString())
                .filter { Instant.parse(it.occurredAt) > cutoff }
        } catch (_: SerializationException) {
            Log.w(tag, "Diagnostics file could not be read")
            emptyList()
        }
    }

    private fun save(events: List<DiagnosticEvent>) {
        val stream = file.startWrite()
        try {
            stream.write(json.encodeToString(events).encodeToByteArray())
            file.finishWrite(stream)
        } catch (error: IOException) {
            file.failWrite(stream)
            throw error
        }
    }

    internal suspend fun upload(): Boolean = withContext(Dispatchers.IO) {
        if (BuildConfig.DEBUG) return@withContext true
        val endpoint = BuildConfig.API_BASE_URL.toHttpUrl().resolve("api/v1/diagnostics/events")
            ?: return@withContext true
        if (!endpoint.isHttps) return@withContext true
        try {
            val pending = lock.withLock { load().also(::save) }
            for (batch in pending.chunked(batchSize)) {
                currentCoroutineContext().ensureActive()
                val request = Request.Builder().url(endpoint)
                    .post(json.encodeToString(batch).toRequestBody("application/json".toMediaType())).build()
                val status = uploadClient.newCall(request).execute().use { it.code }
                if (status == 429 || status >= 500) return@withContext false
                if (status != 204) {
                    Log.w(tag, "Diagnostics were not accepted (HTTP " + status + ")")
                    return@withContext true
                }
                val sent = batch.mapTo(mutableSetOf()) { it.id }
                lock.withLock { save(load().filterNot { it.id in sent }) }
            }
            true
        } catch (_: IOException) {
            Log.w(tag, "Diagnostics could not reach the server")
            false
        }
    }
}

class DiagnosticsUploadWorker(context: Context, parameters: WorkerParameters) :
    CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = if (Diagnostics.upload()) Result.success() else Result.retry()
}
