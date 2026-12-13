package app.luvbox

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.os.Build
import android.util.Log
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject
import java.util.concurrent.Executors

/** Reads the engine's records in the screen's own process. Nothing here changes them. */
object Records {
    const val FAILED = "기록을 읽지 못했습니다. 잠시 후 다시 시도해 주세요."

    // One reader at a time; the lists are small and the screen asks for one at a time.
    private val reader = Executors.newSingleThreadExecutor { task -> Thread(task, "records") }.asCoroutineDispatcher()

    suspend fun read(context: Context, function: String, vararg arguments: Any): JSONObject = withContext(reader) {
        try {
            val module = PythonRuntime.module(context.applicationContext, "luvbox_android.records")
            JSONObject(module.callAttr(function, *arguments).toString())
        } catch (error: Throwable) {
            if (error !is JSONException) Log.e("LuvBoxRecords", "read failed", error)
            JSONObject().put("error", FAILED)
        }
    }
}

/** Small pictures of saved files for the recent list. */
object Thumbs {
    private const val SIDE = 320

    // Kept by the memory the pictures take, not by how many there are.
    private val cache = object : LruCache<String, Bitmap>(32 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount
    }

    // A few at a time: each one being made holds a decoded picture.
    @OptIn(ExperimentalCoroutinesApi::class)
    private val makers = Dispatchers.IO.limitedParallelism(3)

    suspend fun load(path: String): Bitmap? {
        cache.get(path)?.let { return it }
        return withContext(makers) {
            val made = try {
                if (path.endsWith(".mp4", ignoreCase = true)) video(path) else picture(path)
            } catch (_: Exception) {
                null
            } catch (_: OutOfMemoryError) {
                null
            }
            made?.also { cache.put(path, it) }
        }
    }

    private fun picture(path: String): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (minOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= SIDE) sample *= 2
        val decoded = BitmapFactory.decodeFile(
            path,
            BitmapFactory.Options().apply {
                inSampleSize = sample
                // Half the memory; pictures with see-through parts keep the full form.
                if (bounds.outMimeType == "image/jpeg") inPreferredConfig = Bitmap.Config.RGB_565
            }
        ) ?: return null
        return square(decoded)
    }

    /** The middle of the picture, no larger than a tile needs; long strips would otherwise stay whole. */
    private fun square(source: Bitmap): Bitmap {
        val side = minOf(source.width, source.height)
        val cut = Bitmap.createBitmap(source, (source.width - side) / 2, (source.height - side) / 2, side, side)
        val small = if (side > SIDE) Bitmap.createScaledBitmap(cut, SIDE, SIDE, true) else cut
        if (cut !== small && cut !== source) cut.recycle()
        if (small !== source) source.recycle()
        return small
    }

    private fun video(path: String): Bitmap? {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(path)
            val frame = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                retriever.getScaledFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, SIDE * 2, SIDE * 2)
            } else {
                retriever.getFrameAtTime(0)
            }
            return frame?.let { square(it) }
        } finally {
            retriever.release()
        }
    }
}
