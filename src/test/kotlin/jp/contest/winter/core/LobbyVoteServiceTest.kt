package jp.contest.winter.core

import jp.contest.winter.api.TimePreset
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.UUID

class LobbyVoteServiceTest {
    private val p1 = UUID(0, 1)
    private val p2 = UUID(0, 2)
    private val p3 = UUID(0, 3)

    @Test
    fun `設定投票は最多得票を採用し同票時は先着決定で未投票は既定になる`() {
        val engine = LobbyVoteEngine()
        val eligible = setOf(p1, p2, p3)

        // 未投票は既定プリセット
        val none = engine.resolveWinningSettings(eligible, TimePreset.STANDARD, null, true)
        assertEquals(TimePreset.STANDARD, none.preset)
        assertFalse(none.wasTieBreak)

        // 同票（p1 -> QUICK, p2 -> LONG）は先着の QUICK が勝つ
        assertTrue(engine.votePreset(p1, TimePreset.QUICK, eligible))
        assertTrue(engine.votePreset(p2, TimePreset.LONG, eligible))
        val tie = engine.resolveWinningSettings(eligible, TimePreset.STANDARD, null, false)
        assertEquals(TimePreset.QUICK, tie.preset)
        assertTrue(tie.wasTieBreak)
        assertEquals(1, tie.votes)

        // p3 -> LONG で単独最多
        assertTrue(engine.votePreset(p3, TimePreset.LONG, eligible))
        val winner = engine.resolveWinningSettings(eligible, TimePreset.STANDARD, null, false)
        assertEquals(TimePreset.LONG, winner.preset)
        assertFalse(winner.wasTieBreak)
        assertEquals(2, winner.votes)
    }

    @Test
    fun `ソロは5秒カウントダウンで即開始する`() {
        val engine = LobbyVoteEngine()
        val solo = setOf(p1)
        val res = engine.toggleReady(p1, solo, isRecovering = false)
        assertTrue(res.accepted)
        assertEquals(5, res.countdownSeconds)
        assertEquals(1, res.requiredCount)

        repeat(4) { assertFalse(engine.tickLobbyCountdown(solo)) }
        assertTrue(engine.tickLobbyCountdown(solo))
        assertNull(engine.countdownSeconds)
    }

    @Test
    fun `複数人は過半数で15秒カウント開始し全員準備OKで5秒に短縮し割れでキャンセルする`() {
        val engine = LobbyVoteEngine()
        val three = setOf(p1, p2, p3)

        val first = engine.toggleReady(p1, three, isRecovering = false)
        assertTrue(first.accepted)
        assertNull(first.countdownSeconds)
        assertEquals(2, first.requiredCount)

        val second = engine.toggleReady(p2, three, isRecovering = false)
        assertEquals(15, second.countdownSeconds)
        assertFalse(second.shortened)

        val third = engine.toggleReady(p3, three, isRecovering = false)
        assertEquals(5, third.countdownSeconds)
        assertTrue(third.shortened)

        // 2人解除して過半数未満(1/2)になると安全にキャンセル
        engine.toggleReady(p3, three, isRecovering = false)
        val cancel = engine.toggleReady(p2, three, isRecovering = false)
        assertTrue(cancel.cancelled)
        assertNull(cancel.countdownSeconds)
    }

    @Test
    fun `リザルト帰還投票は修復中ブロックされ過半数と60秒タイマーで発動する`() {
        val engine = LobbyVoteEngine()
        val three = setOf(p1, p2, p3)
        engine.startResultAutoReturnTimer()
        assertEquals(60, engine.resultAutoReturnSeconds)

        val blocked = engine.toggleResultReturnVote(p1, three, isRecovering = true)
        assertFalse(blocked.accepted)
        assertNotNull(blocked.errorMessage)

        val v1 = engine.toggleResultReturnVote(p1, three, isRecovering = false)
        assertTrue(v1.accepted)
        assertFalse(v1.triggered)
        assertEquals(1, v1.currentVotes)
        assertEquals(2, v1.requiredVotes)

        val v2 = engine.toggleResultReturnVote(p2, three, isRecovering = false)
        assertTrue(v2.triggered)

        // 自動帰還タイマー 60秒経過
        engine.startResultAutoReturnTimer()
        repeat(59) { assertFalse(engine.tickResultAutoReturn()) }
        assertTrue(engine.tickResultAutoReturn())
    }

    @Test
    fun `試合中ギブアップ投票はソロ即時で複数人は過半数と退出再計算で成立する`() {
        val engine = LobbyVoteEngine()
        val solo = engine.toggleGiveUpVote(p1, setOf(p1), isRecovering = false)
        assertTrue(solo.triggered)

        engine.resetGiveUpVotes()
        val two = setOf(p1, p2)
        val v1 = engine.toggleGiveUpVote(p1, two, isRecovering = false)
        assertFalse(v1.triggered)
        assertEquals(1, v1.currentVotes)
        assertEquals(2, v1.requiredVotes)

        // p2 が退出して残りが p1 だけになると過半数成立
        assertTrue(engine.reevaluateGiveUpAfterDeparture(setOf(p1)))
    }
}
