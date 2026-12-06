package com.sanctum.tower.utils

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.drawable.Drawable
import android.widget.ImageView
import androidx.collection.LruCache
import com.sanctum.tower.R
import com.sanctum.tower.app.HailData
import kotlinx.coroutines.*
import me.zhanghai.android.appiconloader.AppIconLoader
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import kotlin.coroutines.CoroutineContext

/**
 * @author Rikka
 * Source
 * https://raw.githubusercontent.com/RikkaApps/Shizuku/master/manager/src/main/java/moe/shizuku/manager/utils/AppIconCache.kt
 */
object AppIconCache : CoroutineScope {

    private class AppIconLruCache(maxSize: Int) :
        LruCache<Triple<String, Int, Int>, Bitmap>(maxSize) {

        override fun sizeOf(key: Triple<String, Int, Int>, value: Bitmap): Int {
            return value.byteCount / 1024
        }
    }

    override val coroutineContext: CoroutineContext get() = Dispatchers.Main

    private val lruCache: LruCache<Triple<String, Int, Int>, Bitmap>

    private val drawableCache = LruCache<Pair<String, Int>, Drawable>(128)

    private val labelCache = ConcurrentHashMap<String, String>()

    private val dispatcher: CoroutineDispatcher

    private var appIconLoaders = mutableMapOf<Int, AppIconLoader>()

    private var shrinkNonAdaptiveIcons: Boolean

    private val cf by lazy { ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(0f) }) }

    init {
        // Initialize app icon lru cache
        val maxMemory = Runtime.getRuntime().maxMemory() / 1024
        val availableCacheSize = (maxMemory / 4).toInt()
        lruCache = AppIconLruCache(availableCacheSize)

        // Initialize load icon scheduler
        val availableProcessorsCount = try {
            Runtime.getRuntime().availableProcessors()
        } catch (ignored: Exception) {
            1
        }
        val threadCount = 1.coerceAtLeast(availableProcessorsCount / 2)
        val loadIconExecutor: Executor = Executors.newFixedThreadPool(threadCount)
        dispatcher = loadIconExecutor.asCoroutineDispatcher()
        shrinkNonAdaptiveIcons = HailData.synthesizeAdaptiveIcons
    }

    private fun get(packageName: String, userId: Int, size: Int): Bitmap? {
        return lruCache[Triple(packageName, userId, size)]
    }

    private fun put(packageName: String, userId: Int, size: Int, bitmap: Bitmap) {
        if (get(packageName, userId, size) == null) {
            lruCache.put(Triple(packageName, userId, size), bitmap)
        }
    }

    fun getLabel(info: ApplicationInfo, pm: android.content.pm.PackageManager): String {
        labelCache[info.packageName]?.let { return it }
        val loaded = runCatching { info.loadLabel(pm).toString() }.getOrElse { info.packageName }
        labelCache[info.packageName] = loaded
        return loaded
    }

    fun getOrLoadDrawable(
        context: Context,
        info: ApplicationInfo,
        userId: Int = HPackages.myUserId
    ): Drawable? {
        val key = info.packageName to userId
        val cached = drawableCache[key]
        if (cached != null) {
            return cached.constantState?.newDrawable(context.applicationContext.resources)?.mutate() ?: cached
        }
        val appContext = context.applicationContext
        val loaded = runCatching { info.loadIcon(appContext.packageManager) }.getOrNull()
        if (loaded != null) {
            drawableCache.put(key, loaded)
        }
        return loaded
    }

    fun clear() {
        lruCache.evictAll()
        drawableCache.evictAll()
        labelCache.clear()
    }

    fun clearLabels() {
        labelCache.clear()
    }

    @SuppressLint("NewApi")
    fun getOrLoadBitmap(context: Context, info: ApplicationInfo, userId: Int, size: Int): Bitmap {
        val cachedBitmap = get(info.packageName, userId, size)
        if (cachedBitmap != null) {
            return cachedBitmap
        }
        val appContext = context.applicationContext
        var loader = appIconLoaders[size]
        if (loader == null || shrinkNonAdaptiveIcons != HailData.synthesizeAdaptiveIcons) {
            shrinkNonAdaptiveIcons = HailData.synthesizeAdaptiveIcons
            loader = AppIconLoader(size, shrinkNonAdaptiveIcons, appContext)
            appIconLoaders[size] = loader
        }
        val bitmap = IconPack.loadIcon(info.packageName) ?: loader.loadIcon(info, false)
        put(info.packageName, userId, size, bitmap)
        return bitmap
    }

    @JvmStatic
    fun loadIconBitmapAsync(
        context: Context,
        info: ApplicationInfo,
        userId: Int,
        view: ImageView,
        setColorFilter: Boolean = false
    ): Job {
        (view.getTag(R.id.app_icon) as? Job)?.cancel()
        val appContext = context.applicationContext
        val size = view.measuredWidth.let {
            if (it > 0) it else appContext.resources.getDimensionPixelSize(R.dimen.app_icon_size)
        }
        if (shrinkNonAdaptiveIcons != HailData.synthesizeAdaptiveIcons) {
            lruCache.evictAll()
        } else {
            val cachedBitmap = get(info.packageName, userId, size)
            if (cachedBitmap != null) {
                view.setImageBitmap(cachedBitmap)
                view.colorFilter = if (setColorFilter) cf else null
                return Job().apply { complete() }
            }
        }

        val job = launch {
            val bitmap = try {
                withContext(dispatcher) {
                    getOrLoadBitmap(appContext, info, userId, size)
                }
            } catch (e: CancellationException) {
                return@launch
            } catch (e: Throwable) {
                null
            }

            if (bitmap != null) {
                view.setImageBitmap(bitmap)
            } else {
                view.setImageDrawable(if (HTarget.O) appContext.packageManager.defaultActivityIcon else null)
            }
            view.colorFilter = if (setColorFilter) cf else null
        }
        view.setTag(R.id.app_icon, job)
        return job
    }
}