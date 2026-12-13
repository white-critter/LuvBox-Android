package app.luvbox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateRulesTest {
    private val apk = UpdateRules.Asset(
        "LuvBox.apk", "https://github.com/white-critter/LuvBox-Android/releases/download/v1.0.1/LuvBox.apk",
        60L * 1024 * 1024, true
    )

    private fun offer(
        tag: String? = "v1.0.1", draft: Boolean = false, prerelease: Boolean = false,
        assets: List<UpdateRules.Asset> = listOf(apk), body: String? = "", installed: String = "1.0.0",
    ) = UpdateRules.offer(tag, draft, prerelease, assets, body, installed)

    @Test
    fun versionsAreThreeNumbers() {
        assertEquals(listOf(1, 2, 3), UpdateRules.version("v1.2.3"))
        assertEquals(listOf(1, 2, 3), UpdateRules.version("1.2.3"))
        assertEquals(listOf(10, 0, 99), UpdateRules.version("10.0.99"))
        for (bad in listOf(null, "", "1.2", "1.2.3.4", "v1.2.x", "1.2.3-beta", "android-v1.2.3", " 1.2.3", "1.100.0", "1.0.100", "-1.0.0")) {
            assertNull(bad, UpdateRules.version(bad))
        }
    }

    @Test
    fun theNumberAndroidComparesGrowsWithTheVersion() {
        assertEquals(10000, UpdateRules.code(listOf(1, 0, 0)))
        assertEquals(10203, UpdateRules.code(listOf(1, 2, 3)))
        assertTrue(UpdateRules.code(listOf(1, 1, 0)) > UpdateRules.code(listOf(1, 0, 99)))
        assertTrue(UpdateRules.code(listOf(2, 0, 0)) > UpdateRules.code(listOf(1, 99, 99)))
    }

    @Test
    fun thisBuildsNumberFollowsItsVersion() {
        val version = UpdateRules.version(BuildConfig.VERSION_NAME)
        assertEquals(UpdateRules.code(version!!), BuildConfig.VERSION_CODE)
    }

    @Test
    fun aNewerReleaseWithTheAppIsOffered() {
        val found = offer(body = "소개\n\n### 주요 변경 사항\n- 첫째\n- 둘째\n\n### 받는 법\n- 받기")
        assertEquals("1.0.1", found?.version)
        assertEquals(apk.url, found?.url)
        assertEquals(apk.size, found?.size)
        assertEquals("· 첫째\n· 둘째", found?.notes)
    }

    @Test
    fun theSameOrAnOlderReleaseIsNotOffered() {
        assertNull(offer(tag = "v1.0.0"))
        assertNull(offer(tag = "v0.9.9"))
        assertNull(offer(tag = "v1.0.1", installed = "1.1.0"))
    }

    @Test
    fun anUnfinishedOrOddReleaseIsNotOffered() {
        assertNull(offer(draft = true))
        assertNull(offer(prerelease = true))
        assertNull(offer(tag = "latest"))
        assertNull(offer(tag = null))
        assertNull(offer(installed = "dev"))
    }

    @Test
    fun aReleaseWithoutAUsableAppFileIsNotOffered() {
        assertNull(offer(assets = emptyList()))
        assertNull(offer(assets = listOf(apk.copy(name = "LuvBox.exe"))))
        assertNull(offer(assets = listOf(apk.copy(uploaded = false))))
        assertNull(offer(assets = listOf(apk.copy(size = 1000))))
        assertNull(offer(assets = listOf(apk.copy(size = 2L * 1024 * 1024 * 1024))))
        assertNull(offer(assets = listOf(apk.copy(url = "http://github.com/x/LuvBox.apk"))))
        assertNull(offer(assets = listOf(apk.copy(url = "https://example.com/LuvBox.apk"))))
    }

    @Test
    fun onlyGitHubIsAsked() {
        assertTrue(UpdateRules.allowed("https://api.github.com/repos/a/b/releases/latest"))
        assertTrue(UpdateRules.allowed("https://github.com/a/b/releases/download/v1/LuvBox.apk"))
        assertTrue(UpdateRules.allowed("https://release-assets.githubusercontent.com/x?y=1"))
        // The shape GitHub really redirects a release file to (read 2026-12-13, values replaced).
        assertTrue(
            UpdateRules.allowed(
                "https://release-assets.githubusercontent.com/github-production-release-asset/1404691945/" +
                    "dc1f1a28-3c4c-4b68-bbe9-3910b7d33adf?sp=r&sv=2018-11-09&sr=b&spr=https&se=2026-12-13T08%3A30%3A00Z" +
                    "&rscd=attachment%3B+filename%3DLuvBox.apk&rsct=application%2Foctet-stream&skoid=0000-11" +
                    "&sig=abc%2Bdef%2F123%3D&jwt=aaa.bbb_ccc-ddd.eee&response-content-disposition=attachment%3B%20filename%3DLuvBox.apk"
            )
        )
        assertFalse(UpdateRules.allowed("http://github.com/a"))
        assertFalse(UpdateRules.allowed("https://github.com.example.com/a"))
        assertFalse(UpdateRules.allowed("https://examplegithubusercontent.com/a"))
        assertFalse(UpdateRules.allowed("https://user@example.com@github.com/a"))
        assertFalse(UpdateRules.allowed("https://github.com:8443/a"))
        assertFalse(UpdateRules.allowed("file:///sdcard/LuvBox.apk"))
        assertFalse(UpdateRules.allowed("not a url"))
    }

    @Test
    fun theNoticeShowsTheListOfChangesOnly() {
        val body = "LuvBox 안드로이드 1.0.1\n\n### 주요 변경 사항\n" +
            "- **굵게** 쓴 [연결](https://example.com) 줄\n  - 안쪽 줄\n* 둘째\n+ 셋째\n- 넷째\n- 다섯째\n\n### 받는 법\n- 여기는 아님"
        assertEquals("· 굵게 쓴 연결 줄\n· 둘째\n· 셋째\n· 넷째", UpdateRules.summary(body))
    }

    @Test
    fun aNoticeWithoutAListFallsBackToItsFirstLines() {
        assertEquals("· 한 줄\n· 두 줄\n· 세 줄", UpdateRules.summary("한 줄\n\n두 줄\n세 줄\n네 줄"))
        assertEquals("", UpdateRules.summary(null))
        assertEquals("", UpdateRules.summary("   \n"))
    }

    @Test
    fun aLongLineIsCut() {
        val line = UpdateRules.summary("### 변경\n- " + "가".repeat(300)).removePrefix("· ")
        assertEquals(UpdateRules.NOTE_LENGTH, line.length)
        assertTrue(line.endsWith("…"))
    }

    @Test
    fun progressIsAShareOfTheWhole() {
        assertEquals(0, UpdateRules.percent(0, 100))
        assertEquals(37, UpdateRules.percent(37, 100))
        assertEquals(100, UpdateRules.percent(150, 100))
        assertEquals(0, UpdateRules.percent(10, 0))
    }
}
