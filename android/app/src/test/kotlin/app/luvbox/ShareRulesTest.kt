package app.luvbox

import org.junit.Assert.assertEquals
import org.junit.Test

class ShareRulesTest {
    @Test
    fun eachButtonSaysWhatItIsDoing() {
        assertEquals("기록을 내보내는 중입니다.", ShareRules.working(ShareRules.EXPORT))
        assertEquals("기록을 가져오는 중입니다.", ShareRules.working(ShareRules.IMPORT))
    }

    @Test
    fun eachButtonAsksTheEngineForItsOwnJob() {
        assertEquals("export_records", ShareRules.call(ShareRules.EXPORT))
        assertEquals("import_records", ShareRules.call(ShareRules.IMPORT))
    }

    @Test
    fun anUnknownKindIsNeverTakenForAnImport() {
        assertEquals("export_records", ShareRules.call(""))
        assertEquals("기록을 내보내는 중입니다.", ShareRules.working("something"))
    }

    @Test
    fun theSaveTabSaysWhyItWaits() {
        assertEquals("기록을 가져오는 중입니다. 끝나면 저장할 수 있습니다.", ShareRules.saveWaits(ShareRules.IMPORT))
        assertEquals("기록을 내보내는 중입니다. 끝나면 저장할 수 있습니다.", ShareRules.saveWaits(ShareRules.EXPORT))
    }
}
