package app.luvbox

/** ‘기록 내보내기’ and ‘기록 가져오기’: the words the screen and the engine service share. */
object ShareRules {
    const val EXPORT = "export"
    const val IMPORT = "import"
    /** Records are kept per account: before a login there are none to send or to merge into. */
    const val BEFORE_LOGIN = "기록은 로그인한 뒤에 주고받을 수 있습니다."

    fun working(kind: String): String = if (kind == IMPORT) "기록을 가져오는 중입니다." else "기록을 내보내는 중입니다."

    /** The engine's entry point for ``kind``; anything but an import only writes a file. */
    fun call(kind: String): String = if (kind == IMPORT) "import_records" else "export_records"

    fun saveWaits(kind: String): String = "${working(kind)} 끝나면 저장할 수 있습니다."
}
