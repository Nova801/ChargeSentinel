package com.chargesentinel.data.remote

import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient

internal object HttpClient {
    val instance: OkHttpClient = OkHttpClient.Builder()
        .callTimeout(20, TimeUnit.SECONDS)
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .addNetworkInterceptor { chain ->
            val response = chain.proceed(chain.request())
            // OkHttp otherwise follows up immediately on 503 with Retry-After: 0.
            if (response.code == 503) response.newBuilder().removeHeader("Retry-After").build()
            else response
        }
        .build()
}
