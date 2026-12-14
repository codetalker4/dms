package com.distribution.mobile.core

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.distribution.mobile.BuildConfig
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.Authenticator
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.Route
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import okhttp3.MediaType.Companion.toMediaType
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.inject.Inject
import javax.inject.Singleton

private val Context.authStore by preferencesDataStore("auth")

@Singleton class TokenStore @Inject constructor(@ApplicationContext private val context: Context) {
    private val access = stringPreferencesKey("access")
    private val refresh = stringPreferencesKey("refresh")
    private val alias = "distribution_tokens"
    private val _invalidations = MutableStateFlow(0L)
    val invalidations: StateFlow<Long> = _invalidations
    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build())
        }.generateKey()
    }
    private fun encrypt(value: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        return Base64.getEncoder().encodeToString(cipher.iv + cipher.doFinal(value.toByteArray(Charsets.UTF_8)))
    }
    private fun decrypt(value: String?): String? = try {
        if (value == null) null else {
            val bytes = Base64.getDecoder().decode(value)
            Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes.copyOfRange(0, 12))) }
                .doFinal(bytes.copyOfRange(12, bytes.size)).toString(Charsets.UTF_8)
        }
    } catch (_: Exception) { null }
    suspend fun access(): String? = decrypt(context.authStore.data.first()[access])
    suspend fun refresh(): String? = decrypt(context.authStore.data.first()[refresh])
    suspend fun save(session: Session) = context.authStore.edit { it[access] = encrypt(session.accessToken); it[refresh] = encrypt(session.refreshToken) }.let { Unit }
    suspend fun clear() = context.authStore.edit { it.remove(access); it.remove(refresh) }.let { Unit }
    suspend fun invalidate() { clear(); _invalidations.value += 1 }
}

@Singleton class SessionAuthenticator @Inject constructor(private val tokens: TokenStore, private val refreshApi: RefreshApi) : Authenticator {
    override fun authenticate(route: Route?, response: Response): Request? {
        val path = response.request.url.encodedPath
        if (path.endsWith("/auth/login") || path.endsWith("/auth/refresh") || path.endsWith("/auth/logout")) return null
        if (responseCount(response) > 1) { runBlocking { tokens.invalidate() }; return null }
        return synchronized(this) {
            runBlocking {
                val old = response.request.header("Authorization")?.removePrefix("Bearer ")
                val current = tokens.access()
                if (current != null && current != old) return@runBlocking response.request.newBuilder().header("Authorization", "Bearer $current").build()
                val refresh = tokens.refresh() ?: run { tokens.invalidate(); return@runBlocking null }
                try {
                    val session = refreshApi.refresh(RefreshRequest(refresh))
                    tokens.save(session)
                    response.request.newBuilder().header("Authorization", "Bearer ${session.accessToken}").build()
                } catch (_: Exception) { tokens.invalidate(); null }
            }
        }
    }
    private fun responseCount(response: Response): Int { var count = 1; var prior = response.priorResponse; while (prior != null) { count++; prior = prior.priorResponse }; return count }
}

@Module @InstallIn(SingletonComponent::class) object NetworkModule {
    private val json = Json { ignoreUnknownKeys = true }
    private fun retrofit(client: OkHttpClient): Retrofit = Retrofit.Builder().baseUrl(BuildConfig.API_BASE_URL).client(client)
        .addConverterFactory(json.asConverterFactory("application/json".toMediaType())).build()
    @Provides @Singleton fun refreshApi(): RefreshApi = retrofit(OkHttpClient.Builder().build()).create(RefreshApi::class.java)
    @Provides @Singleton fun api(tokens: TokenStore, authenticator: SessionAuthenticator): Api {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val token = runBlocking { tokens.access() }
            val request = chain.request().newBuilder().apply { if (token != null) header("Authorization", "Bearer $token") }.build()
            chain.proceed(request)
        }.authenticator(authenticator).build()
        return retrofit(client).create(Api::class.java)
    }
}
