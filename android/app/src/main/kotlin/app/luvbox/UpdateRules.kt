package app.luvbox

import java.net.URI
import java.net.URISyntaxException

/**
 * What counts as a newer version of the app and where it may come from.
 *
 * The repository, the file name and the tag form ("v1.2.3") are a contract with
 * every installed copy: a copy looks for its next version by exactly these.
 */
object UpdateRules {
    const val REPOSITORY = "white-critter/LuvBox-Android"
    const val ASSET = "LuvBox.apk"
    const val LATEST = "https://api.github.com/repos/$REPOSITORY/releases/latest"
    const val PAGE = "https://github.com/$REPOSITORY/releases/latest"

    /** An app file outside these sizes is not one this version would fetch. */
    const val SMALLEST = 5L * 1024 * 1024
    const val LARGEST = 400L * 1024 * 1024

    const val NOTE_LINES = 4
    const val NOTE_LENGTH = 90

    data class Asset(val name: String, val url: String, val size: Long, val uploaded: Boolean)

    data class Offer(val version: String, val url: String, val size: Long, val notes: String)

    private val VERSION = Regex("v?(\\d{1,4})\\.(\\d{1,2})\\.(\\d{1,2})")

    fun version(text: String?): List<Int>? =
        text?.let { VERSION.matchEntire(it) }?.groupValues?.drop(1)?.map { it.toInt() }

    /** The number Android itself compares when one version replaces another. */
    fun code(version: List<Int>): Int = version[0] * 10000 + version[1] * 100 + version[2]

    /** Releases are read from GitHub and nowhere else, also after a redirect. */
    fun allowed(url: String): Boolean {
        val address = try {
            URI(url)
        } catch (_: URISyntaxException) {
            return false
        }
        if (address.scheme != "https" || address.userInfo != null || address.port != -1) return false
        val host = address.host?.lowercase() ?: return false
        return host == "api.github.com" || host == "github.com" || host.endsWith(".githubusercontent.com")
    }

    /** The newest release as something to offer, or nothing when it is not newer or not usable. */
    fun offer(
        tag: String?, draft: Boolean, prerelease: Boolean, assets: List<Asset>, body: String?, installed: String,
    ): Offer? {
        val current = version(installed) ?: return null
        val found = version(tag) ?: return null
        if (draft || prerelease || code(found) <= code(current)) return null
        val app = assets.firstOrNull { it.name == ASSET } ?: return null
        if (!app.uploaded || app.size !in SMALLEST..LARGEST || !allowed(app.url)) return null
        return Offer(found.joinToString("."), app.url, app.size, summary(body))
    }

    /** The release's own list of changes as a few plain lines. */
    fun summary(body: String?): String {
        val lines = body?.lines() ?: return ""
        val heading = lines.indexOfFirst { it.trimStart().startsWith("#") && "변경" in it }
        val section = if (heading < 0) lines else {
            lines.drop(heading + 1).takeWhile { !it.trimStart().startsWith("#") }
        }
        // Top-level items only: nested detail does not fit a notice.
        var items = section.mapNotNull { Regex("[-*+]\\s+(.+)").matchEntire(it)?.groupValues?.get(1) }
        if (items.isEmpty()) {
            items = section.takeWhile { !it.trimStart().startsWith("```") }
                .filter { it.isNotBlank() && !it.trimStart().startsWith("#") }
                .map { it.trim() }.take(3)
        }
        return items.asSequence()
            .map { it.replace(Regex("\\[([^\\]]*)]\\([^)]*\\)"), "$1").replace(Regex("[*_`]+"), "").trim() }
            .filter { it.isNotEmpty() }
            .map { if (it.length > NOTE_LENGTH) it.take(NOTE_LENGTH - 1).trimEnd() + "…" else it }
            .take(NOTE_LINES)
            .joinToString("\n") { "· $it" }
    }

    fun percent(done: Long, total: Long): Int =
        if (total <= 0) 0 else (done * 100 / total).coerceIn(0, 100).toInt()
}
