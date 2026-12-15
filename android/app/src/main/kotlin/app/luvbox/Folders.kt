package app.luvbox

import android.content.Context
import android.os.Build
import android.os.Environment
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The phone's side of the save folder: its storages, the folders in them, and whether a storage is there. */
object Folders {
    private fun primary(): String = Environment.getExternalStorageDirectory().absolutePath

    /** The tops of the phone's own storage and of each card in it now, the phone's own first. */
    fun tops(context: Context): List<String> =
        // Every storage holds a folder of this app's own; what comes before it is that storage's top.
        FolderRules.tops(primary(), context.getExternalFilesDirs(null).map { it?.absolutePath }, Build.VERSION.SDK_INT)

    /** The names of the folders in ``path``, or null when it cannot be read. Read away from the screen. */
    suspend fun list(path: String): List<String>? = withContext(Dispatchers.IO) {
        try {
            // Names first: in a folder of ten thousand pictures only the few other names are looked at.
            File(path).list()?.filter { FolderRules.mayBeFolder(it) && File(path, it).isDirectory }
        } catch (_: SecurityException) {
            null
        }
    }

    /** Makes the folder ``name`` in ``path``; false when the phone refuses. */
    suspend fun make(path: String, name: String): Boolean = withContext(Dispatchers.IO) {
        try {
            File(path, name).mkdir()
        } catch (_: SecurityException) {
            false
        }
    }

    fun label(folder: File): String = FolderRules.label(folder.absolutePath, primary())

    /** Why nothing can be saved to ``folder`` right now, or null. */
    fun problem(folder: File): String? = FolderRules.problem(Environment.getExternalStorageState(folder))
}
