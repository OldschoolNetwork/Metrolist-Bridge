@file:OptIn(ExperimentalCoilApi::class)

/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.android.utils

import android.content.Context
import coil3.ImageLoader
import coil3.annotation.ExperimentalCoilApi
import coil3.intercept.Interceptor
import coil3.memory.MemoryCache
import coil3.network.DeDupeConcurrentRequestStrategy
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.maxBitmapSize
import coil3.size.Size
import coil3.request.CachePolicy
import coil3.request.ImageResult
import coil3.request.SuccessResult
import com.metrolist.android.playback.DownloadedArtwork
import com.metrolist.shared.network.ArtworkResponseSizeLimitInterceptor
import com.metrolist.shared.network.PublicArtworkDns
import com.metrolist.shared.network.sharedOkHttpClient
import com.metrolist.shared.settings.Settings
import com.metrolist.shared.storage.ResizableImageDiskCache
import com.metrolist.shared.utils.ArtworkSizingInterceptor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okio.Path.Companion.toPath
import java.util.concurrent.TimeUnit

fun createAppImageLoader(context: Context): ImageLoader {
    val appContext = context.applicationContext
    val maxImageCacheSize = Settings.shared.maxImageCacheSize
    val tv = appContext.isAndroidTv()
    val heap = Runtime.getRuntime().maxMemory()
    val memoryBytes = if (tv) minOf(heap / 14, 12L * 1024 * 1024) else heap / 4
    val okHttpClient =
        sharedOkHttpClient
            .newBuilder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .dns(PublicArtworkDns)
            .addNetworkInterceptor(ArtworkResponseSizeLimitInterceptor)
            .build()

    lateinit var imageLoader: ImageLoader
    imageLoader =
        ImageLoader
            .Builder(appContext)
            .apply {
                if (tv) {
                    maxBitmapSize(Size(640, 640))
                    decoderCoroutineContext(Dispatchers.Default.limitedParallelism(2))
                    fetcherCoroutineContext(Dispatchers.IO.limitedParallelism(3))
                }
            }
            .components {
                add(DownloadedArtworkFallbackInterceptor(appContext))
                add(ArtworkSizingInterceptor { imageLoader })
                add(
                    OkHttpNetworkFetcherFactory(
                        concurrentRequestStrategy = { DeDupeConcurrentRequestStrategy() },
                        callFactory = { okHttpClient },
                    ),
                )
            }.memoryCache {
                MemoryCache
                    .Builder()
                    .maxSizeBytes(memoryBytes)
                    .weakReferencesEnabled(!tv)
                    .build()
            }.diskCache {
                ResizableImageDiskCache(
                    appContext.cacheDir
                        .resolve("coil")
                        .absolutePath
                        .toPath(),
                    maxImageCacheSize * 1024 * 1024L,
                )
            }.diskCachePolicy(CachePolicy.ENABLED)
            .memoryCachePolicy(CachePolicy.ENABLED)
            .build()
    if (tv) {
        // The application owns this singleton. Avoid creating an image loader on a trim event.
        appContext.registerComponentCallbacks(object : android.content.ComponentCallbacks2 {
            override fun onConfigurationChanged(newConfig: android.content.res.Configuration) = Unit
            override fun onLowMemory() { imageLoader.memoryCache?.clear() }
            override fun onTrimMemory(level: Int) {
                when {
                    level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL -> onLowMemory()
                    level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ->
                        imageLoader.memoryCache?.trimToSize(memoryBytes / 3)
                }
            }
        })
    }
    return imageLoader
}

private class DownloadedArtworkFallbackInterceptor(
    context: Context,
) : Interceptor {
    private val artwork = DownloadedArtwork(context)

    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
        val request = chain.request
        val url = request.data as? String ?: return chain.proceed()
        if (!url.startsWith("https://")) return chain.proceed()

        val result = chain.proceed()
        if (result is SuccessResult) return result
        val file = withContext(Dispatchers.IO) { artwork.file(url).takeIf { it.length() > 0 } } ?: return result
        val fallback =
            chain
                .withRequest(
                    request
                        .newBuilder()
                        .data(file)
                        .memoryCacheKey(null as String?)
                        .diskCacheKey(null)
                        .build(),
                ).proceed()
        return if (fallback is SuccessResult) fallback.copy(request = request) else result
    }
}
