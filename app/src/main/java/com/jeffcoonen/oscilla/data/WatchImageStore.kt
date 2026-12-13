package com.jeffcoonen.oscilla.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import kotlin.math.min

class WatchImageStore(private val context: Context) {
    private val imageDir: File
        get() = File(context.applicationContext.filesDir, "watch_faces").apply { mkdirs() }

    private val memoryCache: LruCache<String, Bitmap> = object : LruCache<String, Bitmap>(
        ((Runtime.getRuntime().maxMemory() / 16L) / 1024L).toInt().coerceIn(4 * 1024, 24 * 1024)
    ) {
        override fun sizeOf(key: String, value: Bitmap): Int =
            (value.allocationByteCount / 1024).coerceAtLeast(1)
    }

    fun getCachedBitmap(watchId: String): Bitmap? = memoryCache.get(watchId)

    fun localImageFile(watchId: String): File = File(imageDir, "$watchId.webp")

    private fun legacyPngFile(watchId: String): File = File(imageDir, "$watchId.png")

    private fun legacyJpegFile(watchId: String): File = File(imageDir, "$watchId.jpg")

    suspend fun saveHighResLocal(watchId: String, bitmap: Bitmap): File = withContext(Dispatchers.IO) {
        val scaled = scaleDownBitmap(bitmap, maxEdge = 1024)
        val alphaSafe = if (scaled.config != Bitmap.Config.ARGB_8888) {
            scaled.copy(Bitmap.Config.ARGB_8888, false)
        } else {
            scaled
        }
        val file = localImageFile(watchId)
        FileOutputStream(file).use { out ->
            alphaSafe.compress(Bitmap.CompressFormat.WEBP_LOSSY, 88, out)
        }
        memoryCache.put(watchId, alphaSafe)
        val legacyPng = legacyPngFile(watchId)
        if (legacyPng.exists()) legacyPng.delete()
        val legacyJpg = legacyJpegFile(watchId)
        if (legacyJpg.exists()) legacyJpg.delete()
        file
    }

    suspend fun deleteLocal(watchId: String) = withContext(Dispatchers.IO) {
        memoryCache.remove(watchId)
        val file = localImageFile(watchId)
        if (file.exists()) file.delete()
        val legacyPng = legacyPngFile(watchId)
        if (legacyPng.exists()) legacyPng.delete()
        val legacyJpg = legacyJpegFile(watchId)
        if (legacyJpg.exists()) legacyJpg.delete()
    }

    suspend fun loadLocalBitmap(watchId: String): Bitmap? {
        memoryCache.get(watchId)?.let { return it }
        return withContext(Dispatchers.IO) {
            memoryCache.get(watchId)?.let { return@withContext it }
            val opts = BitmapFactory.Options().apply {
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val decoded = when {
                localImageFile(watchId).let { it.exists() && it.length() > 0L } ->
                    BitmapFactory.decodeFile(localImageFile(watchId).absolutePath, opts)
                legacyPngFile(watchId).let { it.exists() && it.length() > 0L } ->
                    BitmapFactory.decodeFile(legacyPngFile(watchId).absolutePath, opts)
                legacyJpegFile(watchId).let { it.exists() && it.length() > 0L } ->
                    BitmapFactory.decodeFile(legacyJpegFile(watchId).absolutePath, opts)
                else -> null
            }
            if (decoded != null) {
                memoryCache.put(watchId, decoded)
            }
            decoded
        }
    }

    suspend fun decodeFromUri(uri: Uri): Bitmap? = withContext(Dispatchers.IO) {
        val opts = BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        context.applicationContext.contentResolver.openInputStream(uri)?.use { stream ->
            val raw = BitmapFactory.decodeStream(stream, null, opts) ?: return@use null
            scaleDownBitmap(raw, maxEdge = 1024)
        }
    }

    private fun scaleDownBitmap(bitmap: Bitmap, maxEdge: Int): Bitmap {
        val w = bitmap.width
        val h = bitmap.height
        val longest = maxOf(w, h)
        if (longest <= maxEdge) return bitmap
        val ratio = min(maxEdge.toFloat() / w, maxEdge.toFloat() / h)
        return Bitmap.createScaledBitmap(
            bitmap,
            (w * ratio).toInt().coerceAtLeast(1),
            (h * ratio).toInt().coerceAtLeast(1),
            true
        )
    }
}
