package app.luvbox

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.FileProvider
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/** Finding, fetching and handing over the app's next version. */
object Updates {
    const val FAILED = "새 버전을 받지 못했습니다. 인터넷 연결을 확인한 뒤 다시 눌러 주세요."
    const val NOT_OURS = "받은 파일이 LuvBox의 새 버전이 아니어서 지웠습니다. 잠시 후 다시 받아 주세요."
    const val NO_INSTALLER = "폰의 설치 화면을 열지 못했습니다."

    class Stopped : IOException()

    private const val AUTHORITY = "app.luvbox.files"
    private const val DESCRIPTION_LIMIT = 1024 * 1024
    private const val REDIRECTS = 5

    private fun folder(context: Context) = File(context.cacheDir, "update")

    private fun file(context: Context, version: String) = File(folder(context), "LuvBox-$version.apk")

    /**
     * Where a test build looks instead of GitHub. A released app has no such
     * place: it asks GitHub and accepts nothing from anywhere else.
     */
    @Volatile
    var testSource: String? = null
        set(value) {
            field = if (BuildConfig.DEBUG) value else null
        }

    private fun permitted(url: String): Boolean {
        if (UpdateRules.allowed(url)) return true
        val test = testSource ?: return false
        return BuildConfig.DEBUG && URL(url).authority == URL(test).authority
    }

    /** Opens `address`, following redirects only to places releases may come from. */
    private fun open(address: String, accept: String): HttpURLConnection {
        var next = address
        repeat(REDIRECTS + 1) {
            if (!permitted(next)) throw IOException("refused")
            val connection = URL(next).openConnection() as HttpURLConnection
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 15_000
            connection.readTimeout = 30_000
            connection.setRequestProperty("Accept", accept)
            connection.setRequestProperty("User-Agent", "LuvBox-Android/" + BuildConfig.VERSION_NAME)
            val status = try {
                connection.responseCode
            } catch (error: IOException) {
                connection.disconnect()
                throw error
            }
            if (status in 301..308 && status != 304) {
                val location = connection.getHeaderField("Location")
                connection.disconnect()
                next = URL(URL(next), location ?: throw IOException("redirect")).toString()
                return@repeat
            }
            if (status != 200) {
                connection.disconnect()
                throw IOException("status $status")
            }
            return connection
        }
        throw IOException("redirects")
    }

    /** An answer that was read: the newer version, or none. */
    class Answer(val offer: UpdateRules.Offer?)

    /** What the release page answers, or nothing when it could not be asked. Quiet about every failure. */
    fun check(): Answer? {
        val source = if (BuildConfig.DEBUG) testSource ?: return null else UpdateRules.LATEST
        return try {
            val connection = open(source, "application/vnd.github+json")
            val text = try {
                val bytes = connection.inputStream.use { stream ->
                    val buffer = java.io.ByteArrayOutputStream()
                    val chunk = ByteArray(16 * 1024)
                    while (true) {
                        val count = stream.read(chunk)
                        if (count < 0) break
                        buffer.write(chunk, 0, count)
                        if (buffer.size() > DESCRIPTION_LIMIT) throw IOException("too long")
                    }
                    buffer.toByteArray()
                }
                String(bytes, Charsets.UTF_8)
            } finally {
                connection.disconnect()
            }
            val release = JSONObject(text)
            val listed = release.optJSONArray("assets")
            val assets = (0 until (listed?.length() ?: 0)).mapNotNull { index ->
                val row = listed?.optJSONObject(index) ?: return@mapNotNull null
                UpdateRules.Asset(
                    row.optString("name"), row.optString("browser_download_url"), row.optLong("size", -1),
                    row.optString("state", "uploaded") == "uploaded"
                )
            }
            val offer = UpdateRules.offer(
                if (release.isNull("tag_name")) null else release.optString("tag_name"),
                release.optBoolean("draft"), release.optBoolean("prerelease"), assets,
                if (release.isNull("body")) null else release.optString("body"), BuildConfig.VERSION_NAME
            )
            // A test build's stand-in for GitHub serves the file from its own address.
            Answer(offer ?: if (BuildConfig.DEBUG) testOffer(release, assets) else null)
        } catch (_: IOException) {
            null
        } catch (_: JSONException) {
            null
        } catch (_: RuntimeException) {
            null
        }
    }

