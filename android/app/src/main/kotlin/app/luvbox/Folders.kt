package app.luvbox

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import java.io.File
import java.io.IOException

/** The phone's side of the save folder: what the picker returned, and whether its storage is there. */
object Folders {
    private fun primary(): String = Environment.getExternalStorageDirectory().absolutePath

    /** The real place of the folder the picker returned, or null when it is not a folder of this phone. */
    fun picked(context: Context, tree: Uri): String? {
        val id = try {
            DocumentsContract.getTreeDocumentId(tree)
        } catch (_: IllegalArgumentException) {
            return null
        }
        val manager = context.getSystemService(Context.STORAGE_SERVICE) as StorageManager
        val volumes = HashMap<String, String>()
        for (volume in manager.storageVolumes) {
            val name = volume.uuid ?: continue
            val root = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) volume.directory?.absolutePath else null
            volumes[name] = root ?: "/storage/$name"
        }
        val path = FolderRules.path(tree.authority, id, primary(), volumes) ?: return null
        return try {
            File(path).canonicalPath
        } catch (_: IOException) {
            null
        }
    }

    fun label(folder: File): String = FolderRules.label(folder.absolutePath, primary())

    /** Why nothing can be saved to ``folder`` right now, or null. */
    fun problem(folder: File): String? = FolderRules.problem(Environment.getExternalStorageState(folder))
}
