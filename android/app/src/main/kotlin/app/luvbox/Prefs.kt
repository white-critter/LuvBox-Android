package app.luvbox

import android.app.ActivityManager
import android.content.Context
import android.os.Environment
import org.json.JSONException
import org.json.JSONObject
import java.io.File

/** What the person chose on the screen. Only the screen's process reads and writes it. */
class Prefs(context: Context) {
    private val store = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var handle: String
        get() = store.getString("handle", "") ?: ""
        set(value) = store.edit().putString("handle", value).apply()
    var folderMode: String
        get() = store.getString("folder_mode", "flat") ?: "flat"
        set(value) = store.edit().putString("folder_mode", value).apply()
    var scanMode: String
        get() = store.getString("scan_mode", "full") ?: "full"
        set(value) = store.edit().putString("scan_mode", value).apply()
    var includeVideos: Boolean
        get() = store.getBoolean("include_videos", true)
        set(value) = store.edit().putBoolean("include_videos", value).apply()
    var includeGifs: Boolean
        get() = store.getBoolean("include_gifs", true)
        set(value) = store.edit().putBoolean("include_gifs", value).apply()
    var gifFormat: String
        get() = store.getString("gif_format", "gif") ?: "gif"
        set(value) = store.edit().putString("gif_format", value).apply()
    var gifSize: String
        get() = store.getString("gif_size", "original") ?: "original"
        set(value) = store.edit().putString("gif_size", value).apply()
    /** The save folder the person picked; empty for the usual one in the photo folder. */
    var folder: String
        get() = store.getString("folder", "") ?: ""
        set(value) = store.edit().putString("folder", value).apply()
    var maxVideoMb: Int
        get() = store.getInt("max_video_mb", 200)
        set(value) = store.edit().putInt("max_video_mb", value).apply()

    // The daily save. ``scheduleMinute`` is the minute of the day; ``scheduleNext`` the moment
    // the alarm is set for, and ``scheduleAttempt`` how often this day's run has waited so far.
    var scheduleOn: Boolean
        get() = store.getBoolean("schedule_on", false)
        set(value) = store.edit().putBoolean("schedule_on", value).apply()
    var scheduleMinute: Int
        get() = store.getInt("schedule_minute", 3 * 60)
        set(value) = store.edit().putInt("schedule_minute", value).apply()
    var scheduleCharging: Boolean
        get() = store.getBoolean("schedule_charging", true)
        set(value) = store.edit().putBoolean("schedule_charging", value).apply()
    var scheduleWifi: Boolean
        get() = store.getBoolean("schedule_wifi", true)
        set(value) = store.edit().putBoolean("schedule_wifi", value).apply()
    /** When a result is shown as a notification: "new", "problems" or "always". */
    var scheduleNotify: String
        get() = store.getString("schedule_notify", "new") ?: "new"
        set(value) = store.edit().putString("schedule_notify", value).apply()
    var scheduleNext: Long
        get() = store.getLong("schedule_next", 0)
        set(value) = store.edit().putLong("schedule_next", value).apply()
    var scheduleAttempt: Int
        get() = store.getInt("schedule_attempt", 0)
        set(value) = store.edit().putInt("schedule_attempt", value).apply()

    /** The settings of one save, in the engine's own names. */
    fun jobSettings(): String = job().toString()

    /** The same for another try at the media named by ``targets``. */
    fun retrySettings(targets: List<String>): String = job().put("targets", org.json.JSONArray(targets)).toString()

    private fun job(): JSONObject = JSONObject()
        .put("account", handle)
        .put("output_dir", outputFolder().absolutePath)
        // Where records made before folders were noted are kept.
        .put("default_dir", defaultFolder().absolutePath)
        .put("folder_mode", folderMode)
        .put("scan_mode", scanMode)
        .put("include_videos", includeVideos)
        .put("include_gifs", includeGifs)
        .put("max_video_mb", maxVideoMb)
        .put("gif_format", gifFormat)
        .put("gif_size", gifSize)

    fun outputFolder(): File = folder.takeIf { it.isNotEmpty() }?.let { File(it) } ?: defaultFolder()

    /** What a change of folder needs: the account, the folder picked and the one in use until now. */
    fun folderSettings(picked: String): String = JSONObject()
        .put("account", handle).put("output_dir", picked).put("previous_dir", outputFolder().absolutePath)
        .toString()

    companion object {
        fun defaultFolder(): File =
            File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "LuvBox")
    }
}

/**
 * The state of the current or last save, kept in a small file both processes
 * can reach, so a screen opened in the middle of a save shows where it is.
 */
data class RunState(
    val running: Boolean = false,
    val saved: Int = 0,
    val skipped: Int = 0,
    val status: String = "",
    val message: String = "",
    val name: String = "",
    /** "reconnect_required" when X no longer accepts the kept login. */
    val auth: String = "",
    /** The last save found its records damaged; the screen offers to repair them. */
    val repair: Boolean = false,
) {
    /**
     * After a new login, or a logout: what the last save said about an expired login is
     * answered and no longer shown. Any other result stays, and a save marked as running
     * loses nothing but that note.
     */
    fun loginAnswered(): RunState = when {
        auth != "reconnect_required" -> this
        running -> copy(auth = "")
        else -> RunState(repair = repair)
    }

    fun toJson(): String = JSONObject()
        .put("running", running).put("saved", saved).put("skipped", skipped)
        .put("status", status).put("message", message).put("name", name).put("auth", auth)
        .put("repair", repair)
        .toString()

    companion object {
        /** How the engine's note ends when a save checks the whole list once, whatever the setting says. */
        const val FULL_CHECK = "이번만 전체 목록을 확인합니다."

        fun isFullCheckNote(line: String): Boolean = line.endsWith(FULL_CHECK)

        private fun file(context: Context) = File(context.filesDir, "run-state.json")

        fun parse(json: String): RunState = try {
            val row = JSONObject(json)
            RunState(
                row.optBoolean("running"), row.optInt("saved"), row.optInt("skipped"),
                row.optString("status"), FolderRules.current(row.optString("message")), row.optString("name"),
                row.optString("auth"),
                row.optBoolean("repair")
            )
        } catch (_: JSONException) {
            RunState()
        }

        fun write(context: Context, state: RunState) {
            val target = file(context)
            // Each process its own, so the screen and the engine never share a half-written file.
            val temporary = File(target.path + "." + android.os.Process.myPid() + ".tmp")
            try {
                temporary.writeText(state.toJson())
                if (!temporary.renameTo(target)) temporary.delete()
            } catch (_: java.io.IOException) {
                // The screen then shows the last state it was sent.
                temporary.delete()
            }
        }

        /**
         * A process closed in the middle of a write leaves its half-written file behind,
         * under a name no later process uses. One that old is nobody's any more.
         */
        fun clearLeftovers(context: Context) {
            val old = System.currentTimeMillis() - 60_000
            context.filesDir.listFiles { file ->
                file.name.contains("-state.json.") && file.name.endsWith(".tmp") && file.lastModified() < old
            }?.forEach { it.delete() }
        }

        /** A file that says "running" is believed only while the engine's process exists. */
        fun read(context: Context): RunState {
            val state = try {
                parse(file(context).readText())
            } catch (_: java.io.IOException) {
                RunState()
            }
            if (!state.running || engineAlive(context)) return state
            // The save ended without a last word (the system closed it).
            return state.copy(running = false, status = "error", message = EngineService.FAILED)
        }

        fun engineAlive(context: Context): Boolean {
            val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            return manager.runningAppProcesses?.any { it.processName == context.packageName + ":engine" } == true
        }
    }
}