    private fun testOffer(release: JSONObject, assets: List<UpdateRules.Asset>): UpdateRules.Offer? {
        val found = UpdateRules.version(release.optString("tag_name")) ?: return null
        val current = UpdateRules.version(BuildConfig.VERSION_NAME) ?: return null
        val app = assets.firstOrNull { it.name == UpdateRules.ASSET } ?: return null
        if (UpdateRules.code(found) <= UpdateRules.code(current) || !permitted(app.url)) return null
        return UpdateRules.Offer(found.joinToString("."), app.url, app.size, UpdateRules.summary(release.optString("body")))
    }

    /** The file of `offer` if an earlier fetch left it whole. */
    fun fetched(context: Context, offer: UpdateRules.Offer): File? =
        file(context, offer.version).takeIf { it.isFile && it.length() == offer.size && problem(context, it, offer) == null }

    /** Fetches `offer` into the app's own space. Throws [Stopped] when `cancelled` turns true. */
    @Throws(IOException::class)
    fun download(context: Context, offer: UpdateRules.Offer, cancelled: () -> Boolean, progress: (Long) -> Unit): File {
        val target = file(context, offer.version)
        val part = File(target.path + ".part")
        folder(context).mkdirs()
        clear(context)
        folder(context).mkdirs()
        try {
            val connection = open(offer.url, "application/octet-stream")
            try {
                var done = 0L
                connection.inputStream.use { input ->
                    part.outputStream().use { output ->
                        val chunk = ByteArray(64 * 1024)
                        while (true) {
                            if (cancelled()) throw Stopped()
                            val count = input.read(chunk)
                            if (count < 0) break
                            done += count
                            if (done > offer.size) throw IOException("longer than announced")
                            output.write(chunk, 0, count)
                            progress(done)
                        }
                    }
                }
                if (done != offer.size) throw IOException("shorter than announced")
            } finally {
                connection.disconnect()
            }
            if (!part.renameTo(target)) throw IOException("rename")
            return target
        } catch (error: IOException) {
            part.delete()
            throw error
        } catch (error: RuntimeException) {
            part.delete()
            throw IOException(error)
        }
    }

    /** Removes what earlier fetches left behind. */
    fun clear(context: Context) {
        folder(context).listFiles()?.forEach { it.delete() }
    }

