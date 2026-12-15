package app.luvbox

/**
 * The save folder: where the app's folder chooser opens, what it lists and what it lets be
 * chosen, and how a folder is named on the screen. ``tops`` are the tops of the phone's
 * storage and of its cards, the phone's own first.
 */
object FolderRules {
    const val NOT_CONNECTED = "저장 폴더가 있는 저장 장치가 연결되어 있지 않습니다. " +
        "SD 카드를 확인하거나 ‘설정’ 탭 ‘저장 위치’의 ‘폴더 선택’으로 다른 폴더를 골라 주세요."

    /**
     * The storages the chooser offers, the phone's own first: the tops of the app's own folders,
     * one on each storage (null for a card that is not there now). Before Android 11 (``sdk`` 30)
     * an app may only read a card outside its own folder, so no card is offered there.
     */
    fun tops(primary: String, appFolders: List<String?>, sdk: Int): List<String> {
        if (sdk < 30) return listOf(primary)
        val cards = appFolders.filterNotNull()
            .map { it.substringBefore("/Android/data/", "") }
            .filter { it.isNotEmpty() && it != primary }
        return (listOf(primary) + cards).distinct()
    }

    /** Names pictures, videos and files still being written end with: no folder is looked for there. */
    private val fileEnds = setOf(
        "jpg", "jpeg", "png", "webp", "gif", "heic", "heif", "avif", "dng",
        "mp4", "mov", "webm", "mkv", "3gp", "m4v", "part", "tmp"
    )

    /** False for a name only a picture or a video has, so a folder of thousands opens without asking about each. */
    fun mayBeFolder(name: String): Boolean = name.substringAfterLast('.', "").lowercase() !in fileEnds

    /** Where the folder chooser opens: the save folder, or what is left of it on its own storage. */
    fun start(current: String, tops: List<String>, isFolder: (String) -> Boolean): String {
        val top = tops.firstOrNull { current == it || current.startsWith("$it/") } ?: return tops.first()
        var place = current
        while (place != top && !isFolder(place)) place = place.substringBeforeLast('/')
        return place
    }

    /** One folder up; null at the top of a storage. */
    fun parent(path: String, tops: List<String>): String? = if (path in tops) null else path.substringBeforeLast('/')

    /** The folders the chooser lists: no hidden ones, and not the phone's own folder at a storage's top. */
    fun shown(names: List<String>, atTop: Boolean): List<String> = names
        .filter { !it.startsWith(".") && !(atTop && it.equals("Android", ignoreCase = true)) }
        .sortedWith(String.CASE_INSENSITIVE_ORDER)

    /** The top of a storage is no save folder: the files would lie among the phone's own folders. */
    fun canUse(path: String, tops: List<String>): Boolean = path !in tops

    /** What is wrong with the name for a new folder, or null. Spaces around the name are left out. */
    fun nameProblem(input: String, existing: Collection<String>): String? {
        val name = input.trim()
        return when {
            name.isEmpty() -> "폴더 이름을 적어 주세요."
            // A dot first hides the folder; the rest cannot be in a name on a card. A storage takes
            // a name of 255 bytes, which is 85 Korean letters.
            name.startsWith(".") || name.length > 100 || name.toByteArray(Charsets.UTF_8).size > 255 ||
                name.any { it < ' ' || it in "\\/:*?\"<>|" } ->
                "이 이름으로는 폴더를 만들 수 없습니다."
            existing.any { it.equals(name, ignoreCase = true) } -> "같은 이름의 폴더가 이미 있습니다."
            else -> null
        }
    }

    /** The folder as shown on the screen. */
    fun label(path: String, primary: String): String {
        if (path == primary) return "내장 저장공간"
        if (path.startsWith("$primary/")) return "내장 저장공간" + path.substring(primary.length)
        val card = Regex("^/storage/[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}(/.*)?$").find(path)
        if (card != null) return "SD 카드" + (card.groupValues[1])
        return path
    }

    /** A line kept from when the folder button was on the save tab, pointing at where the buttons are today. */
    fun current(text: String): String = text
        .replace("‘저장’ 탭 ‘저장 위치’의 ‘폴더 선택’", "‘설정’ 탭 ‘저장 위치’의 ‘폴더 선택’")
        .replace("폴더를 지웠다면 ‘폴더 다시 만들기’를", "폴더를 지웠다면 ‘저장’ 탭의 ‘폴더 다시 만들기’를")

    /** ``state`` is what the phone says of the storage the folder is on; null when a save can go there. */
    fun problem(state: String): String? = if (state == "mounted") null else NOT_CONNECTED

    /** The last save's line or a share's says the folder is gone: those lines point at ‘폴더 다시 만들기’. */
    fun asksToRemake(saveLine: String, shareLine: String): Boolean =
        saveLine.startsWith(MISSING_FOLDER) || shareLine.startsWith(MISSING_FOLDER)

    private const val MISSING_FOLDER = "저장 폴더를 찾을 수 없습니다"
}
