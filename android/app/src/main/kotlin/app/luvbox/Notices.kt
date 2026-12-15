package app.luvbox

/**
 * The open-source notices as paragraphs. Their lines end where a computer screen would end
 * them; on a phone each such line would wrap in two, so the lines of a paragraph are joined.
 */
object Notices {
    /** A line that starts like this keeps a line of its own: an item of a list, a copyright holder. */
    private val ownLine = Regex("""^([-*•]\s|\d+[.)]\s|\([0-9A-Za-z]+\)\s|Copyright\b)""")

    /** A heading's underline or a row of a table: a line of its own that the next line does not continue. */
    private val wholeLine = Regex("""^[=-]{3,}$|\S {3,}\S""")
    private val blankLine = Regex("""\n\s*\n""")

    fun paragraphs(text: String): List<String> =
        text.replace("\r\n", "\n").split(blankLine).mapNotNull { block ->
            val lines = block.lines().map { it.trim() }.filter { it.isNotEmpty() }
            if (lines.isEmpty()) return@mapNotNull null
            buildString {
                var closed = false
                for (line in lines) {
                    val whole = wholeLine.containsMatchIn(line)
                    if (isNotEmpty()) append(if (closed || whole || ownLine.containsMatchIn(line)) "\n" else " ")
                    append(line)
                    closed = whole
                }
            }
        }
}
