package app.luvbox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FolderRulesTest {
    private val primary = "/storage/emulated/0"
    private val card = "/storage/1A2B-3C4D"
    private val tops = listOf(primary, card)

    @Test
    fun theChooserOpensWhereTheSavesGo() {
        val folders = setOf("$primary/DCIM/Likes", "$primary/DCIM", primary)
        assertEquals("$primary/DCIM/Likes", FolderRules.start("$primary/DCIM/Likes", tops) { it in folders })
    }

    @Test
    fun aFolderThatIsGoneOpensAtItsNearestParent() {
        val folders = setOf("$card/DCIM", card)
        assertEquals("$card/DCIM", FolderRules.start("$card/DCIM/Gone/Deeper", tops) { it in folders })
        // Nothing of it is left: the top of its own storage.
        assertEquals(card, FolderRules.start("$card/Gone", tops) { it == card })
    }

    @Test
    fun aPlaceOutsideTheStoragesOpensAtThePhonesStorage() {
        assertEquals(primary, FolderRules.start("/mnt/other/Likes", tops) { true })
        // A name that only starts like a storage is not inside it.
        assertEquals(primary, FolderRules.start("/storage/emulated/01/Likes", tops) { true })
    }

    @Test
    fun aTopHasNoParent() {
        assertNull(FolderRules.parent(primary, tops))
        assertNull(FolderRules.parent(card, tops))
        assertEquals("$primary/DCIM", FolderRules.parent("$primary/DCIM/Likes", tops))
        assertEquals(primary, FolderRules.parent("$primary/DCIM", tops))
    }

    @Test
    fun hiddenFoldersAndAndroidAtTheTopAreLeftOut() {
        val names = listOf("Pictures", ".thumbnails", "android", "DCIM", "Android", "a folder", ".luvbox")
        assertEquals(listOf("a folder", "DCIM", "Pictures"), FolderRules.shown(names, atTop = true))
        // Below a top, a folder named Android is the person's own.
        assertEquals(
            listOf("a folder", "android", "Android", "DCIM", "Pictures"), FolderRules.shown(names, atTop = false)
        )
    }

    @Test
    fun theTopOfAStorageIsNotASaveFolder() {
        assertFalse(FolderRules.canUse(primary, tops))
        assertFalse(FolderRules.canUse(card, tops))
        assertTrue(FolderRules.canUse("$primary/Pictures", tops))
    }

    @Test
    fun aNewFolderNameIsChecked() {
        val existing = listOf("Pictures", "퍼리")
        assertNull(FolderRules.nameProblem("  Likes ", existing))
        assertNull(FolderRules.nameProblem("좋아요 모음", existing))
        assertNull(FolderRules.nameProblem("x".repeat(100), existing))
        assertEquals("폴더 이름을 적어 주세요.", FolderRules.nameProblem("   ", existing))
        val bad = listOf(
            ".hidden", "..", "a/b", "a\\b", "a:b", "a*b", "a?b", "a\"b", "a<b", "a>b", "a|b", "a\u0007b", "x".repeat(101)
        )
        for (name in bad) {
            assertEquals(name, "이 이름으로는 폴더를 만들 수 없습니다.", FolderRules.nameProblem(name, existing))
        }
        assertEquals("같은 이름의 폴더가 이미 있습니다.", FolderRules.nameProblem("pictures", existing))
        assertEquals("같은 이름의 폴더가 이미 있습니다.", FolderRules.nameProblem(" 퍼리", existing))
    }

    @Test
    fun aLongNameIsMeasuredAsTheStorageCountsIt() {
        // A storage takes a name of 255 bytes: 85 Korean letters, not 100.
        assertNull(FolderRules.nameProblem("가".repeat(85), emptyList()))
        assertEquals("이 이름으로는 폴더를 만들 수 없습니다.", FolderRules.nameProblem("가".repeat(86), emptyList()))
    }

    @Test
    fun theStoragesAreTheTopsOfTheAppsOwnFolders() {
        val own = listOf(
            "$primary/Android/data/app.luvbox/files", null, "$card/Android/data/app.luvbox/files", "/mnt/odd/files"
        )
        assertEquals(listOf(primary, card), FolderRules.tops(primary, own, sdk = 30))
        // The phone's own storage comes first, once, wherever the phone lists it.
        assertEquals(listOf(primary, card), FolderRules.tops(primary, own.reversed(), sdk = 30))
        // Before Android 11 an app may only read a card outside its own folder: no card to choose.
        assertEquals(listOf(primary), FolderRules.tops(primary, own, sdk = 29))
    }

    @Test
    fun aNameOfAPictureOrVideoIsNotLookedAtAsAFolder() {
        val files = listOf("a.jpg", "b.JPEG", "c.png", "d.webp", "e.gif", "f.mp4", "g.mov", "h.heic", "i.mp4.part", "j.tmp")
        for (name in files) assertFalse(name, FolderRules.mayBeFolder(name))
        for (name in listOf("Pictures", "퍼리", "2024.12", "a.b.c", "jpg")) assertTrue(name, FolderRules.mayBeFolder(name))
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

    @Test
    fun aMissingFolderIsOfferedAgainFromASaveOrAShare() {
        val missing = "저장 폴더를 찾을 수 없습니다: 내장 저장공간/Pictures/LuvBox"
        assertTrue(FolderRules.asksToRemake(missing, ""))
        assertTrue(FolderRules.asksToRemake("", missing))
        assertFalse(FolderRules.asksToRemake("저장을 마쳤습니다.", "PC 기록을 합쳤습니다. 새로 알게 된 미디어 3개."))
    }
}
