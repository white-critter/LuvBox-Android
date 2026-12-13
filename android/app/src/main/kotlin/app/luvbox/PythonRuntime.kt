package app.luvbox

import android.content.Context
import com.chaquo.python.PyObject
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import java.io.File
import java.io.RandomAccessFile

/**
 * The app's Python, started once per process.
 *
 * The screen's process (which reads records) and the engine's process share
 * the files Python unpacks at its first start and first imports. A lock both
 * processes take keeps the two from unpacking the same file at the same time.
 */
object PythonRuntime {
    private var ready = false

    @Synchronized
    fun module(context: Context, name: String): PyObject {
        if (!ready) {
            RandomAccessFile(File(context.filesDir, "python-start.lock"), "rw").use { file ->
                val lock = file.channel.lock()
                try {
                    if (!Python.isStarted()) Python.start(AndroidPlatform(context.applicationContext))
                    // Everything the screen's process will ever load is loaded here, under the lock.
                    Python.getInstance().getModule("luvbox_android.records").callAttr("warm")
                } finally {
                    lock.release()
                }
            }
            ready = true
        }
        return Python.getInstance().getModule(name)
    }
}
