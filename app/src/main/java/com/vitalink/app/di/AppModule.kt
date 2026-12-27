package com.vitalink.app.di

import android.content.Context
import com.vitalink.app.BuildConfig
import com.vitalink.app.HealthConnectManager
import com.vitalink.app.data.api.ApiService
import com.vitalink.app.data.api.AiApiService
import com.vitalink.app.data.api.PageCache
import com.vitalink.app.data.api.RefreshResult
import com.vitalink.app.data.api.SessionManager
import com.vitalink.app.data.api.SignInRefresher
import com.vitalink.app.data.api.ServerApiService
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import javax.inject.Singleton
import javax.inject.Named
import org.json.JSONObject
import java.util.concurrent.TimeUnit

@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    @Provides
    @Singleton
    fun provideOkHttpClient(signIn: SignInRefresher, @ApplicationContext context: Context): OkHttpClient {
        PageCache.init(context)
        val loggingInterceptor = HttpLoggingInterceptor().apply {
            level = if (BuildConfig.DEBUG) {
                HttpLoggingInterceptor.Level.BODY
            } else {
                HttpLoggingInterceptor.Level.NONE
            }
        }

        val supabaseInterceptor = Interceptor { chain ->
            val originalRequest = chain.request()
            // Very important for Supabase RLS:
            // apikey = anon key, but Authorization must be the logged-in user's access token.
            signIn.send { token ->
                chain.proceed(originalRequest.withSupabaseHeaders(token ?: BuildConfig.SUPABASE_ANON_KEY))
            }
        }

        return OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .callTimeout(45, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            // First, so a saved copy shows at once without waiting for the network.
            .addInterceptor(PageCache.interceptor)
            .addInterceptor(supabaseInterceptor)
            .addInterceptor(loggingInterceptor)
            .build()
            .also(PageCache::attach)
    }

    private fun Request.withSupabaseHeaders(bearerToken: String): Request {
        val builder = newBuilder()
            .header("apikey", BuildConfig.SUPABASE_ANON_KEY)
            .header("Authorization", "Bearer $bearerToken")
            .header("Content-Type", "application/json")

        // Do NOT overwrite endpoint-specific Prefer headers.
        if (header("Prefer").isNullOrBlank()) {
            builder.header("Prefer", "return=minimal")
        }
        return builder.build()
    }

    /** Shared by the Supabase and AI clients, so only one of them renews an expired sign-in. */
    @Provides
    @Singleton
    fun provideSignInRefresher(session: SessionManager): SignInRefresher {
        val http = OkHttpClient()
        return SignInRefresher(
            stored = { runBlocking { session.sessionSnapshot.first() } },
            save = { access, refresh -> runBlocking { session.updateTokens(access, refresh) } },
            signOut = { runBlocking { session.clear() } },
            requestNewToken = { refreshToken -> requestSupabaseToken(http, refreshToken) }
        )
    }

    private fun requestSupabaseToken(http: OkHttpClient, refreshToken: String): RefreshResult = try {
        val body = JSONObject().put("refresh_token", refreshToken).toString()
            .toRequestBody("application/json".toMediaType())
        val request = Request.Builder()
            .url(BuildConfig.SUPABASE_URL.trimEnd('/') + "/auth/v1/token?grant_type=refresh_token")
            .post(body)
            .header("apikey", BuildConfig.SUPABASE_ANON_KEY)
            .header("Content-Type", "application/json")
            .build()
        http.newCall(request).execute().use { response ->
            // Only these mean that the sign-in itself was refused. A busy server is not a reason to sign out.
            if (response.code in listOf(400, 401, 403)) return RefreshResult.Rejected
            if (!response.isSuccessful) return RefreshResult.Unavailable
            val json = JSONObject(response.body?.string().orEmpty())
            val access = json.optString("access_token").takeIf { it.isNotBlank() } ?: return RefreshResult.Unavailable
            RefreshResult.Renewed(access, json.optString("refresh_token").takeIf { it.isNotBlank() })
        }
    } catch (_: Exception) {
        RefreshResult.Unavailable
    }

    @Provides
    @Singleton
    fun provideRetrofit(client: OkHttpClient): Retrofit {
        val baseUrl = BuildConfig.SUPABASE_URL.trimEnd('/') + "/rest/v1/"

        return Retrofit.Builder()
            .baseUrl(baseUrl)
            .client(client)
            .addConverterFactory(GsonConverterFactory.create())
            .build()
    }

    @Provides
    @Singleton
    fun provideApiService(retrofit: Retrofit): ApiService {
        return retrofit.create(ApiService::class.java)
    }



    @Provides
    @Singleton
    @Named("server")
    fun provideServerOkHttpClient(): OkHttpClient {
        val loggingInterceptor = HttpLoggingInterceptor().apply {
            level = if (BuildConfig.DEBUG) HttpLoggingInterceptor.Level.BODY else HttpLoggingInterceptor.Level.NONE
        }
        return OkHttpClient.Builder()
            // Render can cold-start, and an AI response may take longer than a normal REST call.
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(75, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .callTimeout(90, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .addInterceptor(loggingInterceptor)
            .build()
    }

    @Provides
    @Singleton
    @Named("server")
    fun provideServerRetrofit(@Named("server") client: OkHttpClient): Retrofit {
        return Retrofit.Builder()
            .baseUrl(BuildConfig.API_BASE_URL.trimEnd('/') + "/")
            .client(client)
            .addConverterFactory(GsonConverterFactory.create())
            .build()
    }

    @Provides
    @Singleton
    fun provideServerApiService(@Named("server") retrofit: Retrofit): ServerApiService {
        return retrofit.create(ServerApiService::class.java)
    }

    @Provides
    @Singleton
    @Named("ocr")
    fun provideOcrServerApiService(@Named("server") client: OkHttpClient): ServerApiService {
        return Retrofit.Builder()
            .baseUrl("https://myhfguard-ocr.onrender.com/")
            .client(client)
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(ServerApiService::class.java)
    }

    @Provides
    @Singleton
    @Named("ai")
    fun provideAiOkHttpClient(signIn: SignInRefresher): OkHttpClient {
        val authInterceptor = Interceptor { chain ->
            val originalRequest = chain.request()

            fun authenticatedRequest(token: String?): Request {
                val builder = originalRequest.newBuilder()
                    .header("Content-Type", "application/json")
                    .header("X-MyHFGuard-Client", "android")
                if (!token.isNullOrBlank()) {
                    builder.header("Authorization", "Bearer $token")
                }
                return builder.build()
            }

            // The AI backend validates the same Supabase access token as the rest of the app,
            // so an expired one is renewed and the exact AI request is sent once more.
            signIn.send { token -> chain.proceed(authenticatedRequest(token)) }
        }
        val loggingInterceptor = HttpLoggingInterceptor().apply {
            // BODY logs may contain health data, so never log AI request bodies.
            level = if (BuildConfig.DEBUG) HttpLoggingInterceptor.Level.BASIC else HttpLoggingInterceptor.Level.NONE
        }
        return OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(75, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .callTimeout(90, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .addInterceptor(authInterceptor)
            .addInterceptor(loggingInterceptor)
            .build()
    }

    @Provides
    @Singleton
    @Named("ai")
    fun provideAiRetrofit(@Named("ai") client: OkHttpClient): Retrofit {
        return Retrofit.Builder()
            .baseUrl(BuildConfig.AI_API_BASE_URL.trimEnd('/') + "/")
            .client(client)
            .addConverterFactory(GsonConverterFactory.create())
            .build()
    }

    @Provides
    @Singleton
    fun provideAiApiService(@Named("ai") retrofit: Retrofit): AiApiService {
        return retrofit.create(AiApiService::class.java)
    }

    @Provides
    @Singleton
    fun provideHealthConnectManager(
        @ApplicationContext context: Context
    ): HealthConnectManager {
        return HealthConnectManager(context)
    }
}