    @Suppress("DEPRECATION")
    private fun signers(info: PackageInfo): Set<String>? {
        val certificates = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val signing = info.signingInfo
            when {
                signing == null -> info.signatures
                signing.hasMultipleSigners() -> signing.apkContentsSigners
                else -> signing.signingCertificateHistory
            }
        } else {
            info.signatures
        }
        if (certificates == null || certificates.isEmpty()) return null
        val digest = MessageDigest.getInstance("SHA-256")
        return certificates.map { one -> digest.digest(one.toByteArray()).joinToString("") { "%02x".format(it) } }.toSet()
    }

    @Suppress("DEPRECATION")
    private fun describe(context: Context, path: String?): PackageInfo? {
        val manager = context.packageManager
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_SIGNATURES
        } else {
            PackageManager.GET_SIGNATURES
        }
        return try {
            if (path == null) manager.getPackageInfo(context.packageName, flags) else manager.getPackageArchiveInfo(path, flags)
        } catch (_: PackageManager.NameNotFoundException) {
            null
        } catch (_: RuntimeException) {
            null
        }
    }

    @Suppress("DEPRECATION")
    private fun number(info: PackageInfo): Long =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.longVersionCode else info.versionCode.toLong()

    /**
     * What is wrong with a fetched file, or nothing. It must be this app, the
     * version that was offered, and signed like the copy that is installed. The
     * phone checks the signature again when it installs; where this version of
     * Android cannot read it from a file, that check alone decides.
     */
    fun problem(context: Context, file: File, offer: UpdateRules.Offer): String? {
        val fetched = describe(context, file.path) ?: return NOT_OURS
        val installed = describe(context, null) ?: return NOT_OURS
        val expected = UpdateRules.version(offer.version)?.let { UpdateRules.code(it).toLong() }
        if (fetched.packageName != context.packageName || number(fetched) != expected || number(fetched) <= number(installed)) {
            return NOT_OURS
        }
        val theirs = signers(fetched)
        val ours = signers(installed)
        if (theirs != null && ours != null && theirs != ours) return NOT_OURS
        return null
    }

    /** Opens the phone's own install screen for `file`. */
    fun install(context: Context, file: File): Boolean = try {
        context.startActivity(
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(FileProvider.getUriForFile(context, AUTHORITY, file), "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: IllegalArgumentException) {
        false
    }
}

/**
 * The new version as the screen shows it. Kept for the whole run of the app,
 * so turning the phone or leaving the screen neither asks again nor loses a
 * fetch that is under way.
 */
object UpdateSession {
    const val FOUND = 0
    const val FETCHING = 1
    const val READY = 2
    private const val AGAIN_AFTER_MS = 6 * 60 * 60 * 1000L

    var offer by mutableStateOf<UpdateRules.Offer?>(null)
        private set
    var stage by mutableIntStateOf(FOUND)
        private set
    var percent by mutableIntStateOf(0)
        private set
    var problem by mutableStateOf("")

    private val main = Handler(Looper.getMainLooper())
    private var file: File? = null
    private var lookedAt = 0L
    private var looking = false
    @Volatile private var cancelled = false

    /**
     * Asks, quietly, whether there is a newer version: when the app is opened,
     * and again when it is opened after having stayed in memory for hours.
     */
    fun look(context: Context) {
        val now = SystemClock.elapsedRealtime()
        if (looking || stage == FETCHING || (lookedAt != 0L && now - lookedAt < AGAIN_AFTER_MS)) return
        looking = true
        Thread {
            val answer = Updates.check()
            val found = answer?.offer
            val ready = found?.let { Updates.fetched(context, it) }
            // Only a read answer of "nothing newer" makes a fetched file useless.
            if (answer != null && found == null) Updates.clear(context)
            main.post {
                looking = false
                if (answer == null) return@post
                lookedAt = now
                if (stage == FETCHING) return@post
                if (found == null) {
                    offer = null
                    return@post
                }
                if (found != offer) problem = ""
                offer = found
                file = ready
                stage = if (ready != null) READY else FOUND
            }
        }.start()
    }

    fun fetch(context: Context) {
        val wanted = offer ?: return
        if (stage == FETCHING) return
        stage = FETCHING
        percent = 0
        problem = ""
        cancelled = false
        Thread {
            var shown = -1
            var fetched: File? = null
            var wrong = ""
            try {
                val got = Updates.download(context, wanted, { cancelled }) { done ->
                    val now = UpdateRules.percent(done, wanted.size)
                    if (now != shown) {
                        shown = now
                        main.post { percent = now }
                    }
                }
                wrong = Updates.problem(context, got, wanted).orEmpty()
                if (wrong.isEmpty()) fetched = got else got.delete()
            } catch (_: Updates.Stopped) {
                // The person changed their mind; nothing to say.
            } catch (_: IOException) {
                wrong = Updates.FAILED
            }
            main.post {
                file = fetched
                problem = wrong
                stage = if (fetched != null) READY else FOUND
            }
        }.start()
    }

    fun cancel() {
        cancelled = true
    }

    /** Opens the phone's install screen; false when the phone has none to open. */
    fun install(context: Context): Boolean {
        val ready = file?.takeIf { it.isFile }
        if (ready == null) {
            stage = FOUND
            return true
        }
        return Updates.install(context, ready)
    }
}
