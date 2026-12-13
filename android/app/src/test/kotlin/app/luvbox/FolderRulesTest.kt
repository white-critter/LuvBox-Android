package app.luvbox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FolderRulesTest {
    private val primary = "/storage/emulated/0"
    private val volumes = mapOf("1A2B-3C4D" to "/storage/1A2B-3C4D")

    private fun path(id: String?, authority: String? = FolderRules.AUTHORITY) =
        FolderRules.path(authority, id, primary, volumes)

    @Test
    fun aFolderOnThePhoneItselfIsNamedByItsRealPlace() {
        assertEquals("/storage/emulated/0/Pictures/Likes", path("primary:Pictures/Likes"))
    }

    @Test
    fun aFolderOnACardIsNamedByTheCardsPlace() {
        assertEquals("/storage/1A2B-3C4D/DCIM/Likes", path("1A2B-3C4D:DCIM/Likes"))
    }

    @Test
    fun theCardIsFoundWhateverTheCaseOfItsName() {
        assertEquals("/storage/1A2B-3C4D/Likes", path("1a2b-3c4d:Likes"))
    }

    @Test
    fun theDocumentsShortcutIsTheDocumentsFolder() {
        assertEquals("/storage/emulated/0/Documents/Likes", path("home:Likes"))
    }

    @Test
    fun theTopOfAStorageCanBeChosen() {
        assertEquals("/storage/emulated/0", path("primary:"))
    }

    @Test
    fun aPlaceThatIsNotAFolderOfThePhoneIsRefused() {
        assertNull(path("primary:Pictures", authority = "com.android.providers.downloads.documents"))
        assertNull(path("raw:/storage/emulated/0/Download/x"))
        assertNull(path("FFFF-0000:Likes"))   // a card this phone does not have
        assertNull(path(null))
        assertNull(path("primary"))
    }

    @Test
    fun aNameThatStepsOutOfItsStorageIsRefused() {
        assertNull(path("primary:Pictures/../../../data"))
        assertNull(path("primary:./Pictures"))
        assertNull(path("primary:Pictures//Likes"))
    }

    @Test
    fun theFolderIsShownTheWayThePersonKnowsIt() {
        assertEquals("내장 저장공간/Pictures/LuvBox", FolderRules.label("/storage/emulated/0/Pictures/LuvBox", primary))
        assertEquals("내장 저장공간", FolderRules.label("/storage/emulated/0", primary))
        assertEquals("SD 카드/DCIM/Likes", FolderRules.label("/storage/1A2B-3C4D/DCIM/Likes", primary))
        assertEquals("/mnt/other/Likes", FolderRules.label("/mnt/other/Likes", primary))
    }

    @Test
    fun aFolderThatOnlyStartsLikeThePhonesStorageIsNotMistakenForIt() {
        assertEquals("/storage/emulated/01/Likes", FolderRules.label("/storage/emulated/01/Likes", primary))
    }

    @Test
    fun aLineKeptFromBeforeTheSettingsTabPointsAtIt() {
        val kept = "폴더를 옮기거나 이름을 바꿨다면 ‘저장’ 탭 ‘저장 위치’의 ‘폴더 선택’으로 새 위치를 골라 주세요. " +
            "폴더를 지웠다면 ‘폴더 다시 만들기’를 눌러 주세요."
        val today = "폴더를 옮기거나 이름을 바꿨다면 ‘설정’ 탭 ‘저장 위치’의 ‘폴더 선택’으로 새 위치를 골라 주세요. " +
            "폴더를 지웠다면 ‘저장’ 탭의 ‘폴더 다시 만들기’를 눌러 주세요."

        assertEquals(today, FolderRules.current(kept))
        // A line already in today's words stays as it is.
        assertEquals(today, FolderRules.current(today))
        assertEquals(FolderRules.NOT_CONNECTED, FolderRules.current(FolderRules.NOT_CONNECTED))
    }

    @Test
    fun onlyAConnectedStorageCanBeSavedTo() {
        assertNull(FolderRules.problem("mounted"))
        assertEquals(FolderRules.NOT_CONNECTED, FolderRules.problem("unknown"))
        assertEquals(FolderRules.NOT_CONNECTED, FolderRules.problem("removed"))
        assertEquals(FolderRules.NOT_CONNECTED, FolderRules.problem("mounted_ro"))
    }
}
