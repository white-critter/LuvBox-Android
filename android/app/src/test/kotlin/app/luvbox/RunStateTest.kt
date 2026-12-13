package app.luvbox

import org.junit.Assert.assertEquals
import org.junit.Test

class RunStateTest {
    @Test
    fun aNewLoginTakesTheExpiredNoteOffTheLastSave() {
        val last = RunState(
            false, 0, 3, "error", "X 로그인이 만료됐습니다. 다시 로그인해 주세요.",
            auth = "reconnect_required", repair = true
        )
        // What the save found out about the records is still true.
        assertEquals(RunState(repair = true), last.loginAnswered())
    }

    @Test
    fun aLastSaveThatSaidNothingOfTheLoginStaysAsItWas() {
        val last = RunState(false, 12, 3, "finished", "저장을 마쳤습니다.")
        assertEquals(last, last.loginAnswered())
    }

    @Test
    fun aSaveStillRunningIsLeftAlone() {
        val now = RunState(true, 1, 0, "running", "저장하는 중입니다.")
        assertEquals(now, now.loginAnswered())
    }

    @Test
    fun aSaveMarkedRunningLosesOnlyTheExpiredNote() {
        // Left behind by a save the phone ended: it must not bring the note back after the login.
        val left = RunState(true, 1, 0, "running", "저장하는 중입니다.", auth = "reconnect_required")
        assertEquals(left.copy(auth = ""), left.loginAnswered())
    }
}
