package app.luvbox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class ScheduleRulesTest {
    private val seoul = ZoneId.of("Asia/Seoul")
    private fun at(day: Int, hour: Int, minute: Int): ZonedDateTime =
        ZonedDateTime.of(2026, 12, day, hour, minute, 0, 0, seoul)

    @Test
    fun theNextRunIsTodayWhenTheTimeIsStillAhead() {
        assertEquals(at(13, 3, 0), ScheduleRules.nextRun(at(13, 1, 30), 3 * 60))
    }

    @Test
    fun theNextRunIsTomorrowOnceTheTimeHasPassedOrIsNow() {
        assertEquals(at(14, 3, 0), ScheduleRules.nextRun(at(13, 3, 0), 3 * 60))
        assertEquals(at(14, 3, 0), ScheduleRules.nextRun(at(13, 22, 10), 3 * 60))
    }

    @Test
    fun aTimeOutsideTheDayIsBroughtIntoIt() {
        assertEquals(at(13, 23, 59), ScheduleRules.nextRun(at(13, 1, 0), 99999))
        assertEquals(at(14, 0, 0), ScheduleRules.nextRun(at(13, 1, 0), -5))
    }

    @Test
    fun aDayWhenClocksMoveStillRunsAtTheChosenTime() {
        val newYork = ZoneId.of("America/New_York")
        val before = ZonedDateTime.of(2026, 3, 7, 12, 0, 0, 0, newYork)
        // 02:30 does not exist on 8 March there; the run is not lost.
        val next = ScheduleRules.nextRun(ZonedDateTime.of(2026, 3, 7, 23, 0, 0, 0, newYork), 2 * 60 + 30)
        assertEquals(ZonedDateTime.of(2026, 3, 8, 3, 30, 0, 0, newYork), next)
        assertTrue(next.isAfter(before))
        assertEquals(ZonedDateTime.of(2026, 3, 8, 4, 0, 0, 0, newYork), ScheduleRules.nextRun(next, 4 * 60))
    }

    @Test
    fun nothingStandsInTheWayWhenNoConditionIsAsked() {
        assertEquals(emptyList<String>(), ScheduleRules.blockers(false, false, charging = false, wifi = false))
    }

    @Test
    fun eachConditionThatIsNotMetIsNamed() {
        assertEquals(listOf("충전 중이 아님"), ScheduleRules.blockers(true, false, charging = false, wifi = false))
        assertEquals(listOf("와이파이가 아님"), ScheduleRules.blockers(true, true, charging = true, wifi = false))
        assertEquals(
            listOf("충전 중이 아님", "와이파이가 아님"), ScheduleRules.blockers(true, true, charging = false, wifi = false)
        )
        assertEquals(emptyList<String>(), ScheduleRules.blockers(true, true, charging = true, wifi = true))
    }

    @Test
    fun aSaveForWifiOnlyStopsOnceThePhoneGoesOutAnotherWay() {
        assertEquals(false, ScheduleRules.leftWifi(wifi = true, mobile = false, vpn = false))
        assertEquals(true, ScheduleRules.leftWifi(wifi = false, mobile = true, vpn = false))
        // Through a VPN app the phone names what lies beneath it.
        assertEquals(false, ScheduleRules.leftWifi(wifi = true, mobile = false, vpn = true))
        assertEquals(true, ScheduleRules.leftWifi(wifi = false, mobile = true, vpn = true))
        assertEquals(false, ScheduleRules.leftWifi(wifi = false, mobile = false, vpn = true))
        // A cable, say: not the Wi-Fi that was asked for.
        assertEquals(true, ScheduleRules.leftWifi(wifi = false, mobile = false, vpn = false))
    }

    @Test
    fun aRunWithNothingInTheWayStarts() {
        assertEquals(ScheduleRules.Step.RUN, ScheduleRules.step(0, emptyList()))
        assertEquals(ScheduleRules.Step.RUN, ScheduleRules.step(ScheduleRules.RETRIES, emptyList()))
    }

    @Test
    fun aBlockedRunLooksAgainEveryHourSixTimesThenGivesUpForTheDay() {
        val blocked = listOf("충전 중이 아님")
        for (attempt in 0 until 6) assertEquals(ScheduleRules.Step.LATER, ScheduleRules.step(attempt, blocked))
        assertEquals(ScheduleRules.Step.SKIP, ScheduleRules.step(6, blocked))
        assertEquals(60, ScheduleRules.RETRY_MINUTES)
    }

    @Test
    fun theReasonIsWrittenForWaitingAndForGivingUp() {
        assertEquals(
            "충전 중이 아님 · 와이파이가 아님. 1시간 뒤에 다시 확인합니다.",
            ScheduleRules.waitingText(listOf("충전 중이 아님", "와이파이가 아님"))
        )
        assertEquals("와이파이가 아님. 오늘은 건너뛰었습니다.", ScheduleRules.skippedText(listOf("와이파이가 아님")))
    }

    private fun plan(day: Int, hour: Int, minute: Int, attempt: Int) = ScheduleRules.Plan(at(day, hour, minute), attempt)

    @Test
    fun afterARestartARunStillAheadIsKeptWithItsWaits() {
        assertEquals(plan(13, 10, 0, 0), ScheduleRules.afterRestart(at(13, 9, 0), at(13, 10, 0), 0, 3 * 60, false))
        assertEquals(plan(13, 10, 0, 4), ScheduleRules.afterRestart(at(13, 9, 0), at(13, 10, 0), 4, 3 * 60, false))
    }

    @Test
    fun afterARestartARunMissedWithinSixHoursHappensInAMinute() {
        assertEquals(plan(13, 9, 1, 0), ScheduleRules.afterRestart(at(13, 9, 0), at(13, 4, 0), 0, 3 * 60, false))
        assertEquals(plan(13, 9, 1, 2), ScheduleRules.afterRestart(at(13, 9, 0), at(13, 3, 0), 2, 3 * 60, false))
    }

    @Test
    fun afterARestartAnOlderRunWaitsForTheNextDayAndStartsCountingAgain() {
        assertEquals(plan(14, 3, 0, 0), ScheduleRules.afterRestart(at(13, 9, 1), at(13, 3, 0), 4, 3 * 60, false))
        assertEquals(plan(14, 3, 0, 0), ScheduleRules.afterRestart(at(13, 9, 0), at(12, 3, 0), 4, 3 * 60, false))
        assertEquals(plan(14, 3, 0, 0), ScheduleRules.afterRestart(at(13, 9, 0), null, 3, 3 * 60, false))
    }

    @Test
    fun aChangedClockWorksTheTimeOutAgainUnlessTheDayIsWaiting() {
        assertEquals(plan(14, 3, 0, 0), ScheduleRules.afterRestart(at(13, 9, 0), at(13, 10, 0), 0, 3 * 60, true))
        assertEquals(plan(13, 10, 0, 2), ScheduleRules.afterRestart(at(13, 9, 0), at(13, 10, 0), 2, 3 * 60, true))
    }

    @Test
    fun aChangedConditionDuringAWaitLooksAgainInAMinute() {
        assertEquals(plan(13, 8, 11, 3), ScheduleRules.afterChange(at(13, 8, 10), at(13, 9, 0), 3, 3 * 60, timeChanged = false))
    }

    @Test
    fun aChangedTimeOrAChangeOutsideAWaitStartsFromTheChosenTime() {
        assertEquals(plan(13, 12, 0, 0), ScheduleRules.afterChange(at(13, 8, 10), at(13, 9, 0), 3, 12 * 60, timeChanged = true))
        assertEquals(plan(14, 3, 0, 0), ScheduleRules.afterChange(at(13, 8, 10), at(14, 3, 0), 0, 3 * 60, timeChanged = false))
        assertEquals(plan(14, 3, 0, 0), ScheduleRules.afterChange(at(13, 8, 10), null, 2, 3 * 60, timeChanged = false))
    }

    @Test
    fun theFirstAndLastMinuteOfTheDayWork() {
        assertEquals(at(14, 0, 0), ScheduleRules.nextRun(at(13, 23, 59), 0))
        assertEquals(at(13, 23, 59), ScheduleRules.nextRun(at(13, 23, 58), 23 * 60 + 59))
        assertEquals(at(14, 23, 59), ScheduleRules.nextRun(at(13, 23, 59), 23 * 60 + 59))
    }

    @Test
    fun aSaveThatNeverReportedBackIsNoticedOnlyAfterAWhile() {
        assertFalse(ScheduleRules.lost(started = true, engineAlive = false, sinceMillis = 30_000))
        assertTrue(ScheduleRules.lost(started = true, engineAlive = false, sinceMillis = 120_000))
        assertFalse(ScheduleRules.lost(started = true, engineAlive = true, sinceMillis = 120_000))
        assertFalse(ScheduleRules.lost(started = false, engineAlive = false, sinceMillis = 120_000))
    }

    @Test
    fun theChosenNoticeDecidesWhenAResultIsShown() {
        fun shown(policy: String, problem: Boolean, saved: Int) = ScheduleRules.notifies(policy, problem, saved)
        assertTrue(shown("always", false, 0))
        assertTrue(shown("new", false, 2))
        assertFalse(shown("new", false, 0))
        assertTrue(shown("new", true, 0))
        assertFalse(shown("problems", false, 9))
        assertTrue(shown("problems", true, 0))
        // An unknown choice behaves as the default.
        assertFalse(shown("", false, 0))
        assertTrue(shown("", false, 1))
    }

    @Test
    fun aDayThatWasLeftOutIsToldOnlyToSomeoneWhoAskedToBeToldEveryTime() {
        assertTrue(ScheduleRules.notifiesSkipped("always"))
        assertFalse(ScheduleRules.notifiesSkipped("new"))
        assertFalse(ScheduleRules.notifiesSkipped("problems"))
        // An unknown choice behaves as the default.
        assertFalse(ScheduleRules.notifiesSkipped(""))
    }

    @Test
    fun aResultIsAProblemWhenTheSaveFailedOrTheLoginIsNoLongerAccepted() {
        assertFalse(ScheduleRules.problem("finished", ""))
        assertTrue(ScheduleRules.problem("finished", "reconnect_required"))
        assertTrue(ScheduleRules.problem("error", ""))
        assertTrue(ScheduleRules.problem("", ""))
        // Stopped by the person or by the phone's time limit: the next run goes on from there.
        assertFalse(ScheduleRules.problem("stopped", ""))
        assertTrue(ScheduleRules.problem("stopped", "reconnect_required"))
    }

    @Test
    fun theResultSaysWhatWasSavedOrWhatWentWrong() {
        assertEquals("저장 3개 · 건너뜀 20개", ScheduleRules.resultText("finished", "", 3, 20, "확인했습니다.", "실패"))
        assertEquals(
            "저장을 중단했습니다. 저장 3개 · 건너뜀 20개",
            ScheduleRules.resultText("stopped", "", 3, 20, "저장을 중단했습니다.", "실패")
        )
        assertEquals(
            Schedule.WIFI_LOST + " 저장 3개 · 건너뜀 20개",
            ScheduleRules.resultText("stopped", "", 3, 20, Schedule.WIFI_LOST, "실패")
        )
        assertEquals("중단했습니다. 저장 0개 · 건너뜀 0개", ScheduleRules.resultText("stopped", "", 0, 0, "", "실패"))
        assertEquals("다시 로그인해 주세요.", ScheduleRules.resultText("error", "reconnect_required", 0, 0, "다시 로그인해 주세요.", "실패"))
        assertEquals("실패", ScheduleRules.resultText("error", "", 1, 2, "", "실패"))
    }

    @Test
    fun aMomentIsShownWithItsDay() {
        assertEquals("12월 14일 오전 3:00", ScheduleRules.moment(at(14, 3, 0)))
        assertEquals("12월 3일 오후 9:07", ScheduleRules.moment(at(3, 21, 7)))
    }

    @Test
    fun theTimeIsShownAsTheDayAndClock() {
        assertEquals("오전 3:05", ScheduleRules.clock(3 * 60 + 5))
        assertEquals("오후 12:00", ScheduleRules.clock(12 * 60))
        assertEquals("오전 12:30", ScheduleRules.clock(30))
        assertEquals("오후 11:59", ScheduleRules.clock(23 * 60 + 59))
    }

    @Test
    fun theSaveScreenSaysInAWordWhetherTheDailySaveIsOn() {
        assertEquals("꺼짐", ScheduleRules.summary(false, 3 * 60))
        assertEquals("매일 오전 3:00", ScheduleRules.summary(true, 3 * 60))
        assertEquals("매일 오후 9:07", ScheduleRules.summary(true, 21 * 60 + 7))
    }

    @Test
    fun theConditionsAskedForAreNamedInOneLine() {
        assertEquals("", ScheduleRules.conditions(false, false))
        assertEquals("충전 중일 때만", ScheduleRules.conditions(true, false))
        assertEquals("와이파이일 때만", ScheduleRules.conditions(false, true))
        assertEquals("충전 중일 때만 · 와이파이일 때만", ScheduleRules.conditions(true, true))
    }
}
