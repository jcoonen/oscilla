package com.jeffcoonen.oscilla

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import com.jeffcoonen.oscilla.data.WatchImageStore
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileOutputStream
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class WatchStorageRobolectricTest {

    @Test
    fun readAppNameString() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val appName = context.getString(R.string.app_name)
        assertEquals("Oscilla", appName)
    }

    @Test
    fun watchImageStorePreservesAlphaAndReadsLegacyPngFallback() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = WatchImageStore(context)
        val bmp = Bitmap.createBitmap(24, 24, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.TRANSPARENT)
            for (y in 8 until 16) {
                for (x in 8 until 16) {
                    setPixel(x, y, Color.argb(255, 27, 85, 153))
                }
            }
        }

        val savedFile = store.saveHighResLocal("test-alpha-watch", bmp)
        assertTrue(savedFile.name.endsWith(".webp"))
        val loaded = store.loadLocalBitmap("test-alpha-watch")
        assertNotNull(loaded)
        assertEquals(0, Color.alpha(loaded!!.getPixel(0, 0)))
        val center = loaded.getPixel(12, 12)
        assertEquals(255, Color.alpha(center))
        assertTrue(abs(Color.blue(center) - 153) < 20)

        store.deleteLocal("test-alpha-watch")

        // Verify legacy .png watch face files remain readable
        val legacyPng = File(savedFile.parentFile, "test-legacy-watch.png")
        legacyPng.parentFile?.mkdirs()
        FileOutputStream(legacyPng).use { out ->
            bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
        val loadedLegacy = store.loadLocalBitmap("test-legacy-watch")
        assertNotNull(loadedLegacy)
        assertEquals(Color.argb(255, 27, 85, 153), loadedLegacy!!.getPixel(12, 12))
        store.deleteLocal("test-legacy-watch")
    }

    @Test
    fun watchImageStoreCachesSavedBitmapAndEvictsOnDelete() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = WatchImageStore(context)
        val watchId = "test-cache-watch"
        val bmp = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.argb(255, 59, 130, 246))
        }

        assertNull(store.getCachedBitmap(watchId))
        store.saveHighResLocal(watchId, bmp)

        val cached = store.getCachedBitmap(watchId)
        assertNotNull(cached)
        val loaded = store.loadLocalBitmap(watchId)
        assertSame(cached, loaded)

        store.deleteLocal(watchId)
        assertNull(store.getCachedBitmap(watchId))
        assertNull(store.loadLocalBitmap(watchId))
    }
}
