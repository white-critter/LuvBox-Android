package app.luvbox

import java.time.Duration
import java.time.LocalTime
import java.time.ZonedDateTime

/** The rules of the daily save, kept free of the phone's own services so they can be tested. */
object ScheduleRules {
    /** A run whose conditions are not met looks again this often, this many times. */
    const val RETRY_MINUTES = 60
    const val RETRIES = 6

    enum class Step { RUN, LATER, SKIP }

    private fun time(minuteOfDay: Int): LocalTime {
        val minute = minuteOfDay.coerceIn(0, 24 * 60 - 1)
        return LocalTime.of(minute / 60, minute % 60)
    }

    /** The first chosen time strictly after ``now``. */
    fun nextRun(now: ZonedDateTime, minuteOfDay: Int): ZonedDateTime {
        val chosen = time(minuteOfDay)
        // A clock time that a change of clocks skips is moved on by the calendar, never lost.
        val today = ZonedDateTime.of(now.toLocalDate(), chosen, now.zone)
        return if (today.isAfter(now)) today else ZonedDateTime.of(now.toLocalDate().plusDays(1), chosen, now.zone)
    }

    /** When the alarm is set for, and how often this day's run has waited so far. */
    data class Plan(val at: ZonedDateTime, val attempt: Int)

    /**
     * After the phone restarted, the app was updated or stopped, or (``clockChanged``) its clock
     * or zone moved. A run still ahead is kept; one missed within the retry window happens in a
     * minute; an older one waits for its day and starts counting again. A moved clock works the
     * chosen time out afresh unless the day is in the middle of waiting.
     */
    fun afterRestart(
        now: ZonedDateTime, planned: ZonedDateTime?, attempt: Int, minuteOfDay: Int, clockChanged: Boolean
    ): Plan {
        val fresh = Plan(nextRun(now, minuteOfDay), 0)
        if (planned == null || (clockChanged && attempt == 0)) return fresh
        if (planned.isAfter(now)) return Plan(planned, attempt)
        val window = Duration.ofMinutes((RETRY_MINUTES * RETRIES).toLong())
        return if (Duration.between(planned, now) <= window) Plan(now.plusMinutes(1), attempt) else fresh
    }

    /**
     * After the person changed the schedule. In the middle of a wait a changed condition is
     * looked at again in a minute; a changed time, or a change on a day that is not waiting,
     * starts from the chosen time.
     */
    fun afterChange(
        now: ZonedDateTime, planned: ZonedDateTime?, attempt: Int, minuteOfDay: Int, timeChanged: Boolean
    ): Plan = if (attempt > 0 && !timeChanged && planned != null) {
        Plan(now.plusMinutes(1), attempt)
    } else {
        Plan(nextRun(now, minuteOfDay), 0)
    }

    /** A save that was started and never reported back, once its process has had time to appear. */
    fun lost(started: Boolean, engineAlive: Boolean, sinceMillis: Long): Boolean =
        started && !engineAlive && sinceMillis > 60_000

    /** The conditions the person asked for that do not hold now. */
    fun blockers(needCharging: Boolean, needWifi: Boolean, charging: Boolean, wifi: Boolean): List<String> =
        listOfNotNull(
            "충전 중이 아님".takeIf { needCharging && !charging },
            "와이파이가 아님".takeIf { needWifi && !wifi }
        )

    /**
     * Whether a save that may only use Wi-Fi has to stop on this network. A VPN app with nothing
     * beneath it sends nothing: that is the phone without any network, which the save waits out.
     */
    fun leftWifi(wifi: Boolean, mobile: Boolean, vpn: Boolean): Boolean = !wifi && (mobile || !vpn)

    /** What a run does on its ``attempt``-th look (0 is the chosen time itself). */
    fun step(attempt: Int, blockers: List<String>): Step = when {
        blockers.isEmpty() -> Step.RUN
        attempt < RETRIES -> Step.LATER
        else -> Step.SKIP
    }

    fun waitingText(blockers: List<String>): String = blockers.joinToString(" · ") + ". 1시간 뒤에 다시 확인합니다."

    fun skippedText(blockers: List<String>): String = blockers.joinToString(" · ") + ". 오늘은 건너뛰었습니다."

    /**
     * A save that failed, or whose login X no longer accepts, needs the person's eye. A stopped
     * one (by the person, or by the phone's time limit) does not: the next run goes on from there.
     */
    fun problem(status: String, auth: String): Boolean =
        auth == "reconnect_required" || (status != "finished" && status != "stopped")

    /** One line for the last result. ``failed`` stands in when a failed save left no message. */
    fun resultText(status: String, auth: String, saved: Int, skipped: Int, message: String, failed: String): String {
        val counts = "저장 ${saved}개 · 건너뜀 ${skipped}개"
        return when {
            problem(status, auth) -> message.ifEmpty { failed }
            status == "stopped" -> message.ifEmpty { "중단했습니다." } + " " + counts
            else -> counts
        }
    }

    /** ``policy``: "always", "problems", or "new" (new files or a problem; also any unknown value). */
    fun notifies(policy: String, problem: Boolean, saved: Int): Boolean = when (policy) {
        "always" -> true
        "problems" -> problem
        else -> problem || saved > 0
    }

    /**
     * A day that was left out (the conditions never held, or another save was running) is no
     * problem and brought no files; it is told only to someone who asked to be told every time.
     */
    fun notifiesSkipped(policy: String): Boolean = policy == "always"

    fun moment(at: ZonedDateTime): String =
        "${at.monthValue}월 ${at.dayOfMonth}일 " + clock(at.hour * 60 + at.minute)

    /** The daily save in a word or two, for the save screen. */
    fun summary(on: Boolean, minuteOfDay: Int): String = if (on) "매일 " + clock(minuteOfDay) else "꺼짐"

    /** The conditions the person asked for, in one line; empty when there are none. */
    fun conditions(needCharging: Boolean, needWifi: Boolean): String =
        listOfNotNull("충전 중일 때만".takeIf { needCharging }, "와이파이일 때만".takeIf { needWifi }).joinToString(" · ")

    fun clock(minuteOfDay: Int): String {
        val chosen = time(minuteOfDay)
        val hour = if (chosen.hour % 12 == 0) 12 else chosen.hour % 12
        return (if (chosen.hour < 12) "오전 " else "오후 ") + hour + ":" + "%02d".format(chosen.minute)
    }
}
