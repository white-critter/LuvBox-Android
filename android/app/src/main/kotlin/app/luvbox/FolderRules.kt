package app.luvbox

/** The save folder: from what the phone's folder picker returns to a place the engine can write to. */
object FolderRules {
    /** The picker's own source for the phone's storage and its cards; nothing else has real folders. */
    const val AUTHORITY = "com.android.externalstorage.documents"
    const val NOT_PICKABLE = "이 위치는 저장 폴더로 쓸 수 없습니다. 내장 저장공간이나 SD 카드의 폴더를 골라 주세요."
    const val NOT_CONNECTED = "저장 폴더가 있는 저장 장치가 연결되어 있지 않습니다. " +
        "SD 카드를 확인하거나 ‘설정’ 탭 ‘저장 위치’의 ‘폴더 선택’으로 다른 폴더를 골라 주세요."

    /**
     * The real place of a picked folder, or null when it has none.
     * ``documentId`` reads "primary:Pictures/Likes" or "1A2B-3C4D:DCIM"; ``volumes`` maps each
     * card's name to where it is mounted.
     */
    fun path(authority: String?, documentId: String?, primary: String, volumes: Map<String, String>): String? {
        if (authority != AUTHORITY || documentId == null) return null
        val split = documentId.indexOf(':')
        if (split <= 0) return null
        val volume = documentId.substring(0, split)
        val inside = documentId.substring(split + 1)
        val root = when (volume) {
            "primary" -> primary
            "home" -> "$primary/Documents"
            else -> volumes.entries.firstOrNull { it.key.equals(volume, ignoreCase = true) }?.value ?: return null
        }
        if (inside.isEmpty()) return root
        val parts = inside.split('/')
        if (parts.any { it.isEmpty() || it == "." || it == ".." }) return null
        return root + "/" + parts.joinToString("/")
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
}
